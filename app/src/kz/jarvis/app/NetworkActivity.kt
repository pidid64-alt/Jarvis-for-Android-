package kz.jarvis.app

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Экран «JARVIS NETWORK»: создание сети, приглашение по QR и одноразовому
 * коду, подтверждение второго телефона, список устройств и сообщения.
 *
 * Все действия настоящие: узел открывает порт, ключ пары сохраняется только
 * после подтверждения на обоих устройствах, отзыв устройства сразу закрывает
 * ему доступ.
 */
class NetworkActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var tvState: TextView
    private var receiver: BroadcastReceiver? = null
    private var refreshing = false

    /** Последний ответ на попытку подключения: показываем на экране, а не только тостом. */
    private var pairResult: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        findViewById<TextView>(R.id.tvTitle).text = "JARVIS NETWORK"
        tvState = findViewById(R.id.tvState)
        page = findViewById(R.id.page)
        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }
        build()
    }

    override fun onResume() {
        super.onResume()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (!refreshing) build()
            }
        }
        receiver = r
        try {
            registerReceiver(r, IntentFilter(NetHub.ACTION_STATE))
        } catch (e: Exception) { }
        // вернулись в экран — поднимем связь, если её потеряли
        Thread { NetHub.resume(applicationContext) }.apply { isDaemon = true }.start()
        // входящий созвон: показываем экран звонка, а не только уведомление
        if (NetCall.state == NetStream.State.RINGING) NetCallActivity.open(this)
    }

    override fun onPause() {
        receiver?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        receiver = null
        super.onPause()
    }

    private fun build() {
        refreshing = true
        page.removeAllViews()
        buildCallCard()
        tvState.text = when {
            NetHub.isRunning() -> "узел работает"
            Prefs.netEnabled(this) -> "запускается…"
            else -> "выключена"
        }

        // -------- это устройство
        val self = Ui.card(this)
        self.addView(Ui.title(this, "Это устройство"))
        self.addView(Ui.body(this, Prefs.netDeviceName(this)))
        self.addView(Ui.dim(this, "ID: ${NetStore.shortId(this)} · " +
            "порт ${Prefs.netPort(this)} · " +
            (if (NetHub.isRunning()) "узел в сети" else "узел не запущен")))
        // честная картина сети: какой интерфейс и адрес видит сам телефон
        self.addView(Ui.dim(this, NetHub.connectionHint(this)))
        val selfRow = Ui.buttonRow(this)
        val rename = Ui.button(this, "Переименовать")
        rename.setOnClickListener { askText("Имя этого телефона", Prefs.netDeviceName(this)) {
            Ui.toast(this, NetHub.renameSelf(this, it)); build() } }
        val share = Ui.button(
            this,
            if (Prefs.netShareStatus(this)) "Состояние: делиться ✓" else "Состояние: скрыто"
        )
        share.setOnClickListener {
            NetHub.setShareStatus(this, !Prefs.netShareStatus(this)); build()
        }
        selfRow.addView(rename)
        selfRow.addView(share)
        self.addView(selfRow)
        page.addView(self)

        // -------- узел и приглашение
        val node = Ui.card(this)
        node.addView(Ui.title(this, "Соединение"))
        if (!NetHub.isRunning()) {
            node.addView(Ui.body(this, "Сеть выключена. Запустите узел — и покажите QR второму телефону."))
            val row = Ui.buttonRow(this)
            val start = Ui.button(this, "Запустить сеть", filled = true)
            start.setOnClickListener {
                val text = NetHub.start(this)
                Ui.toast(this, text)
                build()
            }
            row.addView(start)
            node.addView(row)
            page.addView(node)
            addConnectCard()
            addPeersAndMessages()
            addProbe()
            addVoiceCard()
            addNetLogCard()
            page.addView(Ui.hint(this, NetHub.help()))
            refreshing = false
            return
        }

        val invite = NetHub.invite(this)
        val text = NetHub.inviteText(this)
        node.addView(Ui.body(this, "Код подключения: ${invite?.code ?: NetStore.pairCode(this)}"))
        node.addView(Ui.dim(this, if (invite == null) {
            "Не вижу адрес — проверьте, что телефон в сети (или включите глобальное подключение)."
        } else {
            "Адрес: ${invite.host}:${invite.port} · код живёт 10 минут" +
                if (Prefs.netGlobal(this)) " · внешний" else ""
        }))
        node.addView(Ui.dim(this, if (Prefs.netGlobal(this)) {
            "Глобальное подключение: в приглашении внешний адрес. Проброс порта нужен только " +
                "если нет туннеля — с Tailscale/WireGuard роутер трогать не надо. " +
                "Шифрование то же: AES-256-GCM."
        } else {
            "Соединение внутри локальной сети. Все сообщения шифруются. " +
                "Чтобы подключаться из интернета — включите «Глобальное подключение»."
        }))
        node.addView(Ui.dim(this, NetHub.connectionHint(this)))

        val globalRow = Ui.buttonRow(this)
        val globalBtn = Ui.button(
            this,
            if (Prefs.netGlobal(this)) "Глобально: вкл ✓" else "Глобально: выкл"
        )
        globalBtn.setOnClickListener {
            Prefs.setNetGlobal(this, !Prefs.netGlobal(this))
            if (Prefs.netGlobal(this)) {
                Ui.toast(this, "Включаю: узнаю внешний адрес…")
                Thread {
                    NetGlobal.refresh(this, force = true)
                    runOnUiThread { build() }
                }.start()
            } else {
                build()
            }
        }
        // --- защищённый туннель: роутер трогать не нужно
        val tunnelCard = Ui.card(this)
        tunnelCard.addView(Ui.title(this, "Через защищённый туннель (без роутера)"))
        val tun = NetTunnel.current()
        tunnelCard.addView(Ui.body(this, if (tun == null)
            "Туннель не найден."
        else
            "${NetTunnel.label(tun.ifName)}: ${tun.ip} — этот адрес Джарвис положит в приглашение."
        ))
        tunnelCard.addView(Ui.hint(this, NetTunnel.explain()))
        val useTun = Ui.button(
            this,
            if (Prefs.netTunnel(this)) "Туннель: вкл ✓" else "Туннель: выкл"
        )
        useTun.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        useTun.setOnClickListener {
            Prefs.setNetTunnel(this, !Prefs.netTunnel(this))
            build()
        }
        tunnelCard.addView(useTun)
        val tunRow = Ui.buttonRow(this)
        val installTun = Ui.button(this, "Поставить Tailscale", filled = true)
        installTun.setOnClickListener {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(NetTunnel.TAILSCALE_MARKET))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                try {
                    startActivity(
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(NetTunnel.TAILSCALE_WEB))
                    )
                } catch (e2: Exception) {
                    Ui.toast(this, "Нет браузера и Play Market")
                }
            }
        }
        val checkTun = Ui.button(this, "Проверить туннель")
        checkTun.setOnClickListener { Ui.toast(this, NetTunnel.speech()) }
        tunRow.addView(installTun)
        tunRow.addView(checkTun)
        tunnelCard.addView(tunRow)
        page.addView(tunnelCard)

        val upnpBtn = Ui.button(this, "Открыть порт на роутере (UPnP)")
        upnpBtn.setOnClickListener {
            if (!Prefs.netGlobal(this)) {
                Prefs.setNetGlobal(this, true)
            }
            Prefs.setNetUpnp(this, true)
            upnpBtn.isEnabled = false
            upnpBtn.text = "Прошу роутер…"
            Ui.toast(this, "Ищу роутер по UPnP — это несколько секунд")
            Thread {
                val text = try {
                    NetHub.ensureGlobalPort(applicationContext, force = true)
                } catch (e: Exception) {
                    "Не смог: ${e.message?.take(60)}"
                }
                runOnUiThread {
                    upnpBtn.isEnabled = true
                    upnpBtn.text = "Открыть порт на роутере (UPnP)"
                    Ui.toast(this, text.ifBlank { "Проброс не нужен или выключен" })
                    build()
                }
            }.start()
        }
        val addrBtn = Ui.button(this, "Мой адрес из интернета")
        addrBtn.setOnClickListener {
            Ui.toast(this, "Спрашиваю внешний адрес…")
            Thread {
                val ip = NetGlobal.refresh(this, force = true)
                val text = if (ip.isBlank()) "Внешний адрес узнать не удалось — проверьте интернет."
                else "$ip:${Prefs.netPort(this)} · ${NetGlobal.explain(this)}"
                runOnUiThread { Ui.toast(this, text) }
            }.start()
        }
        globalRow.addView(globalBtn)
        globalRow.addView(addrBtn)
        node.addView(globalRow)
        node.addView(upnpBtn)
        val upnpStatus = Prefs.netUpnpStatus(this)
        if (Prefs.netGlobal(this)) {
            node.addView(Ui.hint(this, if (upnpStatus.isBlank())
                "Порт на роутере ещё не открыт: нажмите «Открыть порт на роутере» — " +
                    "Джарвис попросит роутер по UPnP. Если роутер UPnP не умеет — нужен " +
                    "ручной проброс порта ${Prefs.netPort(this)} или «белый» IP."
            else
                "Глобально: $upnpStatus"))
        }

        if (text != null) {
            val qr = QrView(this)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 260)
            )
            lp.topMargin = Ui.dp(this, 10)
            lp.bottomMargin = Ui.dp(this, 6)
            qr.layoutParams = lp
            qr.setText(text)
            node.addView(qr)
            qr.errorText()?.let { node.addView(Ui.hint(this, "QR: $it")) }
        }

        val nodeRow = Ui.buttonRow(this)
        val copy = Ui.button(this, "Копировать приглашение", filled = true)
        copy.setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java)
            clip.setPrimaryClip(ClipData.newPlainText("JARVIS NETWORK", text ?: ""))
            Ui.toast(this, "Приглашение скопировано — отправьте его второму телефону")
        }
        val newCode = Ui.button(this, "Новый код")
        newCode.setOnClickListener {
            NetStore.invalidatePairCode(this)
            NetStore.newPairCode(this)
            build()
        }
        nodeRow.addView(copy)
        nodeRow.addView(newCode)
        node.addView(nodeRow)

        val stopRow = Ui.buttonRow(this)
        val stop = Ui.button(this, "Остановить сеть")
        stop.setOnClickListener {
            NetHub.stop(this)
            build()
        }
        stopRow.addView(stop)
        node.addView(stopRow)
        page.addView(node)

        addRequests()
        addConnectCard()
        addPeersAndMessages()
        addProbe()
        page.addView(Ui.hint(this, NetHub.help()))
        refreshing = false
    }

    private fun addRequests() {
        val requests = NetStore.pairRequests(this)
        if (requests.isEmpty()) return
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Запросы на подключение"))
        for (r in requests) {
            card.addView(Ui.row(this, r.name, "С устройства ${r.deviceId.take(8)} · ${r.host}", null))
            val row = Ui.buttonRow(this)
            val ok = Ui.button(this, "Подтвердить", filled = true)
            val no = Ui.button(this, "Отклонить")
            ok.setOnClickListener { Ui.toast(this, NetHub.approve(this, r.deviceId)); build() }
            no.setOnClickListener { Ui.toast(this, NetHub.deny(this, r.deviceId)); build() }
            row.addView(ok)
            row.addView(no)
            card.addView(row)
        }
        page.addView(card)
    }

    private fun addConnectCard() {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Подключиться к другому Джарвису"))
        card.addView(Ui.dim(this, "Вставьте приглашение (текст из QR или из буфера) — " +
            "я отправлю запрос, и на втором телефоне его подтвердят."))
        val input = EditText(this).apply {
            hint = "jarvis://pair?…"
            setTextColor(getColor(R.color.text_main))
            setHintTextColor(getColor(R.color.text_dim))
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(Ui.dp(this@NetworkActivity, 10), Ui.dp(this@NetworkActivity, 8),
                Ui.dp(this@NetworkActivity, 10), Ui.dp(this@NetworkActivity, 8))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(this@NetworkActivity, 10).toFloat()
                setColor(getColor(R.color.panel_light))
                setStroke(Ui.dp(this@NetworkActivity, 1), getColor(R.color.cyan_dim))
            }
        }
        card.addView(input)
        card.addView(Ui.space(this, 8))
        val row = Ui.buttonRow(this)
        val paste = Ui.button(this, "Вставить")
        val connect = Ui.button(this, "Подключиться", filled = true)
        paste.setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java)
            val text = clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.startsWith("jarvis://pair")) {
                input.setText(text)
            } else {
                Ui.toast(this, "В буфере нет приглашения JARVIS NETWORK")
            }
        }
        connect.setOnClickListener {
            val inv = NetHub.parseInvite(input.text.toString())
            if (inv == null) {
                Ui.toast(this, "Это не приглашение JARVIS NETWORK")
                return@setOnClickListener
            }
            tvState.text = "подключаюсь…"
            connect.isEnabled = false
            Thread {
                val result = NetHub.pairWith(this, inv)
                runOnUiThread {
                    connect.isEnabled = true
                    pairResult = result
                    tvState.text = if (NetHub.isRunning()) "узел работает" else "выключена"
                    build()
                }
            }.start()
        }
        row.addView(paste)
        row.addView(connect)
        card.addView(row)
        // Ответ узла остаётся на экране: тост легко пропустить, а разбираться нужно.
        val result = TextView(this).apply {
            text = pairResult ?: "Здесь появится ответ второго телефона."
            setTextColor(
                getColor(if (pairResult == null) R.color.text_dim else R.color.text_main)
            )
            textSize = 12.5f
            setLineSpacing(Ui.dp(this@NetworkActivity, 2).toFloat(), 1f)
            setPadding(0, Ui.dp(this@NetworkActivity, 8), 0, 0)
            setTextIsSelectable(true)
        }
        card.addView(result)
        page.addView(card)
    }

    /**
     * Проверка команд «в одну кнопку»: отправляет второму телефону безобидную
     * «который час» и показывает его дословный ответ. Плюс журнал последних
     * обменов — по нему видно, доходит ли команда и что там происходит, без
     * догадок и переписки.
     */
    private fun addProbe() {
        val peers = NetStore.peers(this)
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Проверка команд"))
        card.addView(Ui.dim(this, "Отправляю второму телефону «который час» и показываю " +
            "его ответ слово в слово. Если ответа нет — команда до него не доходит."))
        if (peers.isEmpty()) {
            card.addView(Ui.body(this, "Некому отправлять: сначала подключите второй телефон."))
            page.addView(card)
            return
        }
        val p = peers.first()
        val result = TextView(this).apply {
            setTextColor(getColor(R.color.text_main))
            textSize = 13.5f
            setPadding(0, Ui.dp(this@NetworkActivity, 8), 0, 0)
        }
        val b = Ui.button(this, "Проверить «${p.name}»", filled = true)
        b.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        b.setOnClickListener {
            b.isEnabled = false
            b.text = "Жду ответ…"
            result.text = "Отправил «который час» на «${p.name}»…"
            Thread {
                val answer = NetHub.askCommand(applicationContext, p.deviceId, "который час")
                runOnUiThread {
                    b.isEnabled = true
                    b.text = "Проверить «${p.name}»"
                    result.text = "«${p.name}» ответил: $answer"
                }
            }.start()
        }
        card.addView(b)
        card.addView(result)

        val log = NetHub.exchanges()
        if (log.isNotEmpty()) {
            card.addView(Ui.space(this, 4))
            card.addView(Ui.dim(this, "Последние обмены (свежие снизу):"))
            for (line in log) card.addView(Ui.dim(this, "• $line"))
        }
        page.addView(card)
    }

    private fun addPeersAndMessages() {
        val peers = NetStore.peers(this)
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Устройства в сети (${peers.size})"))
        if (peers.isEmpty()) {
            card.addView(Ui.body(this, "Пока никого. Покажите QR второму телефону или " +
                "вставьте его приглашение."))
        }
        for (p in peers) {
            val online = p.online || NetHub.isOnline(p.deviceId)
            val battery = if (p.battery in 0..100) " · заряд ${p.battery}%" +
                (if (p.charging) " ⚡" else "") else ""
            val row = Ui.row(
                this,
                "${if (online) "●" else "○"} ${p.name}",
                if (online) "на связи$battery" else "не в сети · последняя связь " +
                    CalendarStore.relativeDay(p.lastSeen) + " " + CalendarStore.timeText(p.lastSeen)
            ) { menuPeer(p) }
            card.addView(row)
        }
        if (peers.isNotEmpty()) {
            val again = Ui.button(this, "Переподключиться")
            again.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            again.setOnClickListener {
                again.isEnabled = false
                again.text = "Пробую…"
                Thread {
                    val text = NetHub.reconnectNow(applicationContext)
                    runOnUiThread {
                        again.isEnabled = true
                        again.text = "Переподключиться"
                        pairResult = text
                        build()
                    }
                }.start()
            }
            card.addView(again)

            // --- проверка голосовых без сети: микрофон и кодек
            val stashed = VoiceNote.stashed(this)
            if (stashed != null) {
                val pending = Ui.button(
                    this,
                    "Отправить отложенное голосовое (${stashed.bytes.size / 1024} КБ)"
                )
                pending.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
                pending.setOnClickListener {
                    pending.isEnabled = false
                    Thread {
                        val text = NetHub.flushPendingVoice(applicationContext)
                            ?: "Узел ещё не на связи — отправлю сам, как только появится."
                        runOnUiThread {
                            pending.isEnabled = true
                            Ui.toast(this, text)
                            build()
                        }
                    }.start()
                }
                card.addView(pending)
            }
            val micTest = Ui.button(this, "Проверить микрофон и запись")
            micTest.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            micTest.setOnClickListener {
                micTest.isEnabled = false
                micTest.text = "Записываю 2 секунды…"
                Thread {
                    // микрофон у службы распознавания — на время записи забираем его
                    WakeWordService.pauseMic(applicationContext)
                    try { Thread.sleep(300) } catch (e: InterruptedException) { }
                    val clip = try {
                        VoiceNote.recordClip(applicationContext, 2)
                    } finally {
                        WakeWordService.resumeMic(applicationContext)
                    }
                    val text = if (clip == null)
                        "Микрофон не дал данных: проверьте разрешение на микрофон."
                    else
                        "Записал ${clip.bytes.size / 1024} КБ в формате ${clip.format.uppercase()} " +
                            "(${clip.seconds} сек.). В сеть уйдёт ${clip.wireSize() / 1024} КБ."
                    val file = clip?.let { VoiceNote.save(applicationContext, it.bytes, "тест", it.ext) }
                    runOnUiThread {
                        micTest.isEnabled = true
                        micTest.text = "Проверить микрофон и запись"
                        Ui.toast(this, text)
                        if (file != null) {
                            val play = Ui.button(this, "Прослушать запись")
                            play.setOnClickListener { VoiceNote.play(this, file) }
                            card.addView(play)
                        }
                        build()
                    }
                }.start()
            }
            card.addView(micTest)
            card.addView(Ui.hint(this, "Если голосовое не уходит — сначала эта проверка: она " +
                "показывает, работает ли микрофон и кодек, без второго телефона. Всё, что " +
                "происходит при отправке, пишется в журнал сети."))

            card.addView(Ui.dim(this, "Связь восстанавливается сама: раз в 15 секунд, " +
                "пока приложение открыто хотя бы на одном из телефонов. Кнопка — попытка сразу."))
        }
        page.addView(card)

        val log = Ui.card(this)
        log.addView(Ui.title(this, "Сообщения"))
        val inbox = NetStore.inbox(this)
        val outbox = NetStore.outbox(this)
        val all = (inbox + outbox).sortedByDescending { it.at }.take(15)
        if (all.isEmpty()) log.addView(Ui.body(this, "Сообщений пока нет."))
        for (m in all) {
            val arrow = if (m.incoming) "←" else "→"
            log.addView(Ui.body(this, "$arrow ${m.deviceName}: ${m.text}"))
            log.addView(Ui.dim(this, CalendarStore.relativeDay(m.at) + ", " +
                CalendarStore.timeText(m.at)))
        }
        page.addView(log)
    }

    /**
     * Журнал сети: что именно происходило при отправке — и кнопка «Отправить»,
     * чтобы прислать строки владельцу, а не описывать словами.
     */
    /**
     * Карточка созвона: видно, кто звонит и что происходит, кнопки — как в
     * телефонном вызове. Полноэкранная картинка — в [NetCallActivity].
     */
    private fun buildCallCard() {
        if (!NetCall.isBusy()) return
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Созвон"))
        card.addView(Ui.body(this, NetStream.statusLine(
            NetCall.state, NetCall.peerName, NetCall.muted
        )))
        if (NetCall.lastError.isNotBlank()) card.addView(Ui.dim(this, NetCall.lastError))
        val row = Ui.buttonRow(this)
        when (NetCall.state) {
            NetStream.State.RINGING -> {
                val yes = Ui.button(this, "Ответить", filled = true)
                yes.setOnClickListener { Ui.toast(this, NetCall.accept(this)); build() }
                val no = Ui.button(this, "Отклонить")
                no.setOnClickListener { Ui.toast(this, NetCall.decline(this)); build() }
                row.addView(yes)
                row.addView(no)
            }
            NetStream.State.ACTIVE -> {
                val open = Ui.button(this, "Открыть экран", filled = true)
                open.setOnClickListener { NetCallActivity.open(this) }
                val end = Ui.button(this, "Положить трубку")
                end.setOnClickListener { Ui.toast(this, NetCall.hangUp(this)); build() }
                row.addView(open)
                row.addView(end)
            }
            else -> {
                val wait = Ui.button(this, "Открыть")
                wait.setOnClickListener { NetCallActivity.open(this) }
                val cancel = Ui.button(this, "Отменить")
                cancel.setOnClickListener { Ui.toast(this, NetCall.hangUp(this)); build() }
                row.addView(wait)
                row.addView(cancel)
            }
        }
        card.addView(row)
        page.addView(card)
    }

    /**
     * Карточка голосовых: честный итог последней отправки (дошло или нет) и
     * прослушивание последнего принятого — чтобы «не отправляется» перестало
     * быть догадкой.
     */
    private fun addVoiceCard() {
        val report = NetHub.lastVoiceReport
        val last = VoiceNote.lastFile(this)
        if (report.isBlank() && last == null) return
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Голосовые"))
        val sent = NetHub.lastVoiceMemo()
        card.addView(Ui.body(this, if (sent.isBlank()) "Пока не отправлял." else sent))
        if (report.isNotBlank()) card.addView(Ui.dim(this, "Последнее: $report"))
        if (last != null) {
            val kb = (last.length() / 1024).coerceAtLeast(1)
            card.addView(Ui.dim(this, "Принято последним: $kb КБ · ${last.name}"))
            val play = Ui.button(this, "Прослушать принятое")
            play.setOnClickListener { VoiceNote.play(this, last) }
            card.addView(play)
        }
        card.addView(Ui.hint(this, "Отправитель теперь ждёт подтверждения: если второй телефон " +
            "не ответил, запись повторяется и откладывается до связи — в журнале видно каждый шаг."))
        page.addView(card)
    }

    private fun addNetLogCard() {
        AutoLog.attach(this)
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Журнал сети"))
        val lines = AutoLog.tail(200).lines()
            .filter { it.contains("сеть:") || it.contains("глобально:") || it.contains("звонок:") }
        val body = lines.takeLast(40).joinToString("\n")
            .ifBlank { "(пока пусто: отправок ещё не было)" }
        card.addView(Ui.hint(this, "Отправки, записи голосовых и подключения. " +
            "Если что-то не уходит — пришлите эти строки, по ним видно, где встало."))
        val tv = android.widget.TextView(this).apply {
            text = body
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFDFDFDF.toInt())
            setTextIsSelectable(true)
        }
        card.addView(tv)
        val share = Ui.button(this, "Отправить журнал")
        share.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        share.setOnClickListener {
            val full = "Журнал сети Джарвиса (${Updater.localVersion(this)})\n$body"
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Журнал сети Джарвиса")
                putExtra(Intent.EXTRA_TEXT, full)
            }
            try {
                startActivity(Intent.createChooser(send, "Отправить журнал"))
            } catch (e: Exception) {
                try {
                    val clip = getSystemService(ClipboardManager::class.java)
                    clip.setPrimaryClip(ClipData.newPlainText("журнал сети", full))
                    Ui.toast(this, "Скопировал журнал в буфер")
                } catch (e2: Exception) {
                    Ui.toast(this, "Не смог отправить журнал")
                }
            }
        }
        card.addView(share)
        page.addView(card)
    }

    private fun menuPeer(p: NetStore.Peer) {
        val items = arrayOf(
            "Созвон: показать свой экран и говорить",
            "Написать сообщение",
            "Голосовое сообщение (5 секунд)",
            "Спросить заряд батареи",
            "Переименовать устройство",
            "Удалить из сети (отозвать доступ)"
        )
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        if (NetCall.isBusy()) {
                            Ui.toast(this, NetStream.busySpeech())
                        } else if (!NetHub.isOnline(p.deviceId)) {
                            Ui.toast(this, NetStream.offlineSpeech(p.name))
                        } else {
                            Ui.toast(this, NetCall.invite(this, p.deviceId, p.name))
                            NetCallActivity.open(this)
                        }
                    }
                    1 -> askText("Что передать «${p.name}»?", "") { text ->
                        Ui.toast(this, NetHub.sendText(this, p.deviceId, text)); build()
                    }
                    2 -> recordVoice(p)
                    3 -> askBattery(p)
                    4 -> askText("Новое имя устройства", p.name) { name ->
                        Ui.toast(this, NetHub.renameDevice(this, p.deviceId, name)); build()
                    }
                    5 -> AlertDialog.Builder(this)
                        .setTitle("Удалить «${p.name}»?")
                        .setMessage("Устройство потеряет доступ к сети, ключ пары будет удалён.")
                        .setPositiveButton("Удалить") { _, _ ->
                            Ui.toast(this, NetHub.revoke(this, p.deviceId)); build()
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun recordVoice(p: NetStore.Peer) {
        tvState.text = "записываю 5 сек…"
        Thread {
            val result = NetHub.sendVoice(this, p.deviceId, 5)
            runOnUiThread {
                tvState.text = "узел работает"
                Ui.toast(this, result)
                build()
            }
        }.start()
    }

    private fun askBattery(p: NetStore.Peer) {
        tvState.text = "спрашиваю…"
        Thread {
            val result = NetHub.askTask(this, p.deviceId, NetProtocol.Task.BATTERY)
            runOnUiThread {
                tvState.text = "узел работает"
                AlertDialog.Builder(this)
                    .setTitle(p.name)
                    .setMessage(result)
                    .setPositiveButton("Озвучить") { _, _ ->
                        if (Prefs.ttsOn(this)) Speaker.once(this, result)
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
            }
        }.start()
    }

    private fun askText(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setTextColor(getColor(R.color.text_main))
            setPadding(Ui.dp(this@NetworkActivity, 12), Ui.dp(this@NetworkActivity, 8),
                Ui.dp(this@NetworkActivity, 12), Ui.dp(this@NetworkActivity, 8))
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@NetworkActivity, 16), Ui.dp(this@NetworkActivity, 8),
                Ui.dp(this@NetworkActivity, 16), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("Готово") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) onOk(text)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
