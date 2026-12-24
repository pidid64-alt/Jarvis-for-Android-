package kz.jarvis.app

/**
 * Логика анализа экрана: какой режим просят, что спросить у мультимодальной
 * модели, как ужать снимок и как укоротить ответ для озвучки.
 *
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object VisionPrompt {

    /** Режимы анализа, как их называет пользователь. */
    enum class Mode(val title: String) {
        SHORT("Краткий ответ"),
        DETAILED("Подробный разбор"),
        REPLY("Вариант ответа"),
        FULL("Полный анализ экрана")
    }

    /** «Джарвис, скажи ответ». */
    private val SHORT_RE = Regex(
        "^(?:скажи|дай|подскажи)\\s+(?:мне\\s+)?(?:правильный\\s+)?ответ|" +
            "какой (?:здесь |тут )?ответ|реши (?:это|задачу|пример)|ответь на (?:это|вопрос)"
    )
    private val DETAILED_RE = Regex(
        "объясни (?:полностью|подробно|детально|по шагам)|разбери подробно|" +
            "объясни (?:это|решение)|подробный ответ"
    )
    private val REPLY_RE = Regex(
        "что (?:мне )?ответить|как ответить|предложи (?:вариант )?ответ|" +
            "что написать|вариант ответа"
    )
    private val FULL_RE = Regex(
        "проанализируй экран|анализ экрана|что на экране|полный разбор|разбери экран|" +
            "опиши экран|что происходит на экране"
    )

    /** Определяет режим по фразе; null — это не команда про экран. */
    fun modeOf(raw: String): Mode? {
        val s = raw.lowercase(java.util.Locale.ROOT).replace('ё', 'е').trim()
        return when {
            REPLY_RE.containsMatchIn(s) -> Mode.REPLY
            FULL_RE.containsMatchIn(s) -> Mode.FULL
            DETAILED_RE.containsMatchIn(s) -> Mode.DETAILED
            SHORT_RE.containsMatchIn(s) -> Mode.SHORT
            else -> null
        }
    }

    /** Системная инструкция для модели: кто она и что делает со снимком. */
    fun system(mode: Mode): String = when (mode) {
        Mode.SHORT ->
            "Ты — Джарвис, ассистент на Android. Тебе дают снимок экрана телефона. " +
                "Найди главное (вопрос, задачу, тест, текст) и дай КОРОТКИЙ ответ — " +
                "одно-два предложения, без воды. Если на экране вопрос с вариантами — " +
                "назови правильный вариант и объясни одной фразой почему."
        Mode.DETAILED ->
            "Ты — Джарвис. Тебе дают снимок экрана. Разбери содержимое подробно: " +
                "что за приложение, какой вопрос или задача, как решается по шагам, " +
                "какой ответ правильный и почему. Пиши по-русски, структурировано, " +
                "но без лишних вступлений."
        Mode.REPLY ->
            "Ты — Джарвис. Тебе дают снимок экрана с перепиской. Предложи один уместный " +
                "ответ от имени владельца телефона: коротко, вежливо, в том же тоне, что " +
                "и собеседник. Сначала готовый текст ответа, затем одна строка пояснения."
        Mode.FULL ->
            "Ты — Джарвис. Тебе дают снимок экрана. Опиши: что открыто (приложение), " +
                "какой текст виден, какие важные элементы и кнопки есть, что происходит, " +
                "какие действия доступны. Кратко и по делу, по-русски."
    }

    /** Что попросить у модели вместе со снимком. */
    fun question(mode: Mode, userSaid: String = ""): String {
        val base = when (mode) {
            Mode.SHORT -> "Дай краткий ответ по этому экрану."
            Mode.DETAILED -> "Объясни полностью, что здесь изображено и как это решить."
            Mode.REPLY -> "Что мне ответить собеседнику? Дай готовый текст ответа."
            Mode.FULL -> "Проанализируй экран полностью: приложение, текст, элементы, действия."
        }
        val said = userSaid.trim()
        return if (said.isEmpty()) base
        else "$base Просьба пользователя дословно: «${said.take(300)}»."
    }

    /** Ответ модели → текст для панели и озвучки. */
    fun cleanAnswer(raw: String): String = raw.trim()
        .removePrefix("```").removeSuffix("```")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    /**
     * Что произносить вслух: в подробных режимах — первые абзацы,
     * чтобы озвучка не длилась минутами.
     */
    fun speakable(answer: String, mode: Mode): String {
        val text = cleanAnswer(answer)
        val limit = when (mode) {
            Mode.SHORT -> 400
            Mode.REPLY -> 500
            Mode.DETAILED -> 900
            Mode.FULL -> 800
        }
        if (text.length <= limit) return text
        val cut = text.take(limit)
        val end = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf("! "), cut.lastIndexOf("? "))
        val body = if (end > limit / 2) cut.take(end + 1) else cut
        return body.trim() + " Дальше — текст на экране, сэр."
    }

    /** Размер уменьшенного снимка: длинная сторона не больше [maxSide]. */
    fun scaledSize(width: Int, height: Int, maxSide: Int = 1280): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val big = maxOf(width, height)
        if (big <= maxSide) return width to height
        val k = maxSide.toFloat() / big
        return maxOf(1, (width * k).toInt()) to maxOf(1, (height * k).toInt())
    }

    /** Качество JPEG: короткие ответы можно пожать сильнее. */
    fun jpegQuality(mode: Mode): Int = when (mode) {
        Mode.SHORT -> 55
        Mode.REPLY -> 60
        Mode.DETAILED -> 70
        Mode.FULL -> 70
    }

    /** Слишком большой кадр отправлять дорого — ограничим размер файла. */
    const val MAX_IMAGE_BYTES = 1_500_000

    /** Короткая подпись для панели результата. */
    fun header(mode: Mode): String = "JARVIS SCREEN ANALYSIS · ${mode.title}"
}
