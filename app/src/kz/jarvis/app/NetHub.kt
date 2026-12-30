package kz.jarvis.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Сеть Джарвисов: прямое соединение телефонов в одной локальной сети.
 *
 * Устройство-узел открывает порт и показывает приглашение (адрес, порт,
 * одноразовый код, публичный ключ) — текстом и QR-кодом. Второе устройство
 * отправляет запрос, узел его подтверждает у пользователя, и только после
 * этого обе стороны сохраняют ключ пары.
 *
 * Каждое сообщение шифруется AES-256-GCM ключом сессии, который выводится из
 * общего секрета ECDH и одноразового кода (HKDF). Рукопожатие подтверждается
 * HMAC, поэтому подключиться без кода пары нельзя. Сообщения с чужим id и
 * старым временем отбрасываются, ключ пары можно отозвать — тогда устройство
 * теряет доступ.
 *
 * Внешнего сервера нет: соединение устанавливается только внутри локальной
 * сети, из интернета устройства недоступны.
 */
object NetHub {

    const val ACTION_STATE = "kz.jarvis.app.action.NET_STATE"

    private const val MODE_PAIR = "pair"
    private const val MODE_SESSION = "session"
    private const val PAIR_TIMEOUT_MS = 180_000L
    private const val HEARTBEAT_MS = 25_000L
    private const val DEAD_MS = 90_000L
    /** Первая пауза перед повторным подключением и её предел. */
    private const val RECONNECT_MIN_MS = 15_000L
    private const val RECONNECT_MAX_MS = 300_000L

    /** Приглашение, закодированное в QR/тексте. */
    data class Invite(
        val host: String,
        val port: Int,
        val code: String,
        val deviceId: String,
        val name: String,
        val publicKey: String
    )

    private val conns = ConcurrentHashMap<String, Conn>()
    private val waiting = ConcurrentHashMap<String, Conn>()
    private val taskWaiters = ConcurrentHashMap<String, (String) -> Unit>()
    private val replay = NetProtocol.ReplayGuard(512)

    /**
     * Когда сеть поднялась в этом процессе. Первые секунды после запуска
     * голосом ничего не объявляем: второй телефон как раз досылает очередь,
     * и раньше это читалось вслух как журнал.
     */
    @Volatile private var startedAt = 0L

    /** Молчание после запуска: очередь успевает прийти и не озвучивается. */
    private const val STARTUP_QUIET_MS = 15_000L

    /**
     * Журнал последних обменов с сетью: что отправили, что пришло в ответ.
     * Нужен, чтобы на экране «Сеть Джарвисов» было видно, доходит ли команда до
     * второго телефона и что он отвечает — без догадок.
     */
    private val exchangeLog = java.util.Collections.synchronizedList(ArrayList<String>())

    fun logExchange(line: String) {
        exchangeLog.add(line)
        while (exchangeLog.size > 8) exchangeLog.removeAt(0)
    }

    fun exchanges(): List<String> = synchronized(exchangeLog) { exchangeLog.toList() }
    private val approved = Collections.synchronizedSet(HashSet<String>())

    // ------------------------------------------------- голосовые: доставка
    //
    // Отправитель больше не верит себе на слово: принявшая сторона отвечает
    // VOICE_ACK, а неподтверждённое голосовое уходит ещё раз (с тем же
    // опознавателем, чтобы не проигралось дважды). Если и повтор не
    // подтвердили — запись откладывается до следующей связи.

    /** Голосовые, ждущие подтверждения: опознаватель → что и кому. */
    private class PendingVoice(
        val vid: String,
        val deviceId: String,
        val name: String,
        val payload: String,
        val size: Int,
        val format: String,
        val seconds: Int,
        @Volatile var sentAt: Long,
        @Volatile var tries: Int
    )

    private val pendingVoice = ConcurrentHashMap<String, PendingVoice>()
    private val voiceAcks = Collections.synchronizedSet(HashSet<String>())
    @Volatile private var voiceWatch: Thread? = null

    /** Последний итог по голосовым — для экрана «Сети Джарвисов». */
    @Volatile var lastVoiceReport: String = ""
        private set
    /** Когда в следующий раз пробовать переподключение к устройству. */
    private val attemptAt = ConcurrentHashMap<String, Long>()
    /** Текущая пауза между попытками (растёт при неудачах). */
    private val backoff = ConcurrentHashMap<String, Long>()
    private val denied = Collections.synchronizedSet(HashSet<String>())

    @Volatile private var appCtx: Context? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var reconnectThread: Thread? = null
    @Volatile private var outgoingOnly = false
    @Volatile private var acceptThread: Thread? = null
    /** Подпись текущей сети (наши адреса): по ней ловим смену Wi‑Fi и IP. */
    @Volatile private var netSignature = ""
    @Volatile private var discovering = false
    @Volatile private var lastDiscoverAt = 0L
    /** Не чаще раза в полминуты: обход подсети не бесплатный. */
    private const val DISCOVER_COOLDOWN_MS = 30_000L
    @Volatile var lastError: String? = null
        private set

    // ------------------------------------------------------------ запуск/стоп

    /** Запускает узел: порт, приём подключений, переподключение к своим. */
    fun start(c: Context): String {
        val ctx = c.applicationContext
        appCtx = ctx
        if (lastVoiceMemoText.isBlank()) lastVoiceMemoText = Prefs.netVoiceMemo(ctx)
        if (startedAt == 0L) startedAt = System.currentTimeMillis()
        Prefs.setNetEnabled(ctx, true)
        // глобальное подключение: порт на роутере открываем сами и продлеваем
        if (Prefs.netGlobal(ctx) && Prefs.netUpnp(ctx)) startUpnpLoop(ctx)
        val already = server != null
        if (!already) {
            val port = Prefs.netPort(ctx)
            val ss = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            } catch (e: Exception) {
                lastError = e.message
                return "Не смог открыть порт $port: ${e.message?.take(80)}. " +
                    "Возможно, порт занят — смените его в настройках сети."
            }
            server = ss
            NetStore.setServerRunning(ctx, true)
            acceptThread = Thread({ acceptLoop(ss) }, "jarvis-net-accept").apply {
                isDaemon = true
                start()
            }
            // поток переподключения мог уже работать в режиме «только гость»
            if (reconnectThread == null) {
                reconnectThread = Thread({ reconnectLoop() }, "jarvis-net-reconnect").apply {
                    isDaemon = true
                    start()
                }
            }
        }
        NetService.start(ctx)
        broadcast(ctx)
        return if (already) "Сеть уже работает, сэр."
        else "Сеть Джарвисов запущена, сэр. Порт ${Prefs.netPort(ctx)}."
    }

    fun stop(c: Context) {
        val ctx = c.applicationContext
        try { server?.close() } catch (e: Exception) { }
        server = null
        for (conn in conns.values.toList()) conn.close()
        conns.clear()
        for (conn in waiting.values.toList()) conn.close()
        waiting.clear()
        outgoingOnly = false
        reconnectThread = null
        NetStore.setServerRunning(ctx, false)
        Prefs.setNetEnabled(ctx, false)
        NetService.stop(ctx)
        // снимаем проброс: закрытая сеть не должна оставаться дверью в телефон
        if (Prefs.netGlobal(ctx)) {
            val port = Prefs.netPort(ctx)
            Thread({ try { NetUpnp.close(port) } catch (e: Throwable) { } }, "jarvis-upnp-close")
                .apply { isDaemon = true }.start()
        }
        broadcast(ctx)
    }

    fun isRunning(): Boolean = server != null

    /** Канал с устройством — нужен созвону ([NetCall]). */
    internal fun conn(deviceId: String): Conn? = conns[deviceId]

    /** Контекст приложения, если сеть уже поднималась. */
    fun context(): Context? = appCtx

    /** Есть ли прямо сейчас открытый канал с устройством. */
    fun isOnline(deviceId: String): Boolean = conns.containsKey(deviceId)

    // ------------------------------------------------------------ приглашение

    /**
     * IPv4-адреса с именами интерфейсов, Wi-Fi и точка доступа — первыми.
     *
     * Раньше брался «первый попавшийся» адрес, и при включённом мобильном
     * интернете или VPN в приглашение мог попасть адрес оператора — второй
     * телефон в той же Wi-Fi сети до него, конечно, не дозванивался.
     */
    fun localAddresses(): List<Pair<String, String>> = try {
        val out = ArrayList<Pair<String, String>>()
        for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nif.isUp || nif.isLoopback) continue
            val name = nif.name.lowercase()
            // tun/tailscale раньше выбрасывали как «не Wi-Fi» — а именно они и
            // дают адрес, доступный из любой сети. Теперь их учитываем,
            // сортировка ниже ставит туннель первым.
            if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                name.startsWith("dummy") || name.startsWith("p2p")
            ) continue
            for (addr in Collections.list(nif.inetAddresses)) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    addr.hostAddress?.let { out += name to it }
                }
            }
        }
        val ctx = appCtx
        val tunnelFirst = if (ctx == null) true else Prefs.netTunnel(ctx)
        out.sortedBy {
            val tunnel = NetTunnel.kindOf(it.first, it.second) == NetTunnel.Kind.TUNNEL
            when {
                tunnel && tunnelFirst -> 0
                it.first.startsWith("wlan") -> 1
                it.first.startsWith("ap") || it.first.startsWith("swlan") -> 2
                it.first.startsWith("eth") -> 3
                tunnel -> 4
                else -> 5
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Локальный IPv4-адрес для приглашения: сначала туннель, потом Wi-Fi. */
    fun localAddress(): String? = localAddresses().firstOrNull()?.second

    /**
     * Что этот телефон реально видит в сети — чтобы вопрос «мы же в одной сети»
     * решался по факту, а не догадками.
     */
    fun connectionHint(c: Context): String {
        if (Prefs.netGlobal(c)) {
            val global = NetGlobal.cachedIp()
            if (global.isNotBlank()) {
                return "Интернет: $global:${Prefs.netPort(c)} (нужен проброс порта на роутере)"
            }
        }
        val net = network(c)
        val addrs = localAddresses()
        val wifi = addrs.firstOrNull {
            it.first.startsWith("wlan") || it.first.startsWith("swlan") || it.first.startsWith("ap")
        }
        return when {
            wifi != null -> "Wi-Fi: ${wifi.first} ${wifi.second} · порт ${Prefs.netPort(c)}"
            net == "Wi-Fi" && addrs.isNotEmpty() ->
                "Wi-Fi без явного адреса · ${addrs.first().second}"
            net == "Wi-Fi" -> "Wi-Fi есть, но адрес не получен — переподключитесь к сети"
            addrs.isNotEmpty() ->
                "Сейчас не Wi-Fi ($net), адрес ${addrs.first().second}. " +
                    "Второй телефон в другой сети вас не увидит."
            else -> "Сейчас не Wi-Fi ($net): сети Джарвисов нужна одна локальная сеть"
        }
    }

    /** Как часто обновляем проброс: аренда на роутере — 2 часа. */
    private const val UPNP_REFRESH_MS = 20 * 60_000L

    /**
     * Открыть порт на роутере по UPnP — чтобы глобальное подключение работало
     * без ручного проброса. Тихо, в фоне, не чаще раза в 20 минут.
     *
     * @return текст результата, если пробовали сейчас; пусто — не пробовали
     */
    fun ensureGlobalPort(c: Context, force: Boolean = false): String {
        if (!Prefs.netGlobal(c) || !Prefs.netUpnp(c)) return ""
        val now = System.currentTimeMillis()
        if (!force && now - Prefs.netUpnpAt(c) < UPNP_REFRESH_MS) {
            return Prefs.netUpnpStatus(c)
        }
        Prefs.setNetUpnpAt(c, now)
        val lan = NetUpnp.lanAddress() ?: run {
            val text = "Не вижу локального адреса — телефон не в Wi-Fi."
            Prefs.setNetUpnpStatus(c, text)
            return text
        }
        val port = Prefs.netPort(c)
        val result = NetUpnp.open(port, lan)
        Prefs.setNetUpnpStatus(c, result.message)
        if (result.externalIp.isNotBlank()) {
            logExchange("глобально: $lan:$port → ${result.externalIp}:$port")
        } else {
            logExchange("глобально: ${result.message.take(120)}")
        }
        return result.message
    }

    @Volatile
    private var upnpLoop: Thread? = null

    /**
     * Держим проброс порта живым: аренда на роутере — 2 часа, продлеваем
     * каждые 20 минут. Поток тихо умирает, когда сеть выключают.
     */
    private fun startUpnpLoop(ctx: Context) {
        if (upnpLoop?.isAlive == true) return
        val thread = Thread({
            while (isRunning()) {
                try { ensureGlobalPort(ctx) } catch (e: Throwable) { }
                try {
                    Thread.sleep(UPNP_REFRESH_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }, "jarvis-upnp-loop")
        thread.isDaemon = true
        upnpLoop = thread
        thread.start()
    }

    /** Текст приглашения — его же кладём в QR-код. */
    fun invite(c: Context): Invite? {
        // «Глобальное подключение»: в приглашение попадает внешний адрес,
        // чтобы второй телефон мог подключиться не из этой Wi-Fi сети.
        // 1) туннель (работает из любой сети и не требует роутера),
        // 2) внешний адрес (UPnP/сервис), 3) домашняя сеть
        val tunnelIp = if (Prefs.netTunnel(c)) {
            NetTunnel.current()?.ip.orEmpty()
        } else ""
        val global = if (Prefs.netGlobal(c)) {
            // сначала адрес от роутера (он точнее и уже проброшен), потом
            // внешний сервис — на случай, если UPnP в роутере выключен
            NetUpnp.lastExternalIp.ifBlank { NetGlobal.refresh(c) }
        } else ""
        val ip = when {
            tunnelIp.isNotBlank() -> tunnelIp
            global.isNotBlank() -> global
            else -> localAddress() ?: return null
        }
        return Invite(
            host = ip,
            port = Prefs.netPort(c),
            code = NetStore.pairCode(c),
            deviceId = NetStore.deviceId(c),
            name = Prefs.netDeviceName(c),
            publicKey = NetStore.publicKeyText(c)
        )
    }

    fun inviteText(c: Context): String? {
        val i = invite(c) ?: return null
        return "jarvis://pair?h=${enc(i.host)}&p=${i.port}&k=${enc(i.code)}&d=${enc(i.deviceId)}" +
            "&n=${enc(i.name)}&u=${enc(i.publicKey)}"
    }

    /** Разбирает строку приглашения (вставленную из QR или из буфера). */
    fun parseInvite(text: String): Invite? {
        val raw = text.trim()
        if (!raw.startsWith("jarvis://pair")) return null
        val query = raw.substringAfter('?', "")
        if (query.isEmpty()) return null
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            map[dec(pair.substring(0, idx))] = dec(pair.substring(idx + 1))
        }
        val host = map["h"] ?: return null
        val port = map["p"]?.toIntOrNull() ?: return null
        val code = map["k"] ?: return null
        val id = map["d"] ?: return null
        val name = map["n"].orEmpty().ifBlank { "Другой Джарвис" }
        val pub = map["u"] ?: return null
        if (NetCrypto.publicFromText(pub) == null) return null
        return Invite(host, port, code, id, name, pub)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    // -------------------------------------------------------- подключение пары

    /**
     * Подключается по приглашению и ждёт подтверждения на втором устройстве
     * (до 3 минут). Возвращает текст результата. Только из фонового потока.
     */
    fun pairWith(c: Context, inv: Invite): String {
        val ctx = c.applicationContext
        appCtx = ctx
        val me = NetStore.deviceId(ctx)
        if (inv.deviceId == me) return "Это приглашение с этого же телефона, сэр."
        // Устройство уже в сети: новый код не нужен, просто поднимаем сессию.
        val known = NetStore.peer(ctx, inv.deviceId)
        if (known != null) {
            if (conns.containsKey(known.deviceId) || connectSession(ctx, known)) {
                return "«${known.name}» уже в вашей сети — связь есть, повторный код не нужен."
            }
        }
        val priv = NetStore.privateKey(ctx) ?: return "Не смог прочитать ключ устройства, сэр."
        val peerPub = NetCrypto.publicFromText(inv.publicKey)
            ?: return "В приглашении испорчен публичный ключ, сэр."
        val secret = NetCrypto.sharedSecret(priv, peerPub)
            ?: return "Не удалось согласовать общий ключ, сэр."
        val pairKey = NetCrypto.pairKey(
            secret, inv.code, NetStore.publicKeyText(ctx), inv.publicKey
        )

        val socket = try {
            Socket().apply {
                soTimeout = PAIR_TIMEOUT_MS.toInt()
                connect(InetSocketAddress(inv.host, inv.port), 8000)
            }
        } catch (e: Exception) {
            val name = NetStore.peer(ctx, inv.deviceId)?.name ?: "узел"
            // Адрес из интернета: самая частая причина — порт не проброшен на
            // роутере того телефона. Говорим это прямо, а не «проверьте сеть».
            val global = !NetUpnp.isPrivateIp(inv.host)
            if (global) {
                val mine = ensureGlobalPort(ctx)
                return "Не дозвонился до ${inv.host}:${inv.port} через интернет, сэр. " +
                    "Скорее всего, на роутере того телефона не открыт порт ${inv.port} — " +
                    "пусть там включат «Глобальное подключение» (Джарвис откроет порт сам) " +
                    "или пробросят его вручную. У меня: " +
                    (mine.ifBlank { "порт не проброшен — нажмите «Открыть порт на роутере»" })
            }
            return "Не дозвонился до «$name» (${inv.host}:${inv.port}) — проверьте, что оба " +
                "телефона в одной сети и узел включён."
        }
        val conn = Conn(socket, incoming = false)
        return try {
            conn.writeRaw(
                helloLine(MODE_PAIR, me, Prefs.netDeviceName(ctx),
                    NetStore.publicKeyText(ctx), conn.nonce, pairKey, null)
            )
            conn.flushRaw()
            val waitLine = conn.reader.readLine()
                ?: return "Узел закрыл соединение, ничего не ответив. Проверьте, что сеть " +
                    "на обоих телефонах включена и приглашение свежее."
            NetProtocol.Handshake.errorReason(waitLine)?.let { reason ->
                val r = reason.lowercase()
                if (known != null && r.contains("код")) {
                    return "«${known.name}» уже в вашей сети, сэр, — код не нужен. " +
                        "Сейчас он недоступен: включите сеть Джарвисов и откройте приложение " +
                        "на втором телефоне. Я буду пробовать переподключиться сам."
                }
                return "Подключиться не вышло: " + NetProtocol.Handshake.explain(reason)
            }
            if (!NetProtocol.Handshake.isWait(waitLine)) {
                return "Странный ответ узла: «${NetProtocol.Handshake.snippet(waitLine)}». " +
                    "Похоже, на втором телефоне другая версия Джарвиса."
            }
            // ждём подтверждения пользователя на втором телефоне
            val ok = conn.reader.readLine()
                ?: return "Соединение прервалось до подтверждения. Откройте сеть Джарвисов " +
                    "на втором телефоне и повторите подключение."
            NetProtocol.Handshake.errorReason(ok)?.let { reason ->
                return "Второй телефон отказал: " + NetProtocol.Handshake.explain(reason)
            }
            val host = NetProtocol.Handshake.parseOk(ok)
                ?: return "Странный ответ узла: «${NetProtocol.Handshake.snippet(ok)}». " +
                    "Скорее всего, на втором телефоне другая версия Джарвиса — " +
                    "обновите приложение на обоих телефонах."
            val hostId = host.id
            val hostName = host.name
            val hostPub = host.publicKey
            val hostNonce = NetCrypto.unb64(host.nonce) ?: return "Сбой рукопожатия, сэр."
            val hostProof = host.proof
            if (hostId != inv.deviceId || hostPub != inv.publicKey) {
                return "Ключ второго устройства не совпал с приглашением — подключение отменено."
            }
            val expected = NetCrypto.proof(pairKey, hostNonce, hostId)
            if (!NetCrypto.sameSecret(expected, hostProof)) {
                return "Подтверждение подлинности не сошлось — подключение отменено."
            }
            val sessionKey = NetCrypto.sessionKey(
                pairKey, conn.nonce, hostNonce,
                minOf(me, hostId), maxOf(me, hostId)
            )
            val now = System.currentTimeMillis()
            NetStore.savePeer(
                ctx,
                NetStore.Peer(
                    deviceId = hostId, name = hostName, publicKey = hostPub,
                    pairKey = NetCrypto.hex(pairKey), host = inv.host, port = inv.port,
                    addedAt = now, lastSeen = now, online = true,
                    os = "Android"
                )
            )
            conn.bind(hostId, hostName, sessionKey)
            register(conn)
            // Без этого у гостя не было своего потока чтения: сообщения не приходили,
            // сердечки не уходили, и узел через полторы минуты считал его офлайн.
            conn.start()
            NetStore.invalidatePairCode(ctx)
            ensureOutgoingReconnect(ctx)
            sendStatus(ctx)
            broadcast(ctx)
            "Готово, сэр: «$hostName» подключён к вашей сети Джарвисов."
        } catch (e: Exception) {
            "Сбой подключения: ${e.message?.take(90)}"
        } finally {
            if (!conn.isRegistered) conn.close()
        }
    }

    /** Хост: подтвердить запрос на подключение. */
    fun approve(c: Context, deviceId: String): String {
        val ctx = c.applicationContext
        val req = NetStore.pairRequests(ctx).firstOrNull { it.deviceId == deviceId }
            ?: return "Запрос уже неактуален, сэр."
        val now = System.currentTimeMillis()
        NetStore.savePeer(
            ctx,
            NetStore.Peer(
                deviceId = req.deviceId, name = req.name, publicKey = req.publicKey,
                pairKey = req.pairKey, host = req.host, port = req.port,
                addedAt = now, lastSeen = now, online = true, os = "Android"
            )
        )
        NetStore.removePairRequest(ctx, deviceId)
        approved.add(deviceId)
        broadcast(ctx)
        return "Подтвердил подключение «${req.name}», сэр."
    }

    fun deny(c: Context, deviceId: String): String {
        val ctx = c.applicationContext
        NetStore.removePairRequest(ctx, deviceId)
        denied.add(deviceId)
        waiting[deviceId]?.sendError("отклонено пользователем")
        waiting.remove(deviceId)?.close()
        broadcast(ctx)
        return "Отклонил подключение, сэр."
    }

    /** Удалить устройство из сети: доступ отзывается сразу. */
    fun revoke(c: Context, deviceId: String): String {
        val ctx = c.applicationContext
        val peer = NetStore.peer(ctx, deviceId) ?: return "Такого устройства нет в сети, сэр."
        conns[deviceId]?.let { conn ->
            conn.send(
                NetProtocol.make(
                    NetProtocol.Type.REVOKE, NetStore.deviceId(ctx), deviceId,
                    mapOf(NetProtocol.Field.REASON to "отозвано владельцем")
                )
            )
            conn.close()
        }
        conns.remove(deviceId)
        NetStore.removePeer(ctx, deviceId)
        broadcast(ctx)
        return "Устройство «${peer.name}» удалено из сети, доступ отозван."
    }

    fun renameDevice(c: Context, deviceId: String, name: String): String {
        val ctx = c.applicationContext
        val clean = name.trim().take(40)
        if (clean.length < 2) return "Слишком короткое имя, сэр."
        NetStore.updatePeer(ctx, deviceId) { it.copy(name = clean) }
        sendStatus(ctx)
        broadcast(ctx)
        return "Переименовал устройство в «$clean»."
    }

    fun renameSelf(c: Context, name: String): String {
        val clean = name.trim().take(40)
        if (clean.length < 2) return "Слишком короткое имя, сэр."
        Prefs.setNetDeviceName(c, clean)
        sendStatus(c)
        broadcast(c)
        return "Это устройство теперь называется «$clean»."
    }

    // ------------------------------------------------------------- сообщения

    /** Отправляет текст. Если устройство не на связи — ставит в очередь. */
    fun sendText(c: Context, deviceId: String, text: String): String {
        val ctx = c.applicationContext
        val peer = NetStore.peer(ctx, deviceId) ?: return "Устройство не найдено в сети, сэр."
        val clean = text.trim()
        if (clean.isEmpty()) return "Что передать, сэр?"
        val msg = NetProtocol.make(
            NetProtocol.Type.TEXT_MESSAGE, NetStore.deviceId(ctx), deviceId,
            mapOf(NetProtocol.Field.TEXT to clean.take(2000),
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
        )
        NetStore.addOutgoing(
            ctx,
            NetStore.StoredMessage(deviceId, peer.name, clean, msg.ts, incoming = false, type = msg.type.name)
        )
        val conn = conns[deviceId]
        return if (conn != null && conn.send(msg)) {
            broadcast(ctx)
            "Передал «${peer.name}»: $clean"
        } else {
            ensureReconnect(ctx)
            broadcast(ctx)
            "«${peer.name}» сейчас не на связи — передам, как только подключится."
        }
    }

    /** Просит другое устройство сообщить состояние и ждёт ответ. */
    fun askTask(c: Context, deviceId: String, task: String, timeoutMs: Long = 20_000L): String {
        val ctx = c.applicationContext
        val peer = NetStore.peer(ctx, deviceId) ?: return "Устройство не найдено в сети, сэр."
        val msg = NetProtocol.make(
            NetProtocol.Type.TASK_REQUEST, NetStore.deviceId(ctx), deviceId,
            mapOf(NetProtocol.Field.TASK to task,
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
        )
        val latch = CountDownLatch(1)
        var answer = "«${peer.name}» не ответил вовремя, сэр."
        taskWaiters[msg.id] = { result ->
            answer = result
            latch.countDown()
        }
        val conn = conns[deviceId]
        if (conn == null || !conn.send(msg)) {
            taskWaiters.remove(msg.id)
            ensureReconnect(ctx)
            return "«${peer.name}» сейчас не на связи, сэр."
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            // прерывание — просто возвращаем то, что успели получить
        }
        taskWaiters.remove(msg.id)
        logExchange("я → ${peer.name}: вопрос «$task»")
        logExchange("${peer.name} ← ${answer.take(120)}")
        return answer
    }

    /**
     * Полное управление: отправляет ЛЮБУЮ команду другому Джарвису и ждёт
     * ответ. Работает, если на том устройстве включено полное управление.
     */
    fun askCommand(c: Context, deviceId: String, command: String, timeoutMs: Long = 25_000L): String {
        val ctx = c.applicationContext
        val peer = NetStore.peer(ctx, deviceId) ?: return "Устройство не найдено в сети, сэр."
        val msg = NetProtocol.make(
            NetProtocol.Type.TASK_REQUEST, NetStore.deviceId(ctx), deviceId,
            mapOf(
                NetProtocol.Field.TASK to NetProtocol.Task.CMD,
                NetProtocol.Field.TEXT to command.take(400),
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx)
            )
        )
        val latch = CountDownLatch(1)
        var answer = "«${peer.name}» не ответил вовремя, сэр."
        taskWaiters[msg.id] = { result ->
            answer = result
            latch.countDown()
        }
        val conn = conns[deviceId]
        if (conn == null || !conn.send(msg)) {
            taskWaiters.remove(msg.id)
            ensureReconnect(ctx)
            return "«${peer.name}» сейчас не на связи, сэр."
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) { }
        taskWaiters.remove(msg.id)
        logExchange("я → ${peer.name}: $command")
        logExchange("${peer.name} ← ${answer.take(120)}")
        return answer
    }

    /**
     * Выполнить присланную команду на этом устройстве: обычный движок команд
     * плюс эффекты (открыть окно, сказать вслух). Только при включённом
     * полном управлении — проверка стоит в обработчике сообщения.
     */
    private fun runRemoteCommand(ctx: Context, text: String): String {
        if (text.isBlank()) return "пустая команда"
        val outcome = try {
            CommandEngine.execute(ctx, text)
        } catch (e: Throwable) {
            null
        } ?: return "Не понял команду «$text»."
        if (outcome.launch != null) {
            try {
                val i = outcome.launch
                if (i.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK == 0) {
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(i)
            } catch (e: Throwable) {
                // Android может не пустить окно из фона — команда всё равно выполнена
            }
        }
        if (outcome.openApp) {
            try {
                ctx.startActivity(
                    android.content.Intent(ctx, MainActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Throwable) { }
        }
        val reply = outcome.reply.ifBlank { "Готово." }
        try {
            if (Prefs.ttsOn(ctx)) Speaker.once(ctx, reply)
        } catch (e: Throwable) { }
        return reply
    }

    /** Голосовое сообщение: запись + отправка. Только из фонового потока. */
    fun sendVoice(c: Context, deviceId: String, seconds: Int): String {
        val ctx = c.applicationContext
        val peer = NetStore.peer(ctx, deviceId) ?: return "Устройство не найдено, сэр."
        AutoLog.add(ctx, "сеть: записываю голосовое для «${peer.name}», $seconds сек")
        // Микрофон у службы распознавания: пока она его держит, запись может
        // выйти пустой. Раньше это делал только голосовой приказ, а кнопка в
        // «Сети Джарвисов» — нет, и «микрофон не дал данных» выглядело как
        // «голосовые не отправляются».
        val clip = try {
            WakeWordService.pauseMic(ctx)
            try { Thread.sleep(300) } catch (e: InterruptedException) { }
            VoiceNote.recordClip(ctx, seconds)
        } finally {
            WakeWordService.resumeMic(ctx)
        } ?: return "Не смог записать голосовое, " +
            "сэр: микрофон не дал данных. Проверьте разрешение на микрофон — оно нужно и " +
            "для записи."

        if (clip.bytes.size > 400_000) return "Запись слишком большая, сэр."
        val b64 = java.util.Base64.getEncoder().encodeToString(clip.bytes)
        val sentAt = System.currentTimeMillis()
        // Опознаватель один и тот же при повторной отправке: принявшая сторона
        // проиграет запись один раз, сколько бы раз мы её ни досылали.
        val vid = "${NetStore.deviceId(ctx)}-$sentAt"
        val msg = NetProtocol.make(
            NetProtocol.Type.VOICE_MESSAGE, NetStore.deviceId(ctx), deviceId,
            mapOf(
                NetProtocol.Field.AUDIO to b64,
                NetProtocol.Field.FORMAT to clip.format,
                NetProtocol.Field.SECONDS to "${clip.seconds}",
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx),
                NetProtocol.Field.VID to vid
            )
        )
        NetStore.addOutgoing(
            ctx,
            NetStore.StoredMessage(deviceId, peer.name, "голосовое сообщение", msg.ts, false, msg.type.name)
        )
        val conn = conns[deviceId]
        broadcast(ctx)
        if (conn != null && conn.send(msg)) {
            AutoLog.add(ctx, "сеть: голосовое ушло, ${clip.bytes.size / 1024} КБ, жду подтверждения")
            pendingVoice[vid] = PendingVoice(
                vid, deviceId, peer.name, b64, clip.bytes.size, clip.format, clip.seconds,
                sentAt, 0
            )
            startVoiceWatch()
            lastVoiceReport = "отправлено «${peer.name}», жду подтверждения"
            memoVoice(ctx, "«${peer.name}»: отправлено ${clip.bytes.size / 1024} КБ, " +
                "${clip.seconds} сек., жду подтверждения")
            return "Передал голосовое «${peer.name}» (${clip.wireSize() / 1024} КБ, " +
                "${clip.seconds} сек.), сэр. Скажу, когда второй телефон подтвердит получение."
        }
        // Не теряем: голосовое ждёт связи и уходит само, когда узел появится.
        ensureReconnect(ctx)
        return if (VoiceNote.stash(ctx, clip, deviceId)) {
            AutoLog.add(ctx, "сеть: голосовое отложено, узел не на связи")
            "«${peer.name}» не на связи — голосовое отложил (${clip.wireSize() / 1024} КБ). " +
                "Отправлю сам, как только узел появится."
        } else {
            "«${peer.name}» не на связи — голосовое не отправлено."
        }
    }

    /**
     * Дослать отложенное голосовое, когда устройство снова на связи.
     * Вызывается после рукопожатия и по кнопке в приложении.
     */
    fun flushPendingVoice(c: Context, deviceId: String? = null): String? {
        val ctx = c.applicationContext
        val stashed = try { VoiceNote.stashed(ctx) } catch (e: Throwable) { null } ?: return null
        if (deviceId != null && stashed.deviceId != deviceId) return null
        val conn = conns[stashed.deviceId] ?: return null
        val peer = NetStore.peer(ctx, stashed.deviceId) ?: return null
        val b64 = java.util.Base64.getEncoder().encodeToString(stashed.bytes)
        val sentAt = System.currentTimeMillis()
        val vid = "${NetStore.deviceId(ctx)}-$sentAt"
        val msg = NetProtocol.make(
            NetProtocol.Type.VOICE_MESSAGE, NetStore.deviceId(ctx), stashed.deviceId,
            mapOf(
                NetProtocol.Field.AUDIO to b64,
                NetProtocol.Field.FORMAT to stashed.format,
                NetProtocol.Field.SECONDS to "${stashed.seconds}",
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx),
                NetProtocol.Field.VID to vid
            )
        )
        if (!conn.send(msg)) return null
        pendingVoice[vid] = PendingVoice(
            vid, stashed.deviceId, peer.name, b64, stashed.bytes.size, stashed.format,
            stashed.seconds, sentAt, 0
        )
        startVoiceWatch()
        lastVoiceReport = "отложенное ушло «${peer.name}», жду подтверждения"
        VoiceNote.clearStash(ctx)
        NetStore.addOutgoing(
            ctx,
            NetStore.StoredMessage(
                stashed.deviceId, peer.name, "голосовое сообщение", msg.ts, false, msg.type.name
            )
        )
        AutoLog.add(ctx, "сеть: отложенное голосовое ушло «${peer.name}»")
        broadcast(ctx)
        return "Отложенное голосовое ушло «${peer.name}», сэр."
    }

    /**
     * Сказать второму телефону правду: экрана не будет.
     *
     * Иначе на той стороне человек видит чёрный прямоугольник и не понимает,
     * это связь, разрешение или его собственный телефон.
     */
    fun tellNoScreen(c: Context) {
        val ctx = c.applicationContext
        val peer = NetCall.peerId
        if (peer.isBlank()) return
        try {
            conns[peer]?.send(
                NetProtocol.make(
                    NetProtocol.Type.NOTIFICATION, NetStore.deviceId(ctx), peer,
                    mapOf(
                        NetProtocol.Field.TITLE to Prefs.netDeviceName(ctx),
                        NetProtocol.Field.TEXT to "не могу показать экран: нет разрешения системы"
                    )
                )
            )
            logExchange("сеть: сообщил «${NetCall.peerName}», что экрана не будет")
        } catch (e: Throwable) { }
    }

    /** Памятка для экрана: что было с последним голосовым. */
    fun lastVoiceMemo(): String = lastVoiceMemoText

    @Volatile private var lastVoiceMemoText: String = ""

    private fun memoVoice(c: Context, line: String) {
        lastVoiceMemoText = line
        try { Prefs.setNetVoiceMemo(c, line) } catch (e: Throwable) { }
    }

    /** Ответ на голосовое: «получил» или «пришло битым». */
    private fun sendVoiceAck(c: Context, from: String, ok: Boolean, size: Int, vid: String) {
        val ctx = c.applicationContext
        try {
            val fields = mutableMapOf(
                NetProtocol.Field.OK to if (ok) "1" else "0",
                NetProtocol.Field.SIZE to "$size",
                NetProtocol.Field.NAME to Prefs.netDeviceName(ctx)
            )
            if (vid.isNotBlank()) fields[NetProtocol.Field.VID] = vid
            conns[from]?.send(
                NetProtocol.make(
                    NetProtocol.Type.VOICE_ACK, NetStore.deviceId(ctx), from, fields.toMap()
                )
            )
        } catch (e: Throwable) { }
    }

    /**
     * Сторож доставки: если подтверждения нет 8 секунд — повторяем отправку
     * (тот же опознаватель, вторая сторона не проиграет дважды). Если и после
     * повтора тишина — откладываем запись до следующей связи и говорим честно.
     */
    private fun startVoiceWatch() {
        if (voiceWatch != null) return
        val t = Thread({
            while (true) {
                try { Thread.sleep(2_000) } catch (e: InterruptedException) { return@Thread }
                val ctx = appCtx ?: continue
                if (pendingVoice.isEmpty()) {
                    // пусто — и только если пусто и под замком: иначе новый
                    // голосовой мог добавиться ровно в этот момент и остаться
                    // без сторожа
                    synchronized(this) {
                        if (pendingVoice.isEmpty()) {
                            voiceWatch = null
                            return@Thread
                        }
                    }
                }
                val now = System.currentTimeMillis()
                for (p in pendingVoice.values.toList()) {
                    val acked = voiceAcks.contains(p.vid)
                    if (acked) {
                        pendingVoice.remove(p.vid)
                        voiceAcks.remove(p.vid)
                        continue
                    }
                    val failed = voiceAcks.contains("fail:" + p.vid)
                    if (now - p.sentAt < 8_000) continue
                    if (failed) voiceAcks.remove("fail:" + p.vid)
                    if (p.tries < 1 && !failed) {
                        val conn = conns[p.deviceId]
                        if (conn == null) {
                            // связи нет — пусть ждёт следующего рукопожатия
                            pendingVoice.remove(p.vid)
                            stashVoice(ctx, p)
                            continue
                        }
                        p.tries += 1
                        p.sentAt = now
                        val ok = conn.send(
                            NetProtocol.make(
                                NetProtocol.Type.VOICE_MESSAGE, NetStore.deviceId(ctx), p.deviceId,
                                mapOf(
                                    NetProtocol.Field.AUDIO to p.payload,
                                    NetProtocol.Field.FORMAT to p.format,
                                    NetProtocol.Field.SECONDS to "${p.seconds}",
                                    NetProtocol.Field.NAME to Prefs.netDeviceName(ctx),
                                    NetProtocol.Field.VID to p.vid
                                )
                            )
                        )
                        AutoLog.add(
                            ctx,
                            if (ok) "сеть: подтверждения нет — повторяю голосовое «${p.name}»"
                            else "сеть: повтор голосового «${p.name}» не ушёл"
                        )
                        continue
                    }
                    // два круга без подтверждения — не делаем вид, что доставлено
                    pendingVoice.remove(p.vid)
                    stashVoice(ctx, p)
                    lastVoiceReport = "«${p.name}» не подтвердил получение — отложил до связи"
                    memoVoice(ctx, "«${p.name}»: не подтвердил получение, отложено")
                    logExchange("сеть: голосовое для ${p.name} не подтверждено, отложил")
                    AutoLog.add(ctx, "сеть: голосовое «${p.name}» не подтверждено, отложил")
                    try {
                        if (Prefs.ttsOn(ctx)) {
                            Speaker.once(
                                ctx,
                                "«${p.name}» не подтвердил получение голосового, сэр. " +
                                    "Отложил и отправлю, когда связь восстановится."
                            )
                        }
                    } catch (e: Throwable) { }
                }
                appCtx?.let { broadcast(it) }
            }
        }, "jarvis-voice-ack")
        t.isDaemon = true
        voiceWatch = t
        t.start()
    }

    /** Положить голосовое в ожидание связи (из памяти сторожа, без файла записи). */
    private fun stashVoice(c: Context, p: PendingVoice) {
        try {
            val bytes = java.util.Base64.getDecoder().decode(p.payload)
            val clip = VoiceNote.Clip(bytes, p.format, p.format, p.seconds)
            if (!VoiceNote.stash(c, clip, p.deviceId)) {
                AutoLog.add(c, "сеть: не смог отложить голосовое «${p.name}»")
            }
        } catch (e: Throwable) { }
    }

    /** «Скажи всем джарвисам …» — одно сообщение на все устройства сети. */
    fun sendAll(c: Context, text: String): String {
        val ctx = c.applicationContext
        val clean = text.trim()
        if (clean.isEmpty()) return "Что передать всем, сэр?"
        val peers = NetStore.peers(ctx)
        if (peers.isEmpty()) return "В сети пока нет других устройств, сэр."
        var sent = 0
        var queued = 0
        for (peer in peers) {
            val msg = NetProtocol.make(
                NetProtocol.Type.TEXT_MESSAGE, NetStore.deviceId(ctx), peer.deviceId,
                mapOf(NetProtocol.Field.TEXT to clean.take(2000),
                    NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
            )
            NetStore.addOutgoing(
                ctx,
                NetStore.StoredMessage(peer.deviceId, peer.name, clean, msg.ts, false, msg.type.name)
            )
            val conn = conns[peer.deviceId]
            if (conn != null && conn.send(msg)) sent++ else queued++
        }
        if (queued > 0) ensureReconnect(ctx)
        broadcast(ctx)
        return "Передал всем: $clean (доставлено $sent, отложено $queued)."
    }

    /** Когда Джарвис последний раз объявлял сообщение из сети. */
    private val spokenAt = ArrayList<Long>()

    /**
     * Объявить входящее голосом — но не журнал целиком.
     *
     * Пачка сообщений после переподключения раньше читалась подряд, как
     * журнал. Теперь [NetSpeech] решает: повтор — молчим, чаще чем раз в
     * 4 секунды — молчим, больше трёх за минуту — молчим. Всё это остаётся
     * в уведомлении и в «Сообщениях».
     */
    private fun announceIncoming(ctx: Context, peerName: String, text: String) {
        val now = System.currentTimeMillis()
        if (BriefingParse.inQuiet(now, Prefs.quiet(ctx))) return
        if (startedAt > 0 && now - startedAt < STARTUP_QUIET_MS) {
            logExchange("$peerName: без озвучки (сразу после запуска) — ${text.take(40)}")
            return
        }
        val decision = synchronized(spokenAt) {
            val d = NetSpeech.decide(now, spokenAt.toList(), duplicate = false)
            if (d.speak) {
                spokenAt.add(now)
                while (spokenAt.isNotEmpty() && now - spokenAt.first() > NetSpeech.WINDOW_MS * 2) {
                    spokenAt.removeAt(0)
                }
            }
            d
        }
        if (!decision.speak) {
            logExchange("$peerName: без озвучки (${decision.reason}) — ${text.take(40)}")
            return
        }
        try {
            Speaker.once(ctx, NetProtocol.incomingSpeech(peerName, text))
        } catch (e: Throwable) { }
    }

    /** Кому отвечать по «ответь второму джарвису …» — последний, кто писал. */
    fun lastIncomingPeer(c: Context): NetStore.Peer? {
        val last = NetStore.inbox(c).maxByOrNull { it.at } ?: return null
        return NetStore.peer(c, last.deviceId)
    }

    /** «Что нового в сети» — последние входящие сообщения голосом. */
    fun messagesSpeech(c: Context, limit: Int = 3): String {
        val inbox = NetStore.inbox(c)
        if (inbox.isEmpty()) return "Сообщений из сети пока нет, сэр."
        val tail = inbox.takeLast(limit.coerceIn(1, 10))
        val sb = StringBuilder()
        for (m in tail) {
            val when_ = java.text.SimpleDateFormat("HH:mm", java.util.Locale("ru"))
                .format(java.util.Date(m.at))
            sb.append("$when_ «${m.deviceName}»: ${m.text}. ")
        }
        return sb.toString().trim() + if (inbox.size > tail.size) " Показал последние ${tail.size}." else ""
    }

    /** Список устройств для голосового ответа. */
    fun devicesSpeech(c: Context): String {
        val peers = NetStore.peers(c)
        if (peers.isEmpty()) {
            return if (isRunning()) "В сети пока только это устройство, сэр. Пригласите второе."
            else "Сеть Джарвисов не запущена, сэр. Скажите «включи сеть Джарвисов»."
        }
        val online = peers.count { conns.containsKey(it.deviceId) }
        val sb = StringBuilder("В вашей сети ${CallMatch.plural(peers.size + 1, "устройство", "устройства", "устройств")}. ")
        sb.append("На связи: ${online + 1}. ")
        for (p in peers) {
            val conn = conns.containsKey(p.deviceId)
            sb.append("«${p.name}» — ")
            sb.append(if (conn) "подключён" else "не в сети")
            if (p.battery in 0..100) {
                sb.append(", заряд ${p.battery}%")
                if (p.charging) sb.append(" (заряжается)")
            }
            sb.append(". ")
        }
        return sb.toString().trim()
    }

    /** Устройство по имени/номеру: «второму джарвису», «телефон Алекса». */
    fun resolveTarget(c: Context, said: String): NetStore.Peer? {
        val peers = NetStore.peers(c)
        if (peers.isEmpty()) return null
        val s = said.lowercase().replace('ё', 'е')
        val idx = CallMatch.ordinal(s)
        val withoutWords = s
            .replace(Regex("джарвис[а-я]*"), " ")
            .replace(Regex("телефон[а-я]*"), " ")
            .replace(Regex("устройств[а-я]*"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (idx != null && idx in peers.indices) return peers[idx]
        if (withoutWords.length >= 2) {
            val ranked = CallMatch.rank(withoutWords, peers.map { CallMatch.Candidate(it.name, it.deviceId) })
            if (ranked.isNotEmpty()) {
                return peers.firstOrNull { it.deviceId == ranked.first().number }
            }
        }
        // по умолчанию — первое подключённое
        return peers.firstOrNull { conns.containsKey(it.deviceId) } ?: peers.first()
    }

    // ------------------------------------------------------------ сеть: узел

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (e: Exception) {
                break
            }
            try {
                socket.soTimeout = HEARTBEAT_MS.toInt() * 2
                socket.tcpNoDelay = true
                Conn(socket, incoming = true).start()
            } catch (e: Exception) {
                try { socket.close() } catch (e2: Exception) { }
            }
        }
    }

    /**
     * После запуска приложения: вернуть сеть в рабочее состояние.
     *
     * Раньше переподключение гостя жило только внутри успешного сопряжения,
     * поэтому после перезапуска приложения связь не поднималась вовсе и
     * устройство навсегда оставалось «не в сети».
     */
    fun resume(c: Context) {
        val ctx = c.applicationContext
        appCtx = ctx
        if (Prefs.netEnabled(ctx)) {
            if (server == null) start(ctx)
            return
        }
        if (NetStore.peers(ctx).isEmpty()) return
        ensureOutgoingReconnect(ctx)
        Thread {
            for (p in NetStore.peers(ctx)) {
                if (conns.containsKey(p.deviceId)) continue
                try {
                    connectSession(ctx, p)
                } catch (e: Exception) {
                    // не дозвонились — попробуем по таймеру
                }
            }
            broadcast(ctx)
        }.apply { isDaemon = true }.start()
    }

    /**
     * «Переподключиться»: одна попытка дозвониться до всех своих устройств
     * прямо сейчас, с человеческим отчётом. Только из фонового потока.
     */
    fun reconnectNow(c: Context): String {
        val ctx = c.applicationContext
        appCtx = ctx
        val peers = NetStore.peers(ctx)
        if (peers.isEmpty()) {
            return "В сети пока нет других устройств, сэр. Сначала подключите второй телефон."
        }
        ensureOutgoingReconnect(ctx)
        val silent = mutableListOf<String>()
        var alive = 0
        for (p in peers) {
            if (conns.containsKey(p.deviceId)) {
                alive++
                continue
            }
            val ok = try {
                connectSession(ctx, p)
            } catch (e: Exception) {
                false
            }
            if (ok) alive++ else silent += p.name
        }
        if (silent.isNotEmpty()) {
            // Сохранённый адрес мог устареть (роутер выдал другой IP) —
            // ищем свои устройства в подсети, не дожидаясь таймера.
            lastDiscoverAt = 0L
            discover(ctx)
            alive = peers.count { conns.containsKey(it.deviceId) }
            silent.clear()
            silent.addAll(peers.filter { !conns.containsKey(it.deviceId) }.map { it.name })
        }
        broadcast(ctx)
        return when {
            silent.isEmpty() -> "Связь есть со всеми устройствами, сэр."
            alive == 0 -> "Не дозвонился ни до кого, сэр: ${silent.joinToString(", ")}. " +
                "Проверьте, что оба телефона в одной Wi-Fi сети, у второго включена " +
                "«Сеть Джарвисов» и приложение открыто хотя бы раз после перезагрузки."
            else -> "На связи: $alive. Не отвечают: ${silent.joinToString(", ")}."
        }
    }

    /**
     * Гость, у которого свой узел выключен, всё равно должен восстанавливать
     * связь: после сопряжения включаем фоновое переподключение без порта.
     */
    private fun ensureOutgoingReconnect(ctx: Context) {
        if (reconnectThread != null || server != null) return
        appCtx = ctx
        outgoingOnly = true
        reconnectThread = Thread({ reconnectLoop() }, "jarvis-net-reconnect").apply {
            isDaemon = true
            start()
        }
        // Передняя служба держит процесс живым: иначе после ухода из приложения
        // система убивает сокет, и второе устройство видит «не в сети» навсегда.
        NetService.start(ctx)
    }

    /**
     * Переподключение с нарастающей паузой: 15 → 30 → 60 → 120 → 300 секунд.
     *
     * Раньше каждые 15 секунд шла попытка TCP-подключения к каждому устройству,
     * даже если оно выключено сутками: это будило радиомодуль и сажало батарею.
     */
    private fun reconnectLoop() {
        var failures = 0
        while (server != null || outgoingOnly) {
            try {
                Thread.sleep(5_000L)
            } catch (e: InterruptedException) {
                break
            }
            val ctx = appCtx ?: continue
            val now = System.currentTimeMillis()

            // Сменилась сеть (другой Wi‑Fi, включили точку доступа, роутер выдал
            // новый IP) — старые паузы и адреса больше не актуальны.
            val sig = LanScan.localAddresses().sorted().joinToString(",")
            if (sig != netSignature) {
                val wasEmpty = netSignature.isEmpty()
                netSignature = sig
                attemptAt.clear()
                backoff.clear()
                if (!wasEmpty && sig.isNotEmpty()) {
                    // Адреса точно поменялись: ищем свои устройства сразу.
                    failures = 0
                    discover(ctx)
                }
            }

            var tried = 0
            var failedHere = 0
            for (peer in NetStore.peers(ctx)) {
                if (conns.containsKey(peer.deviceId)) continue
                if (peer.port <= 0) continue
                if (NetStore.peer(ctx, peer.deviceId) == null) continue
                if ((attemptAt[peer.deviceId] ?: 0L) > now) continue
                tried++
                val ok = try {
                    connectSession(ctx, peer)
                } catch (e: Exception) {
                    false
                }
                if (!ok) failedHere++
                scheduleNext(peer.deviceId, ok)
            }
            if (tried == 0) continue
            failures = if (failedHere > 0) failures + 1 else 0
            // Две неудачи подряд по сохранённым адресам — почти наверняка IP
            // поменялся. Один раз обходим подсеть и находим устройство заново.
            if (failures >= 2) {
                failures = 0
                discover(ctx)
            }
        }
    }

    /**
     * Обход локальной подсети: ищем свои устройства по новому адресу.
     *
     * Стучимся только в порт Джарвиса (быстрый TCP-коннект), а рукопожатие
     * делаем лишь там, где порт открыт: чужое устройство отвалится на проверке
     * ключа пары и останется нетронутым.
     */
    fun discover(c: Context): Int {
        val ctx = c.applicationContext
        appCtx = ctx
        if (discovering) return 0
        val now = System.currentTimeMillis()
        if (now - lastDiscoverAt < DISCOVER_COOLDOWN_MS) return 0
        val targets = NetStore.peers(ctx).filter { !conns.containsKey(it.deviceId) }
        if (targets.isEmpty()) return 0
        val port = Prefs.netPort(ctx)
        val hosts = LanScan.candidates()
        if (hosts.isEmpty()) return 0
        discovering = true
        lastDiscoverAt = now
        val found = java.util.concurrent.atomic.AtomicInteger(0)
        val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        for (p in targets) pending.add(p.deviceId)
        val pool = try {
            java.util.concurrent.Executors.newFixedThreadPool(24)
        } catch (e: Exception) {
            discovering = false
            return 0
        }
        for (host in hosts) {
            pool.execute {
                try {
                    if (pending.isEmpty() || server == null && !outgoingOnly) return@execute
                    if (!LanScan.portOpen(host, port)) return@execute
                    for (peer in targets) {
                        if (!pending.contains(peer.deviceId)) continue
                        if (conns.containsKey(peer.deviceId)) {
                            pending.remove(peer.deviceId)
                            continue
                        }
                        val ok = try { connectSession(ctx, peer, host) } catch (e: Exception) { false }
                        if (ok) {
                            pending.remove(peer.deviceId)
                            found.incrementAndGet()
                            NetStore.updatePeer(ctx, peer.deviceId) {
                                it.copy(host = host, online = true)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // один адрес не ответил — не повод останавливать обход
                }
            }
        }
        pool.shutdown()
        try { pool.awaitTermination(20, TimeUnit.SECONDS) } catch (e: Exception) { }
        discovering = false
        if (found.get() > 0) broadcast(ctx)
        return found.get()
    }

    /** Когда следующий раз пробовать это устройство. */
    private fun scheduleNext(deviceId: String, connected: Boolean) {
        if (connected) {
            backoff[deviceId] = RECONNECT_MIN_MS
            attemptAt.remove(deviceId)
            return
        }
        val next = ((backoff[deviceId] ?: RECONNECT_MIN_MS) * 2).coerceAtMost(RECONNECT_MAX_MS)
        backoff[deviceId] = next
        attemptAt[deviceId] = System.currentTimeMillis() + next
    }

    /**
     * Исходящее соединение с уже подключённым устройством.
     *
     * [hostOverride] — адрес для поиска: после смены IP сохранённый адрес
     * молчит, и мы пробуем найденный обходом подсети.
     */
    private fun connectSession(
        c: Context,
        peer: NetStore.Peer,
        hostOverride: String? = null
    ): Boolean {
        NetStore.privateKey(c) ?: return false
        NetCrypto.publicFromText(peer.publicKey) ?: return false
        val pairKey = NetCrypto.unhex(peer.pairKey) ?: return false
        val host = hostOverride ?: peer.host
        if (host.isBlank()) return false
        // общий секрет нужен только при сопряжении; для сессии используем ключ пары
        val socket = try {
            Socket().apply {
                soTimeout = HEARTBEAT_MS.toInt() * 2
                tcpNoDelay = true
                connect(InetSocketAddress(host, peer.port), 6000)
            }
        } catch (e: Exception) {
            if (hostOverride == null) {
                NetStore.updatePeer(c, peer.deviceId) { it.copy(online = false) }
            }
            return false
        }
        val conn = Conn(socket, incoming = false)
        try {
            conn.writeRaw(
                helloLine(
                    MODE_SESSION, NetStore.deviceId(c), Prefs.netDeviceName(c),
                    NetStore.publicKeyText(c), conn.nonce, pairKey, null
                )
            )
            conn.flushRaw()
            val line = conn.reader.readLine() ?: return false
            val hello = NetProtocol.Handshake.parseOk(line) ?: return false
            val peerId = hello.id
            if (peerId != peer.deviceId) return false
            if (hello.publicKey != peer.publicKey) return false
            val noncePeer = NetCrypto.unb64(hello.nonce) ?: return false
            if (!NetCrypto.sameSecret(NetCrypto.proof(pairKey, noncePeer, peerId), hello.proof)) {
                return false
            }
            val session = NetCrypto.sessionKey(
                pairKey, conn.nonce, noncePeer,
                minOf(NetStore.deviceId(c), peerId), maxOf(NetStore.deviceId(c), peerId)
            )
            conn.bind(peerId, hello.name, session)
            register(conn)
            conn.start()   // иначе переподключение было «мёртвым»: ни чтения, ни сердечек
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun register(conn: Conn) {
        val id = conn.peerId ?: return
        conns.put(id, conn)?.close()
        // связь есть — сбрасываем паузу, чтобы после обрыва пробовать сразу
        attemptAt.remove(id)
        backoff[id] = RECONNECT_MIN_MS
        val ctx = appCtx ?: return
        try { flushPendingVoice(ctx, id) } catch (e: Throwable) { }
        NetStore.updatePeer(ctx, id) {
            // Адрес мог измениться (роутер выдал другой IP) — запоминаем
            // фактический, чтобы следующее переподключение шло сразу в цель.
            val actual = conn.host()
            it.copy(
                online = true, lastSeen = System.currentTimeMillis(),
                host = if (actual.isBlank()) it.host else actual
            )
        }
        broadcast(ctx)
        // Отложенные сообщения — только новые. Раньше здесь пересылалась вся
        // очередь целиком, и после каждого перезапуска второй телефон получал
        // её заново и зачитывал вслух как журнал («передаёт голосовое
        // сообщение», и так по всему списку).
        val cutoff = Prefs.netQueueFrom(ctx)
        val queued = NetStore.outbox(ctx)
            .filter { it.deviceId == id && !it.incoming && it.at > cutoff }
        if (queued.isNotEmpty()) {
            var done = 0
            for (m in queued) {
                val ok = conn.send(
                    NetProtocol.make(
                        NetProtocol.Type.TEXT_MESSAGE, NetStore.deviceId(ctx), id,
                        mapOf(
                            NetProtocol.Field.TEXT to m.text,
                            NetProtocol.Field.NAME to Prefs.netDeviceName(ctx),
                            // метка «это повтор из очереди»: только такие
                            // сообщения вторая сторона вправе отбросить как дубль
                            NetProtocol.Field.AUTO to "1"
                        )
                    )
                )
                if (ok) done++
            }
            // отметку двигаем только по реально отправленным: иначе
            // неотправленное считалось бы доставленным и терялось
            if (done > 0) Prefs.setNetQueueFrom(ctx, System.currentTimeMillis())
            logExchange("повторно отправлено $done из ${queued.size} очереди для $id")
        }
    }

    private fun ensureReconnect(c: Context) {
        if (reconnectThread == null) start(c)
    }

    // --------------------------------------------------------- входящие кадры

    private fun handle(msg: NetProtocol.Msg, conn: Conn) {
        val ctx = appCtx ?: return
        // Кадры созвона идут десятками в секунду: их нельзя гонять через защиту
        // от повторов и запись состояния на диск — иначе телефон захлёбывается
        // и обычные сообщения (в том числе голосовые) встают в очередь.
        when (msg.type) {
            NetProtocol.Type.SCREEN_FRAME -> {
                val jpeg = try {
                    java.util.Base64.getDecoder().decode(msg.field(NetProtocol.Field.IMAGE))
                } catch (e: Exception) { null }
                NetCall.onScreenFrame(
                    msg.from, jpeg, msg.field(NetProtocol.Field.SEQ).toIntOrNull() ?: 0
                )
                return
            }
            NetProtocol.Type.AUDIO_FRAME -> {
                val pcm = try {
                    java.util.Base64.getDecoder().decode(msg.field(NetProtocol.Field.PCM))
                } catch (e: Exception) { null }
                NetCall.onAudioFrame(msg.from, pcm)
                return
            }
            else -> { }
        }
        val me = NetStore.deviceId(ctx)
        if (!replay.accept(msg.id, msg.ts)) return
        // любое живое сообщение — доказательство, что устройство на связи
        NetStore.updatePeer(ctx, msg.from) { it.copy(lastSeen = System.currentTimeMillis()) }
        val peerName = NetStore.peer(ctx, msg.from)?.name
            ?: msg.field(NetProtocol.Field.NAME).ifBlank { "Другой Джарвис" }

        when (msg.type) {
            NetProtocol.Type.TEXT_MESSAGE -> {
                val text = msg.field(NetProtocol.Field.TEXT)
                if (msg.to != me) {
                    // узел пересылает сообщение другому участнику сети
                    val target = conns[msg.to]
                    if (target != null) {
                        target.send(msg)
                    }
                    return
                }
                if (NetProtocol.isReplay(msg) &&
                    NetStore.duplicateIncoming(ctx, msg.from, text)
                ) {
                    // очередь после перезапуска: это уже было — второй раз не
                    // говорим и в «Сообщения» не пишем. Обычный текст от
                    // человека дублем не считается: «ок» дважды — это два «ок».
                    logExchange("$peerName ↺ повтор из очереди, пропустил: ${text.take(40)}")
                    broadcast(ctx)
                    return
                }
                NetStore.addIncoming(
                    ctx,
                    NetStore.StoredMessage(msg.from, peerName, text, msg.ts, true, msg.type.name)
                )
                NetStore.updatePeer(ctx, msg.from) { it.copy(lastSeen = msg.ts, online = true) }
                // Бывает, что команда приходит как сообщение (так делали версии
                // до 3.4.3): второй телефон только повторял текст и ничего не
                // делал. Теперь приказ выполняем и отвечаем результатом.
                if (Prefs.netFullControl(ctx) && NetProtocol.looksLikeCommand(text)) {
                    val result = runRemoteCommand(ctx, text)
                    logExchange("$peerName → приказ сообщением: $text")
                    logExchange("$peerName ← ответ: $result")
                    conn.send(
                        NetProtocol.make(
                            NetProtocol.Type.NOTIFICATION, me, msg.from,
                            mapOf(
                                NetProtocol.Field.TITLE to Prefs.netDeviceName(ctx),
                                NetProtocol.Field.TEXT to result
                            )
                        )
                    )
                    broadcast(ctx)
                    return
                }
                Notify.networkMessage(ctx, peerName, "$peerName: $text")
                announceIncoming(ctx, peerName, text)
                broadcast(ctx)
            }

            NetProtocol.Type.VOICE_MESSAGE -> {
                val seconds = msg.field(NetProtocol.Field.SECONDS).toIntOrNull() ?: 0
                val bytes = try {
                    java.util.Base64.getDecoder().decode(msg.field(NetProtocol.Field.AUDIO))
                } catch (e: Exception) {
                    null
                }
                val text = "голосовое сообщение, $seconds сек."
                val format = msg.field(NetProtocol.Field.FORMAT).ifBlank { "wav" }
                val vid = msg.field(NetProtocol.Field.VID).ifBlank { "${msg.from}-${msg.ts}" }
                // Дубль определяем по опознавателю сообщения, а не по тексту:
                // раньше все голосовые одинаковой длины («5 сек.») считались
                // повтором и молча пропадали — отсюда «голосовые не доходят».
                if (!NetStore.markVoice(ctx, vid)) {
                    logExchange("$peerName ↺ повтор голосового $vid, пропустил")
                    // подтверждаем: отправитель не должен слать ещё раз
                    sendVoiceAck(ctx, msg.from, true, bytes?.size ?: 0, vid)
                    return
                }
                val size = bytes?.size ?: 0
                NetStore.addIncoming(
                    ctx, NetStore.StoredMessage(msg.from, peerName, text, msg.ts, true, msg.type.name)
                )
                if (bytes == null || size <= 44) {
                    logExchange("$peerName ✖ голосовое пришло битым ($size Б), формат $format")
                    sendVoiceAck(ctx, msg.from, false, size, vid)
                } else {
                    val file = VoiceNote.save(ctx, bytes, vid, format)
                    logExchange("$peerName 🔊 принял голосовое $size Б ($format, $seconds сек.)")
                    if (file != null) {
                        sendVoiceAck(ctx, msg.from, true, size, vid)
                        Notify.networkMessage(ctx, peerName, "Голосовое сообщение от «$peerName»")
                        if (!BriefingParse.inQuiet(System.currentTimeMillis(), Prefs.quiet(ctx))) {
                            VoiceNote.play(ctx, file)
                        }
                    } else {
                        sendVoiceAck(ctx, msg.from, false, size, vid)
                    }
                }
                broadcast(ctx)
            }

            NetProtocol.Type.VOICE_ACK -> {
                val ok = msg.field(NetProtocol.Field.OK) == "1"
                val size = msg.field(NetProtocol.Field.SIZE).ifBlank { "0" }
                val who = peerName
                if (ok) {
                    lastVoiceReport = "«$who» получил голосовое (${size} Б)"
                    memoVoice(ctx, "«$who»: получено ${size} Б — подтверждено")
                    logExchange("сеть: $who подтвердил голосовое ($size Б)")
                    voiceAcks.add(msg.field(NetProtocol.Field.VID))
                    try {
                        if (Prefs.ttsOn(ctx)) {
                            Speaker.once(ctx, "«$who» получил голосовое, сэр.")
                        }
                    } catch (e: Throwable) { }
                } else {
                    lastVoiceReport = "«$who» получил голосовое битым — передам заново"
                    logExchange("сеть: $who получил голосовое битым")
                    // помечаем как неподтверждённое: следующий круг отправит ещё раз
                    voiceAcks.add("fail:" + msg.field(NetProtocol.Field.VID))
                }
                broadcast(ctx)
            }

            NetProtocol.Type.STATUS_UPDATE -> {
                val battery = msg.field(NetProtocol.Field.BATTERY).toIntOrNull() ?: -1
                val name = msg.field(NetProtocol.Field.NAME)
                NetStore.updatePeer(ctx, msg.from) {
                    it.copy(
                        battery = battery,
                        charging = msg.field(NetProtocol.Field.CHARGING) == "1",
                        os = msg.field(NetProtocol.Field.APP).ifBlank { it.os },
                        name = if (name.isBlank()) it.name else name,
                        lastSeen = System.currentTimeMillis(), online = true
                    )
                }
                broadcast(ctx)
            }

            NetProtocol.Type.DEVICE_ONLINE, NetProtocol.Type.DEVICE_OFFLINE -> {
                NetStore.updatePeer(ctx, msg.from) {
                    it.copy(online = msg.type == NetProtocol.Type.DEVICE_ONLINE)
                }
                broadcast(ctx)
            }

            NetProtocol.Type.TASK_REQUEST -> {
                val task = msg.field(NetProtocol.Field.TASK)
                val reply = when {
                    // любая команда от подключённого устройства: «полное управление»
                    task == NetProtocol.Task.CMD ->
                        if (!Prefs.netFullControl(ctx))
                            "полное управление выключено на этом устройстве"
                        else {
                            val text = msg.field(NetProtocol.Field.TEXT)
                            val result = runRemoteCommand(ctx, text)
                            logExchange("$peerName → команда: $text")
                            logExchange("$peerName ← ответ: $result")
                            broadcast(ctx)
                            result
                        }
                    // сигнал и фонарик — действия, а не выдача состояния
                    NetProtocol.Task.isAction(task) ->
                        if (!Prefs.netAllowActions(ctx)) null else doAction(ctx, task, peerName)
                    !Prefs.netShareStatus(ctx) -> null
                    else -> taskAnswer(ctx, task)
                }
                val response = NetProtocol.make(
                    NetProtocol.Type.TASK_RESPONSE, me, msg.from,
                    if (reply == null) mapOf(
                        NetProtocol.Field.OK to "0",
                        NetProtocol.Field.REASON to "передача состояния отключена на этом устройстве"
                    ) else mapOf(
                        NetProtocol.Field.OK to "1",
                        NetProtocol.Field.RESULT to reply,
                        NetProtocol.Field.TASK to task,
                        NetProtocol.Field.NAME to Prefs.netDeviceName(ctx)
                    ),
                    id = msg.id + "-r"
                )
                conn.send(response)
            }

            NetProtocol.Type.TASK_RESPONSE -> {
                val ok = msg.field(NetProtocol.Field.OK) == "1"
                val result = if (ok) msg.field(NetProtocol.Field.RESULT)
                else "«$peerName» отказал: ${msg.field(NetProtocol.Field.REASON)}"
                val waiter = taskWaiters.remove(msg.id.removeSuffix("-r")) ?: taskWaiters.remove(msg.id)
                if (waiter != null) waiter(result) else {
                    Notify.networkMessage(ctx, peerName, result)
                    if (!BriefingParse.inQuiet(System.currentTimeMillis(), Prefs.quiet(ctx))) {
                        Speaker.once(ctx, result)
                    }
                }
            }

            NetProtocol.Type.NOTIFICATION -> {
                val title = msg.field(NetProtocol.Field.TITLE).ifBlank { "Джарвис" }
                val text = msg.field(NetProtocol.Field.TEXT)
                Notify.networkMessage(ctx, peerName, "$title: $text")
                NetStore.addIncoming(
                    ctx, NetStore.StoredMessage(msg.from, peerName, text, msg.ts, true, msg.type.name)
                )
                broadcast(ctx)
            }

            // ------------------------------------------------ созвон: экран и голос
            NetProtocol.Type.CALL_INVITE -> {
                NetCall.onInviteFrame(ctx, msg.from, msg.field(NetProtocol.Field.NAME))
                broadcast(ctx)
            }

            NetProtocol.Type.CALL_ACCEPT -> NetCall.onAcceptFrame(ctx, msg.from)

            NetProtocol.Type.CALL_DECLINE -> {
                NetCall.onDeclineFrame(ctx, msg.from)
                broadcast(ctx)
            }

            NetProtocol.Type.CALL_END -> {
                NetCall.onEndFrame(ctx, msg.from)
                broadcast(ctx)
            }

            NetProtocol.Type.REVOKE -> {
                NetStore.removePeer(ctx, msg.from)
                conn.close()
                Notify.networkMessage(
                    ctx, peerName,
                    "«$peerName» отозвал доступ к сети — устройство удалено."
                )
                broadcast(ctx)
            }

            NetProtocol.Type.PING -> conn.send(
                NetProtocol.make(NetProtocol.Type.PONG, me, msg.from)
            )
            NetProtocol.Type.PONG -> NetStore.updatePeer(ctx, msg.from) {
                it.copy(lastSeen = System.currentTimeMillis())
            }
            NetProtocol.Type.BYE -> conn.close()
            else -> Unit
        }
    }

    /** Ответ на запрос состояния этого устройства (только реальные данные). */
    private fun taskAnswer(c: Context, task: String): String? {
        return when (task) {
            NetProtocol.Task.BATTERY -> {
                val (level, charging) = battery(c)
                if (level < 0) "Не удалось прочитать заряд батареи."
                else "Заряд — $level%" + if (charging) ", заряжается." else "."
            }
            NetProtocol.Task.STATUS -> {
                val (level, charging) = battery(c)
                val net = network(c)
                val name = Prefs.netDeviceName(c)
                "$name: заряд $level%" + (if (charging) " (заряжается)" else "") +
                    ", сеть: $net, Android ${Build.VERSION.RELEASE}."
            }
            NetProtocol.Task.TIME -> {
                val now = java.text.SimpleDateFormat("d MMMM, HH:mm", java.util.Locale("ru"))
                    .format(java.util.Date())
                "Время на устройстве: $now."
            }
            NetProtocol.Task.BRIEF -> Briefing.compose(
                c, BriefingParse.Range.TODAY,
                greeting = Prefs.netDeviceName(c), weather = null
            ).replace("Доброе утро, сэр.", "Планы:").replace("Добрый вечер, сэр.", "Планы:")
                .let { brief -> brief.lineSequence().take(6).joinToString(" ") }
            NetProtocol.Task.STORAGE -> storageText(c)
            NetProtocol.Task.NET -> {
                val ip = localAddress()
                "Сеть: ${network(c)}" + (if (ip != null) ", адрес $ip" else "") +
                    ", порт ${Prefs.netPort(c)}."
            }
            NetProtocol.Task.PING -> "На связи, сэр."
            else -> "Готов, на связи."
        }
    }

    /** Свободное место во внутреннем хранилище — без вранья: только реальные цифры. */
    private fun storageText(c: Context): String = try {
        val st = android.os.StatFs(c.filesDir.absolutePath)
        val free = st.availableBytes / (1024L * 1024L * 1024L)
        val total = st.totalBytes / (1024L * 1024L * 1024L)
        "Свободно $free ГБ из $total ГБ."
    } catch (e: Exception) {
        "Не удалось прочитать хранилище."
    }

    /**
     * Просьбы-действия второго Джарвиса: «найди телефон», фонарик.
     * Возвращает текст ответа либо null, если действие не поддержано.
     */
    private fun doAction(c: Context, task: String, fromName: String): String? = when (task) {
        NetProtocol.Task.FIND -> {
            ring(c, fromName)
            "Сигналю: звоню, вибрирую и говорю «я здесь»."
        }
        NetProtocol.Task.FLASH_ON -> if (torch(c, true)) "Фонарик включён."
        else "Не получилось включить фонарик: камера занята другой программой."
        NetProtocol.Task.FLASH_OFF -> if (torch(c, false)) "Фонарик выключен."
        else "Не получилось выключить фонарик."
        else -> null
    }

    /** «Найди телефон»: громкий сигнал, вибрация, голос и уведомление. */
    fun ring(c: Context, fromName: String = "") {
        val who = fromName.ifBlank { "Второй Джарвис" }
        val vib = try {
            (c.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).also {
                val pattern = longArrayOf(0, 700, 350, 700, 350, 700)
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    it.vibrate(
                        android.os.VibrationEffect.createWaveform(pattern, 2)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    it.vibrate(pattern, 2)
                }
            }
        } catch (e: Exception) {
            null
        }
        val tone = try {
            android.media.RingtoneManager.getRingtone(
                c, android.media.RingtoneManager.getDefaultUri(
                    android.media.RingtoneManager.TYPE_ALARM
                )
            ).also { t -> t?.let { it.audioAttributes = audioForAlarm(); it.play() } }
        } catch (e: Exception) {
            null
        }
        Notify.networkMessage(c, who, "«$who» ищет этот телефон: сигналю.")
        Speaker.once(c, "Я здесь, сэр. Меня ищет $who.")
        Thread {
            try {
                Thread.sleep(10_000L)
            } catch (e: InterruptedException) { }
            try { tone?.stop() } catch (e: Exception) { }
            try { vib?.cancel() } catch (e: Exception) { }
        }.apply { isDaemon = true }.start()
    }

    private fun audioForAlarm(): android.media.AudioAttributes =
        android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ALARM)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    /** Фонарик через CameraManager: разрешение CAMERA не нужно, но камера должна быть свободна. */
    fun torch(c: Context, on: Boolean): Boolean = try {
        val cm = c.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
        val id = cm.cameraIdList.firstOrNull { cam ->
            val ch = cm.getCameraCharacteristics(cam)
            ch.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return false
        cm.setTorchMode(id, on)
        true
    } catch (e: Exception) {
        false
    }

    private fun battery(c: Context): Pair<Int, Boolean> {
        val i = try {
            c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (e: Exception) {
            null
        } ?: return -1 to false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return (level * 100 / scale) to charging
    }

    private fun network(c: Context): String = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        @Suppress("DEPRECATION")
        val info = cm.activeNetworkInfo
        when {
            info == null || !info.isConnected -> "нет сети"
            info.type == android.net.ConnectivityManager.TYPE_WIFI -> "Wi-Fi"
            else -> "мобильный интернет"
        }
    } catch (e: Exception) {
        "неизвестно"
    }

    /** Сообщить всем своим текущее состояние (заряд, имя). */
    fun sendStatus(c: Context) {
        val ctx = c.applicationContext
        // заодно следим, чтобы зов не висел вечно, если телефон второго узла выключили
        try { NetCall.checkTimeout(ctx) } catch (e: Throwable) { }
        val (level, charging) = battery(ctx)
        for ((id, conn) in conns) {
            conn.send(
                NetProtocol.make(
                    NetProtocol.Type.STATUS_UPDATE, NetStore.deviceId(ctx), id,
                    mapOf(
                        NetProtocol.Field.BATTERY to level.toString(),
                        NetProtocol.Field.CHARGING to if (charging) "1" else "0",
                        NetProtocol.Field.NAME to Prefs.netDeviceName(ctx),
                        NetProtocol.Field.APP to
                            "Android ${Build.VERSION.RELEASE} · Джарвис ${Updater.localVersion(ctx)}"
                    )
                )
            )
        }
    }

    private fun broadcast(c: Context) {
        try {
            c.sendBroadcast(Intent(ACTION_STATE).setPackage(c.packageName))
        } catch (e: Exception) { }
    }

    private fun helloLine(
        mode: String,
        deviceId: String,
        name: String,
        publicKey: String,
        nonce: ByteArray,
        key: ByteArray,
        extra: String?
    ): String {
        val proof = NetCrypto.proof(key, nonce, deviceId)
        return "HELLO|$mode|${enc(deviceId)}|${enc(name)}|${enc(publicKey)}|" +
            "${NetCrypto.b64(nonce)}|$proof" + (extra?.let { "|$it" } ?: "") + "\n"
    }

    // ------------------------------------------------------------- соединение

    internal class Conn(val socket: Socket, val incoming: Boolean) {
        val nonce: ByteArray = NetCrypto.random(16)
        val out: BufferedWriter = BufferedWriter(
            OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
        )
        val reader: BufferedReader = BufferedReader(
            InputStreamReader(socket.getInputStream(), Charsets.UTF_8)
        )

        @Volatile var peerId: String? = null
            private set
        @Volatile var peerName: String = ""
            private set
        @Volatile private var sessionKey: ByteArray? = null
        @Volatile var isRegistered = false
            private set
        @Volatile private var closed = false
        private var lastSent = 0L

        fun writeRaw(text: String) {
            synchronized(out) { out.write(text) }
        }

        fun flushRaw() {
            try {
                synchronized(out) { out.flush() }
            } catch (e: Exception) { }
        }

        fun host(): String = try {
            socket.inetAddress?.hostAddress ?: ""
        } catch (e: Exception) {
            ""
        }

        fun bind(peerId: String, name: String, key: ByteArray) {
            this.peerId = peerId
            this.peerName = name
            this.sessionKey = key
            this.isRegistered = true
        }

        fun start() {
            Thread({ run() }, "jarvis-net-conn").apply { isDaemon = true; start() }
        }

        private fun run() {
            try {
                if (incoming) handshakeIncoming() else handshakeOutgoing()
                if (peerId == null) return
                // После рукопожатия — рабочий таймаут: иначе readLine() висит вечно,
                // сердечки не уходят, и «зависший» собеседник навсегда остаётся онлайн.
                try {
                    socket.soTimeout = (HEARTBEAT_MS * 2).toInt()
                } catch (e: Exception) { }
                readLoop()
            } catch (e: Exception) {
                // связь оборвалась: отметим устройство как офлайн
            } finally {
                close()
            }
        }

        // Узел: ждём HELLO от подключающегося устройства.
        private fun handshakeIncoming() {
            val ctx = appCtx ?: return
            val line = reader.readLine() ?: return
            if (NetProtocol.Handshake.head(line) != NetProtocol.Handshake.HELLO) {
                sendError("ожидалось приветствие")
                return
            }
            val f = line.split('|')
            if (f.size < NetProtocol.Handshake.HELLO_FIELDS) {
                sendError("битое приветствие")
                return
            }
            val mode = f[1]
            val guestId = dec(f[2])
            val guestName = dec(f[3])
            val guestPubText = dec(f[4])
            val guestNonce = NetCrypto.unb64(f[5]) ?: ByteArray(0)
            val guestProof = f[6]
            val guestPub = NetCrypto.publicFromText(guestPubText)
            if (guestPub == null || guestId.isBlank() || guestId == NetStore.deviceId(ctx)) {
                sendError("некорректные данные устройства")
                return
            }
            val priv = NetStore.privateKey(ctx) ?: return sendError("нет ключа узла")

            if (mode == MODE_PAIR) {
                // Только действующий код: иначе pairCode() молча выпустил бы новый,
                // и гость получил бы «неверный код» вместо понятного «код истёк».
                val code = NetStore.pairCodeOrNull(ctx)
                    ?: return sendError("код приглашения истёк или уже использован")
                val secret = NetCrypto.sharedSecret(priv, guestPub)
                if (secret == null) return sendError("не удалось согласовать ключ")
                val pairKey = NetCrypto.pairKey(
                    secret, code, NetStore.publicKeyText(ctx), guestPubText
                )
                if (!NetCrypto.sameSecret(NetCrypto.proof(pairKey, guestNonce, guestId), guestProof)) {
                    return sendError("неверный одноразовый код")
                }
                NetStore.addPairRequest(
                    ctx,
                    NetStore.PairRequest(
                        deviceId = guestId, name = guestName, publicKey = guestPubText,
                        pairKey = NetCrypto.hex(pairKey), host = host(),
                        port = Prefs.netPort(ctx), at = System.currentTimeMillis()
                    )
                )
                waiting[guestId] = this
                Notify.networkPair(ctx, guestName)
                broadcast(ctx)
                val proof = NetCrypto.proof(pairKey, nonce, NetStore.deviceId(ctx))
                out.write(
                    "PAIR_WAIT|${enc(NetStore.deviceId(ctx))}|${enc(Prefs.netDeviceName(ctx))}|" +
                        "${enc(NetStore.publicKeyText(ctx))}|${NetCrypto.b64(nonce)}|$proof\n"
                )
                out.flush()

                // ждём решения пользователя
                val deadline = System.currentTimeMillis() + PAIR_TIMEOUT_MS
                while (System.currentTimeMillis() < deadline) {
                    if (denied.contains(guestId)) {
                        sendError("отклонено пользователем")
                        return
                    }
                    if (approved.contains(guestId)) {
                        approved.remove(guestId)
                        val session = NetCrypto.sessionKey(
                            pairKey, guestNonce, nonce,
                            minOf(guestId, NetStore.deviceId(ctx)), maxOf(guestId, NetStore.deviceId(ctx))
                        )
                        val hostProof = NetCrypto.proof(pairKey, nonce, NetStore.deviceId(ctx))
                        out.write(
                            "HELLO_OK|${enc(NetStore.deviceId(ctx))}|${enc(Prefs.netDeviceName(ctx))}|" +
                                "${enc(NetStore.publicKeyText(ctx))}|${NetCrypto.b64(nonce)}|$hostProof\n"
                        )
                        out.flush()
                        bind(guestId, guestName, session)
                        waiting.remove(guestId)
                        NetStore.invalidatePairCode(ctx)
                        register(this)
                        sendStatus(ctx)
                        return
                    }
                    try {
                        Thread.sleep(400)
                    } catch (e: InterruptedException) {
                        return
                    }
                }
                sendError("истекло время ожидания подтверждения")
                NetStore.removePairRequest(ctx, guestId)
                return
            }

            // обычная сессия: устройство уже в сети
            val peer = NetStore.peer(ctx, guestId)
            if (peer == null) return sendError("устройство не подключено к сети")
            if (peer.publicKey != guestPubText) return sendError("ключ устройства изменился")
            val pairKey = NetCrypto.unhex(peer.pairKey) ?: return sendError("нет ключа пары")
            if (!NetCrypto.sameSecret(NetCrypto.proof(pairKey, guestNonce, guestId), guestProof)) {
                return sendError("не подтверждена подлинность")
            }
            val session = NetCrypto.sessionKey(
                pairKey, guestNonce, nonce,
                minOf(guestId, NetStore.deviceId(ctx)), maxOf(guestId, NetStore.deviceId(ctx))
            )
            val hostProof = NetCrypto.proof(pairKey, nonce, NetStore.deviceId(ctx))
            out.write(
                "HELLO_OK|${enc(NetStore.deviceId(ctx))}|${enc(Prefs.netDeviceName(ctx))}|" +
                    "${enc(NetStore.publicKeyText(ctx))}|${NetCrypto.b64(nonce)}|$hostProof\n"
            )
            out.flush()
            bind(guestId, guestName, session)
            register(this)
            sendStatus(ctx)
        }

        // Исходящее: приветствие уже отправлено вызывающим, ответ читает он же
        private fun handshakeOutgoing() {
            // вызывающий код (pairWith/connectSession) сам завершает рукопожатие
        }

        private fun readLoop() {
            val ctx = appCtx ?: return
            lastSent = System.currentTimeMillis()
            while (!closed) {
                val line = try {
                    reader.readLine()
                } catch (e: SocketTimeoutException) {
                    val now = System.currentTimeMillis()
                    val conn = peerId
                    val stale = conn != null &&
                        (now - (NetStore.peer(ctx, conn)?.lastSeen ?: 0L) > DEAD_MS)
                    if (stale) return
                    send(NetProtocol.make(NetProtocol.Type.PING, NetStore.deviceId(ctx), conn ?: ""))
                    continue
                } catch (e: Exception) {
                    return
                } ?: return
                if (line.isEmpty()) continue
                if (!line.startsWith("E|")) continue
                val key = sessionKey ?: return
                val packed = NetCrypto.unb64(line.substring(2)) ?: continue
                val plain = NetCrypto.open(key, packed) ?: continue
                val msg = NetProtocol.decode(String(plain, Charsets.UTF_8)) ?: continue
                handle(msg, this)
                if (msg.type == NetProtocol.Type.PONG) {
                    NetStore.updatePeer(ctx, msg.from) {
                        it.copy(lastSeen = System.currentTimeMillis(), online = true)
                    }
                }
            }
        }

        fun send(msg: NetProtocol.Msg): Boolean {
            val key = sessionKey ?: return false
            return try {
                synchronized(out) {
                    val plain = NetProtocol.encode(msg).toByteArray(Charsets.UTF_8)
                    val sealed = NetCrypto.seal(key, plain) ?: return false
                    out.write("E|" + NetCrypto.b64(sealed) + "\n")
                    out.flush()
                }
                lastSent = System.currentTimeMillis()
                true
            } catch (e: Exception) {
                false
            }
        }

        fun sendError(reason: String) {
            try {
                synchronized(out) {
                    out.write("HELLO_ERR|${enc(reason)}\n")
                    out.flush()
                }
            } catch (e: Exception) { }
        }

        fun close() {
            if (closed) return
            closed = true
            try { socket.close() } catch (e: Exception) { }
            val id = peerId
            if (id != null) {
                conns.remove(id, this)
                appCtx?.let { NetStore.updatePeer(it, id) { p -> p.copy(online = false) } }
            }
            isRegistered = false
            appCtx?.let { broadcast(it) }
        }
    }

    /** Открыть/закрыть доступ к состоянию устройства. */
    fun shareStatus(c: Context): Boolean = Prefs.netShareStatus(c)

    fun setShareStatus(c: Context, value: Boolean) {
        Prefs.setNetShareStatus(c, value)
        sendStatus(c)
        broadcast(c)
    }

    fun help(): String = """
        Сеть Джарвисов:
        • «включи сеть джарвисов» — открыть узел и показать код подключения
        • «какие устройства в сети», «кто подключён»
        • «передай второму джарвису, что я скоро буду»
        • «скажи всем джарвисам собраться через десять минут» — сразу всем
        • «ответь второму джарвису, что уже еду» — ответ последнему, кто писал
        • «что нового в сети» — прочитаю последние сообщения
        • «спроси у второго джарвиса, сколько заряда» (заряд, статус, время,
          планы на день, свободная память, сеть и адрес)
        • «найди телефон» — второй телефон зазвонит, завибрирует и скажет «я здесь»
        • «включи фонарик на втором джарвисе», «выключи фонарик на втором»
        • «передай голосовое второму джарвису» — 5 секунд записи
        • «отключи сеть джарвисов»
        Просьбы-действия (сигнал, фонарик) можно запретить в настройках сети.

        Полное управление: при включённой галочке «Полное управление: любые
        команды по сети» подключённый телефон может выполнять у вас любую
        команду — «на втором телефоне включи фонарик», «по сети будильник на
        7:30», «скажи второму джарвису поставь громкость на максимум»,
        «второму джарвису громкость на максимум». Это настоящий удалённый
        доступ: включайте только доверенным устройствам, подключённым по
        вашему коду. Слово «Джарвис» в такой фразе можно не говорить: «скажи
        второму поставь громкость на максимум» — тоже команда. Записка
        отличается от команды первым словом: «скажи второму, что я задержусь» —
        сообщение, а «скажи второму поставь будильник на 7:30» — команда.

        Глобальное подключение: в приглашение попадает внешний адрес телефона,
        чтобы подключаться из другой сети. Нужен проброс порта на роутере,
        «белый» IP оператора или общий VPN — своего сервера-посредника у
        Джарвиса нет, и это ограничение не обойти без него.
        Сопрягать нужно один раз: дальше устройства находят друг друга сами,
        даже если роутер выдал другие адреса после перезагрузки.
    """.trimIndent()
}
