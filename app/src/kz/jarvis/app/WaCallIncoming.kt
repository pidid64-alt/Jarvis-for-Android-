package kz.jarvis.app

import java.util.Locale

/**
 * Входящие звонки WhatsApp: «сэр, вам звонит мама. Ответить?» — и дальше
 * «ответить» / «отклонить» / «положи звонок».
 *
 * Как это работает: чужое окно можно нажать только службой специальных
 * возможностей, поэтому экран звонка читает и кнопки жмёт
 * [AutoSendService], а здесь — чистая логика: что за экран, кто звонит, что
 * сказал человек и какую кнопку за это нажимать. Файл в scripts/test-logic.sh
 * и покрыт тестами.
 *
 * ЖЕЛЕЗНОЕ ПРАВИЛО: без слова человека трубку не берём и не сбрасываем —
 * только объявляем звонок. Исключение — команда «положи звонок», она и есть
 * слово человека.
 */
object WaCallIncoming {

    /** Что за экран у WhatsApp прямо сейчас. */
    enum class Call { NONE, RINGING, ACTIVE }

    /** Что человек велел сделать со звонком. */
    enum class Action { NONE, ANSWER, DECLINE, HANGUP }

    /**
     * Подписи кнопок. В WhatsApp это contentDescription иконок — у обычной и
     * бизнес-версии формулировки чуть разные, поэтому список шире.
     */
    val ANSWER_HINTS = listOf(
        "ответить", "принять", "принять звонок", "ответить на звонок", "answer",
        "answer call", "accept"
    )

    val DECLINE_HINTS = listOf(
        "отклонить", "отклонить звонок", "сбросить", "отменить", "decline",
        "decline call", "reject", "hang up"
    )

    val HANGUP_HINTS = listOf(
        "завершить", "завершить звонок", "закончить", "закончить звонок",
        "положить трубку", "повесить трубку", "отбой", "end call", "hang up",
        "end", "finish call"
    )

    /** Слова, которые на экране звонка не имя, а подпись или кнопка. */
    private val NOT_A_NAME = listOf(
        "входящ", "звонок", "звонит", "whatsapp", "ватсап", "вацап", "ответ",
        "отклон", "принят", "принять", "заверш", "законч", "полож", "повес",
        "answer", "decline", "reject", "end call", "hang up", "видео", "video",
        "микрофон", "динамик", "камер", "разговор", "соединен", "вызов",
        "сэр", "джарвис"
    )

    fun norm(raw: String?): String = raw.orEmpty().trim().lowercase(Locale.ROOT)
        .replace('ё', 'е').replace(Regex("\\s+"), " ")

    /** Есть ли подпись в списке: сравнение по словам, а не по подстроке. */
    private fun matches(raw: String?, hints: List<String>): Boolean {
        val t = norm(raw)
        if (t.isEmpty() || t.length > 40) return false
        return hints.any { h ->
            val n = norm(h)
            t == n || t.startsWith("$n ") || t.endsWith(" $n") || t.contains(" $n ") || t == "$n:"
        }
    }

    /** Похожа ли подпись узла на одну из этих кнопок — для службы доступности. */
    fun isLabel(raw: String?, hints: List<String>): Boolean = matches(raw, hints)

    /**
     * Что за экран. «Входящий» узнаём по двум кнопкам сразу (ответить и
     * отклонить) — в чате WhatsApp тоже есть слово «Ответить», и принимать
     * его за звонок нельзя.
     */
    fun screen(texts: List<String>): Call {
        val answer = texts.any { matches(it, ANSWER_HINTS) }
        val decline = texts.any { matches(it, DECLINE_HINTS) }
        if (answer && decline) return Call.RINGING
        if (texts.any { matches(it, HANGUP_HINTS) }) return Call.ACTIVE
        // некоторые версии прячут «Отклонить» в меню: тогда смотрим на слово
        // «входящий» рядом с кнопкой ответа
        if (answer && texts.any { norm(it).contains("входящ") }) return Call.RINGING
        return Call.NONE
    }

    /** Имя звонящего из текстов экрана. Пусто — не разобрали. */
    fun caller(texts: List<String>): String {
        for (raw in texts) {
            val t = raw.trim()
            if (t.length < 2 || t.length > 40) continue
            if (t.none { it.isLetter() }) continue
            val n = norm(t)
            if (NOT_A_NAME.any { n.contains(it) }) continue
            if (n.count { it == ' ' } > 4) continue
            return t
        }
        return ""
    }

    /**
     * Человек сказал — какое действие? [ringing]/[inCall] — состояние звонка.
     *
     * Одиночный глагол («положи», «заверши», «сбрось») считается командой
     * трубке, только если фраза короткая: «положи книгу на стол» — не про
     * телефон.
     */
    fun said(raw: String, ringing: Boolean, inCall: Boolean): Action {
        val s = norm(raw)
        if (s.isEmpty()) return Action.NONE
        val clean = s.split(" ").filter { it.isNotEmpty() && it !in NOISE_WORDS }
            .joinToString(" ")
        if (clean.isEmpty()) return Action.NONE
        val words = clean.split(" ").size
        val short = words <= 2
        val hang = anyPhrase(clean, HANGUP_STRONG) || (short && anyPhrase(clean, HANGUP_BARE))
        val drop = short && anyPhrase(clean, DROP_BARE)
        val decline = anyPhrase(clean, DECLINE_PHRASES)
        val answer = anyPhrase(clean, ANSWER_PHRASES)
        // «сбрось» на входящем — отклонить, во время разговора — положить
        if (hang) return Action.HANGUP
        if (drop) return if (ringing && !inCall) Action.DECLINE else Action.HANGUP
        if (decline && (ringing || inCall)) return Action.DECLINE
        if (answer && (ringing || inCall)) return Action.ANSWER
        return Action.NONE
    }

    /** Слова-шум: «Джарвис, положи трубку, пожалуйста» — та же команда. */
    private val NOISE_WORDS = listOf("сэр", "джарвис", "пожалуйста", "быстро", "сейчас", "ну")

    /** Однозначные команды трубке — в любом месте фразы. */
    private val HANGUP_STRONG = listOf(
        "положи трубку", "положи звонок", "повесь трубку", "заверши звонок",
        "закончи звонок", "завершить звонок", "закончить звонок", "отбой",
        "hang up", "end call"
    )

    /** Короткая фраза из одного глагола: «положи», «заверши». */
    private val HANGUP_BARE = listOf("положи", "повесь", "заверши", "закончи", "завершить", "повесить")

    private val DROP_BARE = listOf("сбрось", "сбросить", "скинь", "сбрось звонок")

    private val DECLINE_PHRASES = listOf(
        "отклони", "отклонить", "откажись", "не отвечай", "не бери", "не принимать",
        "отмени звонок", "decline", "reject", "нет"
    )

    private val ANSWER_PHRASES = listOf(
        "ответь", "ответить", "ответить на звонок", "прими", "принять", "прими звонок",
        "возьми трубку", "беру", "приступай", "давай отвечай", "алло", "соедини",
        "да", "answer", "accept"
    )

    /** Целиком ли фраза состоит из этих слов (чтобы «положи книгу» не считалась). */
    private fun anyPhrase(s: String, phrases: List<String>): Boolean = phrases.any { p ->
        Regex("(?<![\\p{L}])" + Regex.escape(p) + "(?![\\p{L}])").containsMatchIn(s)
    }

    // ------------------------------------------------------------------ речь

    fun announce(caller: String): String {
        val who = caller.ifBlank { "неизвестный" }
        return "Сэр, вам звонит $who в WhatsApp. Ответить?"
    }

    fun answeredSpeech(caller: String): String =
        "Отвечаю${if (caller.isBlank()) "" else ", $caller"}, сэр."

    fun declinedSpeech(caller: String): String =
        "Отклонил звонок${if (caller.isBlank()) "" else " от $caller"}, сэр."

    fun hungUpSpeech(caller: String): String =
        "Положил трубку${if (caller.isBlank()) "" else " — $caller"}, сэр."

    /** Служба спец. возможностей выключена — нажать нечем. */
    fun needServiceSpeech(): String =
        "Нажать трубку я не могу, сэр: служба «Джарвис — автоотправка» выключена. " +
            "Включите её в спец. возможностях — и в следующий раз отвечу сам."

    /** Ответили, но кнопки на экране не нашлось. */
    fun notFoundSpeech(what: String): String =
        "Сказали «$what», но кнопку на экране звонка не нашёл, сэр. Нажмите сами."

    // --------------------------------------------------------------- сессия

    @Volatile
    private var state: Call = Call.NONE

    @Volatile
    var callerName: String = ""
        private set

    /** Номер звонка: растёт на каждом новом входящем. */
    @Volatile
    var session: Int = 0
        private set

    private var stateAt = 0L
    private var announced = false

    @Volatile
    private var pending: Action = Action.NONE
    private var pendingAt = 0L

    /** Экран считаем живым столько после события: дерево приходит не всегда. */
    private const val FRESH_MS = 20_000L

    /** Сколько ждём, что служба нажмёт кнопку по нашей просьбе. */
    private const val PENDING_MS = 25_000L

    private fun now() = System.currentTimeMillis()

    /** Служба увидела экран: обновляем состояние. */
    @Synchronized
    fun observe(c: Call, caller: String) {
        val t = now()
        if (c == Call.NONE) {
            if (state != Call.NONE && t - stateAt > 3_000) {
                state = Call.NONE
                pending = Action.NONE
                announced = false
            }
            return
        }
        if (c == Call.RINGING && state != Call.RINGING) {
            session++
            announced = false
            pending = Action.NONE
        }
        if (c == Call.ACTIVE) {
            // взяли трубку — объявлять больше нечего
            announced = true
        }
        state = c
        stateAt = t
        if (caller.isNotBlank()) callerName = caller
    }

    fun state(): Call {
        val t = now()
        if (state != Call.NONE && t - stateAt > FRESH_MS) {
            state = Call.NONE
            pending = Action.NONE
            announced = false
        }
        return state
    }

    fun ringing(): Boolean = state() == Call.RINGING

    fun inCall(): Boolean = state() == Call.ACTIVE

    /** Пора объявить звонок? Один раз на звонок. */
    @Synchronized
    fun needAnnounce(): Boolean {
        if (state() != Call.RINGING) return false
        if (announced) return false
        announced = true
        return true
    }

    /** Человек выбрал действие: служба нажмёт кнопку на следующем событии. */
    @Synchronized
    fun request(a: Action) {
        pending = a
        pendingAt = now()
    }

    /** Забрать просьбу (одноразово). */
    @Synchronized
    fun take(): Action {
        val a = pending
        pending = Action.NONE
        if (a != Action.NONE && now() - pendingAt > PENDING_MS) return Action.NONE
        return a
    }

    fun hasPending(): Boolean = pending != Action.NONE

    /** Нужен ли частый такт службы прямо сейчас. */
    fun busy(): Boolean = state() != Call.NONE || hasPending()

    @Synchronized
    fun reset() {
        state = Call.NONE
        pending = Action.NONE
        announced = false
        callerName = ""
        stateAt = 0L
    }
}
