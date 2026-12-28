package kz.jarvis.app

/**
 * Распознавание слова-триггера «Джарвис» в тексте распознавания речи.
 *
 * Как и MathEngine, класс не зависит от Android: его покрывает
 * scripts/test-logic.sh, который выполняется на JVM.
 */
object WakeWords {

    /** Варианты, которые реально выдаёт распознаватель (в т.ч. ошибочные). */
    private val VARIANTS = listOf(
        "джарвис", "джервис", "джарвиз", "джарвикс", "джарвиса", "джарвису",
        "джарус", "джарусь", "джарви", "джавис", "джавиц", "ярвис", "джарв", "jarvis"
    )

    private val WAKE = Regex("(?:^|\\s)(" + VARIANTS.joinToString("|") + ")(?:\\s|$)")

    /** Тот же список, но годится для текста со знаками препинания и операторами. */
    private val WAKE_IN_TEXT =
        Regex("(?:^|(?<=[\\s,.!?:]))(" + VARIANTS.joinToString("|") + ")(?=[\\s,.!?:]|$)")

    /** Приводим текст к виду «буквы и пробелы» — так сравнение надёжнее. */
    fun normalize(text: String): String =
        text.lowercase(java.util.Locale.ROOT)
            .replace('ё', 'е')
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Есть ли в фразе слово-триггер. */
    fun contains(text: String): Boolean = split(text).first

    /** Латиница: «Jarvis» и близкие варианты распознавания. */
    private val LATIN = setOf(
        "jarvis", "jarvys", "jervis", "jarwis", "javis", "jarvas", "jarvus", "jarves"
    )

    /**
     * Похоже ли отдельное слово на «Джарвис».
     *
     * Расстояние — главная причина, по которой Джарвис «не слышит»: вдалеке
     * распознаватель отдаёт «джарвис», «джарвиз», «жарвис», «джавис», «джарвис т».
     * Список вариантов так не покрыть, поэтому к нему добавлены правила: начало
     * слова и одна опечатка (Левенштейн ≤ 1) для слов длиной от пяти букв.
     */
    fun isWakeToken(token: String): Boolean {
        val t = token.lowercase(java.util.Locale.ROOT)
            .replace('ё', 'е')
            .trim('.', ',', '!', '?', ':', ';', '-', '–', '—', '«', '»', '"', '(', ')')
        if (t.isEmpty()) return false
        if (t in VARIANTS) return true
        if (t.all { it in 'a'..'z' }) return t in LATIN
        // Слово из одних цифр или короче четырёх букв не может быть именем
        if (t.length < 4 || t.none { it in 'а'..'я' }) return false
        // «жарвис» (распознаватель потерял «д»), «ярвис», «джарбис»
        if (t.startsWith("жарв") || t.startsWith("ярви")) return true
        if (t.startsWith("джарб") && t.length in 5..8) return true
        // Начало имени: «джарвис», «джарвиз», «джарв», «джарвискоторый»…
        // Допускаем до двух лишних букв на конце («джарвисон» = «Джарвис он»),
        // но не «джар» и не «джар-джар»: иначе служба просыпается на всё подряд.
        val stem = "джарвис"
        var n = stem.length
        while (n >= 5) {
            if (t.startsWith(stem.substring(0, n))) return t.length - n <= 2
            n--
        }
        if (t.length >= 5 && t.startsWith("джав")) return true
        // одна опечатка в середине: «джарвит», «джарвс», «джаврис»
        if (t.length in 5..9 && distance(t, "джарвис") <= 1) return true
        return false
    }

    /** Расстояние Левенштейна; для коротких слов этого достаточно. */
    fun distance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val swap = prev
            prev = cur
            cur = swap
        }
        return prev[b.length]
    }

    /** «Джарвис» слиплось с командой: «джарвисвключи свет». */
    private val MERGED = Regex("^(?:" + VARIANTS.joinToString("|") + ")")

    /**
     * Разбор одной фразы: есть ли слово-триггер и что осталось на команду.
     *
     * Понимает и «Джарвис, включи фонарик», и слипшееся распознавание
     * «джарвискоторый час»: распознаватель не всегда ставит пробел.
     */
    fun split(text: String): Pair<Boolean, String> {
        val original = text.trim()
        if (original.isEmpty()) return false to ""
        if (WAKE_IN_TEXT.containsMatchIn(original)) {
            return true to clean(removeFromText(original))
        }
        val merged = MERGED.find(original.lowercase(java.util.Locale.ROOT))
        if (merged != null) return true to clean(original.substring(merged.range.last + 1))
        // Последняя попытка — «похоже на Джарвиса» по словам: так ловятся
        // «жарвис», «джарвиз», «джавис», которые не попали в список вариантов.
        val words = original.split(Regex("\\s+")).filter { it.isNotBlank() }
        for ((i, w) in words.withIndex()) {
            if (!isWakeToken(w)) continue
            return true to clean(words.drop(i + 1).joinToString(" "))
        }
        return false to ""
    }

    /** Убирает «слушай/эй/пожалуйста» в начале и лишние знаки. */
    private fun clean(text: String): String {
        var s = text.trim()
        var guard = 0
        while (guard++ < 4) {
            val cut = FILLERS.replace(s, "").trim()
            if (cut == s) break
            s = cut
        }
        return s.trim().trim(',', '.', '!', '?', ':', ';', '-', '–', '—').trim()
    }

    /**
     * Убирает «Джарвис» из фразы, оставляя саму команду:
     * «джарвис, который час» -> «который час».
     */
    fun strip(text: String): String = removeFromText(normalize(text))

    /**
     * «Джарвис» только как обращение: начало фразы или самый её конец.
     * Внутри фразы слово не трогаем — там оно адресат.
     */
    private val WAKE_AT_START = Regex(
        "^\\s*(?:" + VARIANTS.joinToString("|") + ")(?=[\\s,.!?:;-]|$)[\\s,.!?:;-]*",
        RegexOption.IGNORE_CASE
    )
    private val WAKE_AT_END = Regex(
        "(?:^|\\s)(?:" + VARIANTS.joinToString("|") + ")\\s*$",
        RegexOption.IGNORE_CASE
    )

    /**
     * То же, но сохраняет остальные символы (знаки математических операций,
     * цифры с точкой и т.п.) — для разбора команд.
     *
     * Слово «Джарвис» убирается ТОЛЬКО как обращение — в начале («Джарвис,
     * который час») или в конце («включи фонарик, джарвис»). Внутри фразы оно
     * остаётся: «скажи второму джарвису поставь громкость на максимум» — здесь
     * «джарвису» это адресат, и раньше это слово съедалось, из-за чего команда
     * уходила себе же вместо второго телефона.
     */
    fun removeFromText(text: String): String {
        var s = text.trim()
        var guard = 0
        while (guard++ < 4) {
            val cut = WAKE_AT_START.replace(s, "").trim()
            if (cut == s) break
            s = cut
        }
        s = WAKE_AT_END.replace(s, " ")
        return s.replace(Regex("\\s+"), " ").trim()
            .trim(',', '.', '!', '?', ':', ';', '-', '–', '—')
            .trim()
    }

    /**
     * Остаток фразы без слова-триггера — на случай, когда финальная гипотеза
     * распознавателя имени не содержит, а мы его уже слышали по частям.
     */
    fun trimWake(text: String): String {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        return clean(words.filterNot { isWakeToken(it) }.joinToString(" "))
    }

    /** Обращения и вежливость в начале команды: «слушай, включи свет». */
    private val FILLERS = Regex("^(?:слушай|эй|окей|ок|ну|пожалуйста|будь добр|джарвис)[\\s,:;.!-]*")
}
