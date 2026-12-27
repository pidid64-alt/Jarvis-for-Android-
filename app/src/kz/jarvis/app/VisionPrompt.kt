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

    /** Откуда кадр: экран телефона или камера. */
    enum class Source(val title: String) {
        SCREEN("экран"),
        CAMERA("камера")
    }

    /**
     * «Джарвис, посмотри вокруг», «что передо мной», «что ты видишь».
     *
     * Камеру просят словами о том, что вокруг и впереди; экран — словами
     * «экран», «скриншот», «ответ в переписке». Пересечение («посмотри на
     * экран») остаётся за экраном: он точнее и не требует поднимать камеру.
     */
    private val CAMERA_RE = Regex(
        "посмотри (?:вокруг|по сторонам|в камеру|на (?:меня|это|стол|улицу|предмет))|" +
            "посмотри что (?:вокруг|перед|впереди)|" +
            "что (?:ты )?видишь|что (?:сейчас )?передо? мной|что впереди|" +
            "глянь (?:вокруг|по сторонам|сюда|на это)|" +
            "смотри сюда|опиши (?:что (?:видишь|вокруг)|обстановку|комнату)|" +
            "камера|камерой|через камеру|" +
            "сколько (?:у меня )?пальцев|" +
            "что (?:это )?за (?:[а-я]+\\s+)?(?:цвет|растен|дерев|куст|животн|птиц|собак|кошк|" +
            "предмет|вещь|здан|дом|машин|авто|человек|люди|надпис|текст|фотк|картин|еда|блюдо|" +
            "продукт|одежд|обув|бутылк|пакет|документ)|" +
            "какого цвета (?:это|стена|машина|рубашка)|что за текст|прочитай (?:что )?написано"
    )

    /** Слова про экран: они важнее камеры. */
    private val SCREEN_HINT = Regex("экран|скриншот|скрин|переписк|сообщени|сайт|телеграм|вотсап|whatsapp")

    /** Это просьба «посмотри камерой»? */
    fun isCamera(raw: String): Boolean {
        val s = raw.lowercase(java.util.Locale.ROOT).replace('ё', 'е').trim()
        if (s.isEmpty()) return false
        if (!CAMERA_RE.containsMatchIn(s)) return false
        // «посмотри на экран», «что видно на экране» — это про экран, не камеру
        if (SCREEN_HINT.containsMatchIn(s) && !Regex("камер").containsMatchIn(s)) return false
        return true
    }

    /** Режим для камеры: короткий ответ на «что это», иначе подробное описание. */
    fun cameraMode(raw: String): Mode {
        val s = raw.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
        return when {
            Regex("подробно|детально|опиши|расскажи|объясни").containsMatchIn(s) -> Mode.DETAILED
            Regex("что это|что за|какого цвета|какой цвет|сколько|прочитай|что написано")
                .containsMatchIn(s) -> Mode.SHORT
            else -> Mode.FULL
        }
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
            "опиши экран|что происходит на экране|посмотри на экран|глянь на экран|" +
            "прочитай (?:что )?(?:написано )?на экране|что (?:там )?на экране|" +
            "объясни что на экране|посмотри что на экране"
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
    fun system(mode: Mode, source: Source = Source.SCREEN): String = when (source) {
        Source.CAMERA -> cameraSystem(mode)
        Source.SCREEN -> systemScreen(mode)
    }

    private fun systemScreen(mode: Mode): String = when (mode) {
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

    /** Инструкция модели, когда кадр — с камеры, а не с экрана. */
    fun cameraSystem(mode: Mode): String {
        val base = "Ты — Джарвис, голосовой ассистент в телефоне владельца. " +
            "Тебе дают ОДИН кадр с камеры телефона — то, на что человек смотрит прямо сейчас. " +
            "Описывай только то, что реально видно на кадре, и не выдумывай деталей. " +
            "Отвечай по-русски."
        return when (mode) {
            Mode.SHORT -> "$base Ответь предельно коротко: одно-два предложения, без вступлений."
            Mode.DETAILED -> "$base Разбери подробно: что за объекты, надписи, люди, обстановка, " +
                "мелкие детали и что из этого важно."
            Mode.REPLY -> "$base Подскажи, что уместно сказать или сделать прямо сейчас."
            Mode.FULL -> "$base Опиши сцену: главное в центре кадра, затем детали по краям, " +
                "надписи дословно, если они читаемы. Пять-семь предложений."
        }
    }

    /** Что попросить у модели вместе со снимком. */
    fun question(mode: Mode, userSaid: String = "", source: Source = Source.SCREEN): String {
        val base = if (source == Source.CAMERA) {
            when (mode) {
                Mode.SHORT -> "Что это такое? Ответь коротко."
                Mode.DETAILED -> "Опиши и разбери, что видно на кадре."
                Mode.REPLY -> "Что уместно сказать или сделать по этому кадру?"
                Mode.FULL -> "Опиши, что видно на кадре с камеры."
            }
        } else {
            when (mode) {
                Mode.SHORT -> "Дай краткий ответ по этому экрану."
                Mode.DETAILED -> "Объясни полностью, что здесь изображено и как это решить."
                Mode.REPLY -> "Что мне ответить собеседнику? Дай готовый текст ответа."
                Mode.FULL -> "Проанализируй экран полностью: приложение, текст, элементы, действия."
            }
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
    fun header(mode: Mode, source: Source = Source.SCREEN): String =
        if (source == Source.CAMERA) "JARVIS CAMERA · ${mode.title}"
        else "JARVIS SCREEN ANALYSIS · ${mode.title}"
}
