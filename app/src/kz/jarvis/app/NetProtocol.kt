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
        // подтверждение доставки голосового: отправитель не гадает, а знает
        VOICE_ACK,
        NOTIFICATION,
        // созвон в сети: экран и голос
        CALL_INVITE,
        CALL_ACCEPT,
        CALL_DECLINE,
        CALL_END,
        SCREEN_FRAME,
        AUDIO_FRAME,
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
        const val AUDIO = "audio"      // base64: AAC (ADTS) или WAV
        const val FORMAT = "fmt"       // "aac" | "wav"
        const val IMAGE = "img"        // base64 JPEG: кадр экрана в созвоне
        const val SEQ = "seq"          // номер кадра: по нему видно пропуски
        const val PCM = "pcm"          // base64 PCM 16 кГц моно: голос в созвоне
        const val SECONDS = "sec"
        const val VID = "vid"          // опознаватель голосового: повтор не играем дважды
        const val SIZE = "size"        // размер принятого голосового в подтверждении
        const val AUTO = "auto"        // "1" — это повтор из очереди, а не новое сообщение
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
        const val BRIEF = "brief"          // «что у второго по плану»
        const val STORAGE = "storage"      // свободная память
        const val NET = "net"              // сеть и локальный адрес
        const val FIND = "find"            // «найди телефон»: громкий сигнал
        const val FLASH_ON = "flash_on"    // фонарик на втором устройстве
        const val FLASH_OFF = "flash_off"

        /** Любая команда голосом: текст летит на другое устройство и там
         *  выполняется обычным движком команд (нужно «полное управление»). */
        const val CMD = "cmd"

        /** Просьбы-действия меняют состояние второго телефона, а не только читают. */
        fun isAction(task: String): Boolean =
            task == FIND || task == FLASH_ON || task == FLASH_OFF

        /** Что попросить, судя по фразе после «…джарвиса»; null — не поняли. */
        fun fromSpeech(what: String): String? {
            val s = what.lowercase()
            return when {
                Regex("фонар|фонарик|вспышк|подсветк").containsMatchIn(s) ->
                    if (Regex("выключи|отключи|погаси|потуши").containsMatchIn(s))
                        FLASH_OFF else FLASH_ON
                Regex("найди|ищи|искать|подай сигнал|позвони|где ты|где телефон")
                    .containsMatchIn(s) -> FIND
                Regex("план|календар|встреч|расписан|дела").containsMatchIn(s) -> BRIEF
                Regex("памят|диск|хранилищ|места|свободн").containsMatchIn(s) -> STORAGE
                Regex("оператор|сеть|сети|ip|ай-пи|вай|wi-?fi|интернет")
                    .containsMatchIn(s) -> NET
                Regex("заряд|батаре|аккумул|энерг").containsMatchIn(s) -> BATTERY
                Regex("время|час|который").containsMatchIn(s) -> TIME
                Regex("статус|состояни|как дела|всё ли хорошо|все ли хорошо")
                    .containsMatchIn(s) -> STATUS
                Regex("пинг|связь есть|ты на связи").containsMatchIn(s) -> PING
                else -> null
            }
        }
    }

    /**
     * Начинается ли текст с действия, которое должен выполнить другой телефон:
     * «поставь громкость на максимум», «включи фонарик», «громкость на максимум».
     *
     * Зачем: «скажи второму джарвису поставь громкость на максимум» — это
     * просьба ВЫПОЛНИТЬ, а «скажи второму джарвису что я задержусь» — сообщение.
     * Различаем по первому слову: глагол-действие → команда, «что/чтобы/я» → текст.
     */
    fun looksLikeCommand(text: String): Boolean {
        var s = text.trim().lowercase(java.util.Locale.ROOT).replace('ё', 'е')
        if (s.isEmpty()) return false
        // «передай второму, чтобы поставил громкость» — это приказ, а не записка.
        // «чтобы» снимаем и смотрим на глагол; «что я задержусь» — остаётся запиской.
        s = s.replace(Regex("^(?:чтобы|чтоб)\\s+(?:ты\\s+|он\\s+|она\\s+)?"), "").trim()
        if (s.isEmpty()) return false
        if (Regex("^(?:что|я|мы|он|она|они|мне|нам|это|там|тут|меня|нас)\\b").containsMatchIn(s)) {
            return false
        }
        return CMD_START.containsMatchIn(s)
    }

    /**
     * Начало действия. Держим основы, а не целые слова: «поставь», «поставил»,
     * «поставьте», «включи», «включил», «включите» — всё это приказ.
     */
    private val CMD_START = Regex(
        "^(?:постав|включ|выключ|откр|запуст|переключ|перевед|сдел|установ|позвон|" +
            "набер|напиш|проигр|вруб|убав|прибав|выполн|заблокир|разбуд|" +
            "перезагруз|сверн|закр|громкост|яркост|фонарик|фонар|будильник|таймер|" +
            "экран|звук|без звука|вибро|спи|поищи|покажи)"
    )

    /** Глаголы, с которых начинается «передай/скажи второму джарвису …». */
    private val PEER_VERB = Regex(
        "^(?:скажи|передай|сообщи|напиши|выполни|сделай|запусти)\\s+"
    )

    /** Формы порядковых, которыми называют второй телефон (не «первое слово»). */
    private val PEER_ORDINAL = Regex(
        "^(?:первому|первой|первого|второму|второй|второго|третьему|третьей|" +
            "третьего|четвертому|четвертой|четвертого)$"
    )

    /** Слова-маркеры устройства: «джарвису», «телефону», «устройству». */
    private val PEER_NOUN = Regex("^(?:джарвис|телефон|устройств|смартфон)[а-я]*$")

    /**
     * Адресат без предлога «на»: «второму джарвису громкость на максимум»,
     * «скажи второму поставь громкость на максимум», «передай второму, что я
     * задержусь». Возвращает (как назвали адресата, что ему передать).
     *
     * null — фраза не про другое устройство: её должны разобрать остальные
     * правила («скажи всем джарвисам …» — это вещание, «второй раз» — не адрес).
     */
    fun peerTarget(phrase: String): Pair<String, String>? {
        var s = phrase.trim().lowercase(java.util.Locale.ROOT).replace('ё', 'е')
        if (s.isEmpty()) return null
        val hadVerb = PEER_VERB.containsMatchIn(s)
        if (hadVerb) s = PEER_VERB.replace(s, "").trim()
        s = s.removePrefix("на ").trim()
        if (s.isEmpty()) return null

        val tokens = s.split(Regex("\\s+")).toMutableList()
        val who = tokens.first().trim(',', ':', ';')
        if (!PEER_ORDINAL.matches(who)) return null
        tokens.removeAt(0)

        // «джарвису», «телефону» после адресата — часть обращения, не команда
        var nouns = 0
        while (tokens.isNotEmpty() && PEER_NOUN.matches(tokens.first().trim(',', ':', ';'))) {
            tokens.removeAt(0)
            nouns++
        }
        // без глагола и без слова-маркера «второй раз …» — это не адресат
        if (!hadVerb && nouns == 0) return null

        val body = tokens.joinToString(" ").trim().trimStart(',', ':', ';').trim()
        if (body.length < 2) return null
        return who to body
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

    /**
     * Повтор из очереди (а не новое сообщение)? Только такие сообщения можно
     * отбрасывать как дубли: раньше отбрасывался любой повтор текста за
     * 10 минут — и второе голосовое с той же длительностью («голосовое
     * сообщение, 5 сек.») молча пропадало, хотя отправка была успешной.
     */
    fun isReplay(m: Msg): Boolean = m.field(Field.AUTO) == "1"

    /** Это голосовое мы ещё не принимали? (сравнение по опознавателю, не по тексту) */
    fun voiceIsNew(marks: List<String>, vid: String): Boolean =
        vid.isBlank() || marks.none { it.substringBefore('|') == vid }

    /** Метка «уже принято» для голосовых: опознаватель плюс время. */
    fun voiceMark(vid: String, now: Long = System.currentTimeMillis()): String = "$vid|$now"

    /**
     * Оставляет только свежие метки голосовых: старые не нужны, а список не
     * должен расти бесконечно.
     */
    fun freshVoiceMarks(
        marks: List<String>,
        now: Long = System.currentTimeMillis(),
        windowMs: Long = 15 * 60_000L
    ): List<String> = marks.filter { m ->
        val at = m.substringAfterLast('|', "").toLongOrNull() ?: return@filter false
        now - at <= windowMs && at - now <= windowMs
    }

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
     * Рукопожатие: служебные строки до шифрованного канала.
     *
     * `HELLO|режим|id|имя|ключ|nonce|proof` — приветствие вызывающего;
     * `HELLO_OK|id|имя|ключ|nonce|proof` — согласие узла (6 полей);
     * `PAIR_WAIT|id|имя|ключ|nonce|proof` — «запрос ушёл, жду подтверждения»;
     * `HELLO_ERR|причина` — отказ.
     *
     * Раньше вызывающий ждал у `HELLO_OK` семь полей (как у `HELLO`) и поэтому
     * отбрасывал любой честный ответ узла. Разбор вынесен сюда и покрыт тестами,
     * чтобы число полей больше не разъезжалось.
     */
    data class Hello(
        val head: String,
        val id: String,
        val name: String,
        val publicKey: String,
        val nonce: String,
        val proof: String
    )

    object Handshake {
        const val HELLO = "HELLO"
        const val OK = "HELLO_OK"
        const val WAIT = "PAIR_WAIT"
        const val ERR = "HELLO_ERR"

        /** Сколько полей у `HELLO_OK`/`PAIR_WAIT`: заголовок + пять значений. */
        const val OK_FIELDS = 6
        /** Сколько полей у `HELLO`: заголовок, режим и пять значений. */
        const val HELLO_FIELDS = 7

        fun head(line: String?): String =
            line?.trim()?.substringBefore('|')?.uppercase().orEmpty()

        fun isOk(line: String?): Boolean = head(line) == OK

        fun isWait(line: String?): Boolean = head(line) == WAIT

        fun isError(line: String?): Boolean = head(line) == ERR

        /** Разбор `HELLO_OK`/`PAIR_WAIT`; null — если это не тот ответ. */
        fun parse(line: String?, expected: String = OK): Hello? {
            val parts = line?.trim()?.split('|') ?: return null
            if (parts.size < OK_FIELDS) return null
            val head = parts[0].uppercase()
            if (head != expected.uppercase()) return null
            val id = un(parts[1])
            if (id.isBlank()) return null
            return Hello(head, id, un(parts[2]), un(parts[3]), parts[4], parts[5])
        }

        fun parseOk(line: String?): Hello? = parse(line, OK)

        fun parseWait(line: String?): Hello? = parse(line, WAIT)

        /** Причина отказа из `HELLO_ERR|…`; null — если это не отказ. */
        fun errorReason(line: String?): String? {
            if (!isError(line)) return null
            val raw = line!!.trim()
            val bar = raw.indexOf('|')
            if (bar < 0) return ""
            return un(raw.substring(bar + 1)).trim()
        }

        /**
         * Человеческое объяснение отказа узла: что случилось и что нажать.
         * Неизвестные причины показываем как есть, но с подсказкой.
         */
        fun explain(reason: String): String {
            val r = reason.lowercase()
            return when {
                r.contains("код") && (r.contains("истек") || r.contains("устар")) ->
                    "Код приглашения истёк. Нажмите «Новый код» на втором телефоне " +
                        "и подключитесь по свежему QR — старый код действует 10 минут."
                r.contains("код") ->
                    "Одноразовый код не совпал: приглашение уже использовано или на " +
                        "втором телефоне нажали «Новый код». Возьмите свежий QR."
                r.contains("время ожидания") || r.contains("подтвержд") && r.contains("истек") ->
                    "На втором телефоне не подтвердили запрос за три минуты. " +
                        "Повторите подключение и нажмите «Подключить» в карточке запроса."
                r.contains("отклон") ->
                    "Запрос отклонили на втором телефоне. Если это ошибка — " +
                        "повторите подключение и подтвердите запрос."
                r.contains("не подключено") || r.contains("не в сети") ->
                    "Второй телефон не знает это устройство: сначала сопрягите его " +
                        "по QR-коду, а уже потом сообщения дойдут сами."
                r.contains("ключ устройства изменился") ->
                    "У второго телефона сменился ключ (переустановка или сброс данных). " +
                        "Удалите устройство из списка и сопрягите заново."
                r.contains("подлинност") ->
                    "Проверка подлинности не сошлась: устройства расходятся в ключах. " +
                        "Сопрягите их заново по свежему коду."
                r.contains("ключ") || r.contains("согласовать") ->
                    "Не удалось согласовать общий ключ. Попробуйте подключиться ещё раз; " +
                        "если повторяется — сопрягите устройства заново."
                r.isBlank() -> "Узел отказал без объяснения причины."
                else -> "Узел отказал: $reason"
            }
        }

        /** Короткий безопасный фрагмент строки — для диагностики на экране. */
        fun snippet(line: String?, max: Int = 60): String {
            val clean = (line ?: "").trim()
                .map { if (it.isWhitespace() || it.code < 32) ' ' else it }
                .joinToString("")
            if (clean.isEmpty()) return "пустой ответ"
            return if (clean.length <= max) clean else clean.take(max) + "…"
        }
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
