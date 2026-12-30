package kz.jarvis.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Хранилище сети Джарвисов: личность устройства (id + ключевая пара),
 * подключённые устройства с их ключами пары, входящие сообщения, очередь
 * недоставленных и запросы на подключение.
 *
 * Закрытый ключ устройства лежит в SharedPreferences в зашифрованном виде:
 * ключ шифрования AES-256 создан в Android Keystore и не покидает его.
 */
object NetStore {

    private const val PREF = "jarvis_network_store"
    private const val K_ID = "device_id"
    private const val K_PRIV = "private_key_enc"
    private const val K_PUB = "public_key"
    private const val K_PEERS = "peers"
    private const val K_INBOX = "inbox"
    private const val K_VOICE = "voice_seen"

    private const val K_OUTBOX = "outbox"
    private const val K_REQUESTS = "requests"
    private const val K_PAIR_CODE = "pair_code"
    private const val K_PAIR_CODE_AT = "pair_code_at"
    private const val K_SERVER = "server_running"

    private const val ALIAS = "jarvis_network_key"
    private const val MAX_INBOX = 200
    private const val MAX_OUTBOX = 200

    /** Подключённое устройство. */
    data class Peer(
        val deviceId: String,
        val name: String,
        val publicKey: String,
        val pairKey: String,       // hex
        val host: String,          // LAN-адрес узла (для повторного подключения)
        val port: Int,
        val addedAt: Long,
        val lastSeen: Long,
        val online: Boolean = false,
        val battery: Int = -1,
        val charging: Boolean = false,
        val os: String = ""
    )

    /** Запрос на подключение, ждущий решения пользователя. */
    data class PairRequest(
        val deviceId: String,
        val name: String,
        val publicKey: String,
        val pairKey: String,
        val host: String,
        val port: Int,
        val at: Long
    )

    /** Сообщение в журнале сети. */
    data class StoredMessage(
        val deviceId: String,
        val deviceName: String,
        val text: String,
        val at: Long,
        val incoming: Boolean,
        val type: String
    )

    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // ------------------------------------------------------------- личность

    /** Постоянный идентификатор этого устройства. */
    fun deviceId(c: Context): String {
        val sp = sp(c)
        val saved = sp.getString(K_ID, null)
        if (!saved.isNullOrBlank()) return saved
        val id = UUID.randomUUID().toString()
        sp.edit().putString(K_ID, id).apply()
        return id
    }

    /** Короткая форма id для интерфейса. */
    fun shortId(c: Context): String = deviceId(c).take(8).uppercase()

    fun publicKeyText(c: Context): String {
        val sp = sp(c)
        val saved = sp.getString(K_PUB, null)
        if (!saved.isNullOrBlank()) return saved
        val pair = NetCrypto.newKeyPair()
        saveIdentity(c, pair)
        return NetCrypto.publicText(pair.public)
    }

    fun privateKey(c: Context): PrivateKey? {
        val sp = sp(c)
        if (sp.getString(K_PUB, null).isNullOrBlank()) publicKeyText(c)
        val enc = sp.getString(K_PRIV, null) ?: return null
        val raw = KeystoreBox.open(c, enc) ?: return null
        return try {
            java.security.KeyFactory.getInstance("EC")
                .generatePrivate(java.security.spec.PKCS8EncodedKeySpec(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun publicKey(c: Context): PublicKey? = NetCrypto.publicFromText(publicKeyText(c))

    private fun saveIdentity(c: Context, pair: java.security.KeyPair) {
        val enc = KeystoreBox.seal(c, pair.private.encoded)
        sp(c).edit()
            .putString(K_PUB, NetCrypto.publicText(pair.public))
            .putString(K_PRIV, enc)
            .apply()
    }

    // -------------------------------------------------------------- устройства

    fun peers(c: Context): List<Peer> {
        val raw = sp(c).getString(K_PEERS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Peer(
                    deviceId = o.optString("id"),
                    name = o.optString("name"),
                    publicKey = o.optString("pub"),
                    pairKey = o.optString("key"),
                    host = o.optString("host"),
                    port = o.optInt("port", Prefs.netPort(c)),
                    addedAt = o.optLong("added"),
                    lastSeen = o.optLong("seen"),
                    battery = o.optInt("battery", -1),
                    charging = o.optBoolean("charging", false),
                    os = o.optString("os")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun peer(c: Context, deviceId: String): Peer? = peers(c).firstOrNull { it.deviceId == deviceId }

    fun savePeer(c: Context, peer: Peer) {
        val list = peers(c).filterNot { it.deviceId == peer.deviceId } + peer
        writePeers(c, list)
    }

    fun updatePeer(c: Context, deviceId: String, change: (Peer) -> Peer) {
        val list = peers(c)
        val idx = list.indexOfFirst { it.deviceId == deviceId }
        if (idx < 0) return
        val out = list.toMutableList()
        out[idx] = change(out[idx])
        writePeers(c, out)
    }

    fun removePeer(c: Context, deviceId: String) {
        writePeers(c, peers(c).filterNot { it.deviceId == deviceId })
    }

    private fun writePeers(c: Context, list: List<Peer>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("id", p.deviceId)
                    .put("name", p.name)
                    .put("pub", p.publicKey)
                    .put("key", p.pairKey)
                    .put("host", p.host)
                    .put("port", p.port)
                    .put("added", p.addedAt)
                    .put("seen", p.lastSeen)
                    .put("battery", p.battery)
                    .put("charging", p.charging)
                    .put("os", p.os)
            )
        }
        sp(c).edit().putString(K_PEERS, arr.toString()).apply()
    }

    // ---------------------------------------------------------- запросы на вход

    fun pairRequests(c: Context): List<PairRequest> {
        val raw = sp(c).getString(K_REQUESTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PairRequest(
                    o.optString("id"), o.optString("name"), o.optString("pub"),
                    o.optString("key"), o.optString("host"), o.optInt("port"), o.optLong("at")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addPairRequest(c: Context, r: PairRequest) {
        val list = pairRequests(c).filterNot { it.deviceId == r.deviceId } + r
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("id", p.deviceId).put("name", p.name).put("pub", p.publicKey)
                    .put("key", p.pairKey).put("host", p.host).put("port", p.port)
                    .put("at", p.at)
            )
        }
        sp(c).edit().putString(K_REQUESTS, arr.toString()).apply()
    }

    fun removePairRequest(c: Context, deviceId: String) {
        val list = pairRequests(c).filterNot { it.deviceId == deviceId }
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("id", p.deviceId).put("name", p.name).put("pub", p.publicKey)
                    .put("key", p.pairKey).put("host", p.host).put("port", p.port)
                    .put("at", p.at)
            )
        }
        sp(c).edit().putString(K_REQUESTS, arr.toString()).apply()
    }

    // ------------------------------------------------------------- сообщения

    fun inbox(c: Context): List<StoredMessage> = readMessages(c, K_INBOX)

    fun outbox(c: Context): List<StoredMessage> = readMessages(c, K_OUTBOX)

    private fun readMessages(c: Context, key: String): List<StoredMessage> {
        val raw = sp(c).getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                StoredMessage(
                    o.optString("id"), o.optString("name"), o.optString("text"),
                    o.optLong("at"), o.optBoolean("in"), o.optString("type")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun appendMessage(c: Context, key: String, m: StoredMessage, max: Int) {
        val list = (readMessages(c, key) + m).takeLast(max)
        val arr = JSONArray()
        for (x in list) {
            arr.put(
                JSONObject()
                    .put("id", x.deviceId).put("name", x.deviceName).put("text", x.text)
                    .put("at", x.at).put("in", x.incoming).put("type", x.type)
            )
        }
        sp(c).edit().putString(key, arr.toString()).apply()
    }

    fun addIncoming(c: Context, m: StoredMessage) = appendMessage(c, K_INBOX, m, MAX_INBOX)

    /**
     * Такой же текст от того же устройства уже был недавно?
     *
     * Нужно после перезапуска: второй телефон присылает очередь сообщений
     * заново, и старое не должно ни озвучиваться, ни попадать в «Сообщения»
     * второй раз (именно из-за этого Джарвис читал журнал вслух).
     */
    fun duplicateIncoming(
        c: Context,
        from: String,
        text: String,
        windowMs: Long = 10 * 60_000L
    ): Boolean {
        val now = System.currentTimeMillis()
        val t = text.trim()
        if (t.isEmpty()) return false
        return inbox(c).any {
            it.incoming && it.deviceId == from && it.text.trim() == t && now - it.at <= windowMs
        }
    }

    fun addOutgoing(c: Context, m: StoredMessage) = appendMessage(c, K_OUTBOX, m, MAX_OUTBOX)

    /**
     * Первый раз видим это голосовое — true; повтор (та же метка) — false.
     *
     * Нужно, чтобы повторная отправка после обрыва связи не проигрывала запись
     * дважды, и при этом два РАЗНЫХ голосовых одинаковой длины не считались
     * одним и тем же (это была настоящая причина «голосовые не доходят»).
     */
    fun markVoice(c: Context, vid: String): Boolean {
        if (vid.isBlank()) return true
        val sp = sp(c)
        val now = System.currentTimeMillis()
        val fresh = NetProtocol.freshVoiceMarks(
            (sp.getStringSet(K_VOICE, emptySet()) ?: emptySet()).toList(), now
        )
        val freshVid = NetProtocol.voiceIsNew(fresh, vid)
        val next = (fresh + NetProtocol.voiceMark(vid, now)).takeLast(60).toSet()
        try { sp.edit().putStringSet(K_VOICE, next).apply() } catch (e: Exception) { }
        return freshVid || vid.isBlank()
    }

    /** Сообщения, которые не удалось отправить: их отправим после подключения. */
    fun queue(c: Context, m: StoredMessage) = appendMessage(c, K_OUTBOX, m, MAX_OUTBOX)

    fun clearQueue(c: Context) = sp(c).edit().putString(K_OUTBOX, "[]").apply()

    fun clearInbox(c: Context) = sp(c).edit().putString(K_INBOX, "[]").apply()

    // ------------------------------------------------------ состояние узла

    fun serverRunning(c: Context): Boolean = sp(c).getBoolean(K_SERVER, false)
    fun setServerRunning(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_SERVER, v).apply()

    /** Текущий одноразовый код подключения. */
    /** Сколько живёт код приглашения. */
    const val CODE_TTL_MS = 10 * 60_000L

    /**
     * Действующий код приглашения или null, если его нет и он истёк.
     * Ничего не создаёт — этим пользуется узел при проверке гостя.
     */
    fun pairCodeOrNull(c: Context): String? {
        val sp = sp(c)
        val code = sp.getString(K_PAIR_CODE, null)
        val at = sp.getLong(K_PAIR_CODE_AT, 0L)
        if (code.isNullOrBlank() || System.currentTimeMillis() - at > CODE_TTL_MS) return null
        return code
    }

    /** Код для приглашения: выпускает новый, если прежний истёк или использован. */
    fun pairCode(c: Context): String = pairCodeOrNull(c) ?: newPairCode(c)

    fun newPairCode(c: Context): String {
        val code = NetCrypto.pairingCode()
        sp(c).edit().putString(K_PAIR_CODE, code)
            .putLong(K_PAIR_CODE_AT, System.currentTimeMillis()).apply()
        return code
    }

    fun pairCodeAge(c: Context): Long =
        System.currentTimeMillis() - sp(c).getLong(K_PAIR_CODE_AT, 0L)

    fun invalidatePairCode(c: Context) =
        sp(c).edit().remove(K_PAIR_CODE).remove(K_PAIR_CODE_AT).apply()
}

/**
 * Шифрование секретов (закрытого ключа) ключом из Android Keystore.
 * Если Keystore недоступен, данные всё равно сохраняются — но без шифрования;
 * это осознанный компромисс, чтобы сеть работала на любых прошивках.
 */
private object KeystoreBox {

    private const val ALIAS = "jarvis_network_box"

    private fun secretKey(): SecretKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: run {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            gen.generateKey()
        }
    } catch (e: Exception) {
        null
    }

    fun seal(c: Context, data: ByteArray): String {
        val key = secretKey() ?: return "raw:" + Base64.encodeToString(data, Base64.NO_WRAP)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(data)
            "ks:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (e: Exception) {
            "raw:" + Base64.encodeToString(data, Base64.NO_WRAP)
        }
    }

    fun open(c: Context, packed: String): ByteArray? = try {
        if (packed.startsWith("raw:")) {
            Base64.decode(packed.removePrefix("raw:"), Base64.NO_WRAP)
        } else {
            val parts = packed.removePrefix("ks:").split(':')
            val key = secretKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key,
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
        }
    } catch (e: Exception) {
        null
    }
}
