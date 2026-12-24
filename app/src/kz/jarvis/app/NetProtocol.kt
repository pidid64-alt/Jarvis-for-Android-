package kz.jarvis.app

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Протокол сети Джарвисов (JNP — Jarvis Network Protocol).
 *
 * Формат кадра — одна строка без переводов строк:
 * `JNP1|ТИП|id|метка_времени|от|кому|ключ=значение&ключ=значение`
 *
 * Поля кодируются URL-кодировкой, поэтому любой текст (в том числе base64
 * голосового сообщения) проходит без экранирования. Неизвестные типы
 * сообщений и лишние поля не ломают разбор — протокол расширяемый.
 *
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object NetProtocol {

    const val VERSION = "JNP1"

    /** Типы сообщений протокола. */
    enum class Type {
        PAIR_REQUEST,
        PAIR_OK,
        PAIR_DENY,
        TEXT_MESSAGE,
        VOICE_MESSAGE,
        STATUS_UPDATE,
        DEVICE_ONLINE,
        DEVICE_OFFLINE,
        TASK_REQUEST,
        TASK_RESPONSE,
        NOTIFICATION,
        PING,
        PONG,
        REVOKE,
        BYE;

        companion object {
            fun of(raw: String): Type? = values().firstOrNull { it.name == raw }
        }
    }

    /** Поля, которые используются несколькими типами сообщений. */
    object Field {
        const val TEXT = "text"
        const val NAME = "name"
        const val DEVICE_ID = "device"
        const val PUBLIC_KEY = "pub"
        const val NONCE = "nonce"
        const val PROOF = "proof"
        const val CODE = "code"
        const val TASK = "task"
        const val RESULT = "result"
        const val OK = "ok"
        const val BATTERY = "battery"
        const val CHARGING = "charging"
        const val NETWORK = "network"
        const val APP = "app"
        const val TITLE = "title"
        const val AUDIO = "audio"      // base64 WAV
        const val SECONDS = "sec"
        const val REASON = "reason"
        const val HOST = "host"
        const val PORT = "port"
        const val TARGET = "target"
    }

    /** Задачи, которые один Джарвис может попросить выполнить другого. */
    object Task {
        const val BATTERY = "battery"
        const val STATUS = "status"
        const val TIME = "time"
        const val PING = "ping"
    }

    data class Msg(
        val type: Type,
        val id: String,
        val ts: Long,
        val from: String,
        val to: String,
        val fields: Map<String, String> = emptyMap()
    ) {
        fun field(key: String): String = fields[key].orEmpty()

        fun with(vararg pairs: Pair<String, String>): Msg =
            copy(fields = fields + pairs.toMap())
    }

    private const val SEP = '|'

    fun encode(m: Msg): String {
        val sb = StringBuilder(160)
        sb.append(VERSION).append(SEP)
            .append(m.type.name).append(SEP)
            .append(safe(m.id)).append(SEP)
            .append(m.ts).append(SEP)
            .append(safe(m.from)).append(SEP)
            .append(safe(m.to)).append(SEP)
        var first = true
        for ((k, v) in m.fields) {
            if (k.isEmpty() || v.isEmpty()) continue
            if (!first) sb.append('&')
            sb.append(URLEncoder.encode(k, "UTF-8")).append('=')
                .append(URLEncoder.encode(v, "UTF-8"))
            first = false
        }
        return sb.toString()
    }

    fun decode(line: String): Msg? {
        val raw = line.trim()
        if (raw.length > 600_000) return null
        val parts = raw.split(SEP, limit = 7)
        if (parts.size != 7 || parts[0] != VERSION) return null
        val type = Type.of(parts[1]) ?: return null
        val id = un(parts[2])
        val ts = parts[3].toLongOrNull() ?: return null
        val from = un(parts[4])
        val to = un(parts[5])
        if (id.isEmpty() || from.isEmpty()) return null
        val fields = LinkedHashMap<String, String>()
        if (parts[6].isNotEmpty()) {
            for (pair in parts[6].split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                try {
                    fields[un(pair.substring(0, eq))] = un(pair.substring(eq + 1))
                } catch (e: Exception) {
                    // битое поле пропускаем: остальные всё равно полезны
                }
            }
        }
        return Msg(type, id, ts, from, to, fields)
    }

    private fun safe(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun un(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) {
        s
    }

    /** Сообщение типа [type] от [from] к [to] с новым id и текущим временем. */
    fun make(
        type: Type,
        from: String,
        to: String,
        fields: Map<String, String> = emptyMap(),
        now: Long = System.currentTimeMillis(),
        id: String = NetCrypto.hex(NetCrypto.random(8))
    ): Msg = Msg(type, id, now, from, to, fields)

    const val MAX_SKEW_MS = 5 * 60 * 1000L

    /** Не слишком ли старое сообщение (защита от повторного воспроизведения). */
    fun isFresh(ts: Long, now: Long = System.currentTimeMillis()): Boolean =
        ts in (now - MAX_SKEW_MS)..(now + MAX_SKEW_MS)

    /**
     * Защита от повторного воспроизведения: каждый id принимается один раз.
     * Хранит последние [capacity] идентификаторов.
     */
    class ReplayGuard(private val capacity: Int = 256) {
        private val seen = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > capacity
        }

        fun accept(id: String, ts: Long, now: Long = System.currentTimeMillis()): Boolean =
            synchronized(seen) {
                if (!isFresh(ts, now)) return false
                if (seen.containsKey(id)) return false
                seen[id] = true
                true
            }

        fun clear() = synchronized(seen) { seen.clear() }
    }

    /**
     * Текст для озвучки при получении сообщения:
     * «Иван (второй Джарвис) передаёт: я скоро буду».
     */
    fun incomingSpeech(deviceName: String, text: String): String {
        val who = deviceName.trim().ifEmpty { "другой Джарвис" }
        return "$who передаёт: $text"
    }
}
