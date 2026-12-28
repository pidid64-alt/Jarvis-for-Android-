package kz.jarvis.app

import java.util.Locale

/**
 * Звонки через WhatsApp: «позвони по ватсапу Айгуль», «видеозвонок в ватсап
 * маме».
 *
 * Чего нельзя и почему: у WhatsApp нет публичного API звонков. Есть только
 * deep link на чат (`whatsapp://send?phone=…`), поэтому звонок делается так:
 *  1. открываем чат с контактом (номер уже международный);
 *  2. служба спец. возможностей жмёт в этом чате кнопку «Звонок» или
 *     «Видеозвонок» — [matchesButton] знает, как они подписаны;
 *  3. если служба выключена или кнопки не нашлось — честно говорим, что
 *     остаётся нажать её самому.
 *
 * Здесь только чистая логика (разбор фразы, подписи кнопок, ссылки) — файл
 * в scripts/test-logic.sh и покрыт тестами.
 */
object WaCall {

    /** Обычный WhatsApp и бизнес-версия. */
    val PACKAGES = listOf("com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business")

    private val WA_WORD = Regex(
        "\\b(?:whatsapp|вотсап[а-я]*|ватсап[а-я]*|ватсапп[а-я]*|вацап[а-я]*|воцап[а-я]*|ватцап[а-я]*)\\b",
        RegexOption.IGNORE_CASE
    )
    private val CALL_WORD = Regex(
        "\\b(?:позвони|позвонить|звони|набери|набрать|созвонись|дозвонись|позвонок|звонок|вызови)\\b",
        RegexOption.IGNORE_CASE
    )
    private val VIDEO_WORD = Regex(
        "\\b(?:по\\s+видео|по\\s+видеосвязи|видео[- ]?звонок|видеозвонком|видеосвязь|видеовызов|с\\s+видео|видео)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NOISE = Regex(
        "\\b(?:пожалуйста|мне|сэр|джарвис|со|с|на|по|в|во|через|сделай|соверши|быстро|сейчас)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Это команда про звонок в WhatsApp?
     *
     * Два случая:
     *  • есть слово WhatsApp — хватит «позвони» или «видеозвонок»;
     *  • слова WhatsApp нет, но сказано «позвони … по видео» / «видеозвонок …»:
     *    обычный телефонный звонок видео не умеет, поэтому ведём в WhatsApp.
     */
    fun isCommand(raw: String): Boolean {
        val s = raw.lowercase(Locale.ROOT)
        val hasWa = WA_WORD.containsMatchIn(s)
        val hasCall = CALL_WORD.containsMatchIn(s)
        val hasVideo = VIDEO_WORD.containsMatchIn(s)
        if (hasWa) return hasCall || hasVideo
        return hasVideo && hasCall
    }

    /** Звонок видео или обычный (аудио)? */
    fun video(raw: String): Boolean = VIDEO_WORD.containsMatchIn(raw.lowercase(Locale.ROOT))

    /**
     * Кому звоним: имя или номер из фразы. null — не разобрали.
     *
     * Регистр сохраняем: в контактах «Мама», а поиск по контактам сравнивает
     * имена как есть (LIKE в SQLite не сворачивает кириллицу).
     */
    fun contactOf(raw: String): String? {
        var t = raw
        t = WA_WORD.replace(t, " ")
        t = VIDEO_WORD.replace(t, " ")
        t = CALL_WORD.replace(t, " ")
        t = NOISE.replace(t, " ")
        val name = t
            .replace(Regex("[^\\p{L}\\p{N}+ ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return name.ifBlank { null }
    }

    /**
     * Подписи кнопки звонка в чате WhatsApp (их отдаёт служба доступности).
     * Порядок — от самого точного совпадения.
     */
    fun buttonHints(video: Boolean): List<String> = if (video) {
        listOf("Видеозвонок", "Видео-звонок", "Видеовызов", "Video call", "Video")
    } else {
        listOf("Аудиозвонок", "Звонок", "Позвонить", "Voice call", "Call")
    }

    private fun norm(raw: String?): String =
        raw.orEmpty().trim().lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("\\s+"), " ")

    /**
     * Похожа ли подпись узла на нужную кнопку. Для аудио отсекаем всё
     * «видео», для видео — групповые и служебные.
     */
    fun matchesButton(desc: String?, video: Boolean): Boolean {
        val t = norm(desc)
        if (t.isEmpty() || t.length > 40) return false
        if (video) {
            if (t.contains("групп") || t.contains("group")) return false
            return buttonHints(true).any { t == norm(it) || t.contains(norm(it)) }
        }
        if (t.contains("видео") || t.contains("video")) return false
        return buttonHints(false).any { t == norm(it) || t.contains(norm(it)) }
    }

    /** Ссылка на чат: единственный документированный deep link WhatsApp. */
    fun chatLink(number: String, text: String = ""): String =
        if (text.isBlank()) "https://wa.me/$number"
        else "https://wa.me/$number?text=${java.net.URLEncoder.encode(text, "UTF-8")}"

    /** Внутренняя ссылка на чат — открывается сразу в приложении. */
    fun chatUri(number: String): String = "whatsapp://send?phone=$number"

    /** Что сказать перед звонком. */
    fun speech(name: String, number: String, video: Boolean, auto: Boolean): String {
        val kind = if (video) "видеозвонок" else "звонок"
        return if (auto) {
            "Открываю чат с $name в WhatsApp и нажимаю «${if (video) "Видеозвонок" else "Звонок"}», сэр."
        } else {
            "Открываю чат с $name ($number) в WhatsApp — $kind нажмите сами: " +
                "для автоматического нажатия включите спец. возможности в настройках."
        }
    }

    /** Что сказать, если кнопку не нашли. */
    fun notFoundSpeech(video: Boolean): String =
        "Чат открыт, но кнопку «${if (video) "Видеозвонок" else "Звонок"}» не нашёл, сэр. " +
            "Нажмите её сами — она сверху справа."

    // --------------------------------------------------- уточнение контакта

    /** Контакт для уточнения: имя и номер уже найдены в телефонной книге. */
    data class Candidate(val name: String, val number: String)

    /** Сколько ждём ответа на «кому звонить» — три минуты. */
    private const val CHOICE_MS = 180_000L

    private var choice: List<Candidate> = emptyList()
    private var choiceVideo = false
    private var choiceAt = 0L

    /** Ждём ответа «второму» / «Мама 2 номер»? Больше трёх минут — уже нет. */
    fun hasChoice(): Boolean {
        if (choice.isEmpty()) return false
        if (System.currentTimeMillis() - choiceAt > CHOICE_MS) {
            clearChoice()
            return false
        }
        return true
    }

    fun choiceNames(): List<String> = choice.map { it.name }

    /** Звонок задумывался видео? Ответ на уточнение должен повторить это. */
    fun choiceWasVideo(): Boolean = choiceVideo

    /** Запомнить варианты — следующий ответ станет выбором, а не новым вопросом. */
    fun watchChoice(video: Boolean, list: List<Candidate>) {
        choice = list.take(5)
        choiceVideo = video
        choiceAt = System.currentTimeMillis()
    }

    /** Список вариантов для реплики: «1) Мама — +7 …». */
    fun choicePrompt(): String = choice.mapIndexed { i, c ->
        "${i + 1}) ${c.name} — ${c.number}"
    }.joinToString("\n")

    /** Ответ на уточнение: «второму», «2», «Мама 2 номер». null — не разобрали. */
    fun resolveChoice(said: String): Candidate? {
        if (choice.isEmpty()) return null
        val list = choice.map { CallMatch.Candidate(it.name, it.number) }
        val picked = CallMatch.choose(said, list) ?: return null
        return choice.firstOrNull { it.number == picked.number }
    }

    fun clearChoice() {
        choice = emptyList()
        choiceVideo = false
        choiceAt = 0L
    }

    // ------------------------------------------------------------- сессия

    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    var targetPkg: String = ""
        private set

    @Volatile
    var wantVideo: Boolean = false
        private set

    @Volatile
    var session: Int = 0
        private set

    @Volatile
    var clicked: Boolean = false
        private set

    private var deadline = 0L

    /** Начать сессию «нажми кнопку звонка в WhatsApp». */
    fun arm(pkg: String, video: Boolean, timeoutMs: Long = 20_000L) {
        session++
        targetPkg = pkg
        wantVideo = video
        active = true
        clicked = false
        deadline = System.currentTimeMillis() + timeoutMs
    }

    fun markClicked() {
        clicked = true
        active = false
    }

    /** Ждём ли ещё нажатия. */
    fun waiting(): Boolean {
        if (!active) return false
        if (System.currentTimeMillis() > deadline) {
            active = false
            return false
        }
        return true
    }

    fun stop() {
        active = false
    }
}
