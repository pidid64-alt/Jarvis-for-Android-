package kz.jarvis.app

import java.util.Locale

/**
 * Чистая логика умных звонков: сравнение имён контактов, выбор из нескольких
 * совпадений, разбор «какой SIM звонить» и человеческая длительность.
 *
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object CallMatch {

    /** Контакт-кандидат: имя, номер и подпись («мобильный», «рабочий»). */
    data class Candidate(val name: String, val number: String, val label: String = "")

    private fun norm(s: String): String =
        s.lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /**
     * Порядковые числительные словами → цифрами. В контактах пишут «Мама 2
     * номер», а говорят «мама второй номер» — без этого совпадения нет.
     * Меняем только целые порядковые слова, «пятница» остаётся словом.
     */
    private val ORDINALS = listOf(
        "перв" to "1", "втор" to "2", "трет" to "3", "четверт" to "4", "пят" to "5",
        "шест" to "6", "седьм" to "7", "восьм" to "8", "девят" to "9", "десят" to "10"
    )
    private val ORDINAL_TAIL = Regex(
        "^(?:ый|ий|ой|ая|яя|ое|ее|ую|юю|ого|его|ому|ему|ым|им|ых|их|ыми|ими|ом|ем|" +
            "ьего|ьему|ьим|ьих|ьей|ья|ье|ью)$"
    )

    /** Значение порядкового слова: «второй»/«вторая»/«второго» → 2. */
    fun ordinalValue(token: String): Int? {
        for ((stem, value) in ORDINALS) {
            if (!token.startsWith(stem)) continue
            val tail = token.removePrefix(stem)
            if (tail.isEmpty() || ORDINAL_TAIL.matches(tail)) return value.toIntOrNull()
        }
        return null
    }

    /** «мама второй номер» → «мама 2 номер». */
    private fun foldOrdinals(text: String): String =
        text.split(' ').joinToString(" ") { t -> ordinalValue(t)?.toString() ?: t }

    /** Насколько имя [name] похоже на запрос [query]: 0 — не подходит. */
    fun score(query: String, name: String): Int {
        val q = foldOrdinals(norm(query))
        val n = foldOrdinals(norm(name))
        if (q.isEmpty() || n.isEmpty()) return 0
        if (n == q) return 100
        val qTokens = q.split(' ')
        val nTokens = n.split(' ')
        // «мама» — это не «мамин», требуем совпадения целых слов
        if (nTokens.contains(q)) return 95
        if (nTokens.first() == q) return 90
        if (n.startsWith(q)) return 80
        // уменьшительные и падежи: «Ване» → «Ваня», «Ивану» → «Иван»
        if (q.length >= 4 && nTokens.any { it.length >= 4 && (it.startsWith(q) || q.startsWith(it)) }) return 70
        if (q.length >= 4 && nTokens.any { it.length >= 4 && it.contains(q) }) return 60
        if (qTokens.size >= 2 && qTokens.all { t -> nTokens.any { it.startsWith(t) || t.startsWith(it) } }) return 65
        // последняя буква часто меняется в падежах: «Ивана» → «Иван»
        if (q.length >= 4 && nTokens.any { it.length >= 4 && it.dropLast(1) == q.dropLast(1) }) return 55
        if (q.length >= 5 && n.startsWith(q.dropLast(1))) return 50
        return 0
    }

    /** Все подходящие контакты, лучшие первыми, без повторов номера. */
    fun rank(query: String, list: List<Candidate>): List<Candidate> {
        val seen = HashSet<String>()
        return list
            .map { it to score(query, it.name) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Candidate, Int>> { it.second }
                .thenBy { it.first.name.length })
            .map { it.first }
            .filter { seen.add(digits(it.number)) }
    }

    fun digits(number: String): String = number.filter { it.isDigit() }

    /**
     * Один явный победитель: ровно одно имя совпало целиком.
     * «Мама» при списке «Виолетта Мама Максима, Мама, Мама 2 номер» — это
     * именно «Мама», переспрашивать не о чем.
     */
    fun clearWinner(query: String, list: List<Candidate>): Candidate? {
        val exact = list.filter { score(query, it.name) >= 100 }
        return if (exact.size == 1) exact[0] else null
    }

    /**
     * Кого имел в виду пользователь: «второму», «2», «Иван Петров».
     * Нужен, когда контактов несколько.
     */
    fun choose(query: String, candidates: List<Candidate>): Candidate? {
        if (candidates.isEmpty()) return null
        val s = norm(query)
        ordinal(s)?.let { idx ->
            if (idx in candidates.indices) return candidates[idx]
            return null
        }
        val byName = rank(s, candidates)
        return byName.firstOrNull()
    }

    /** «первому»/«второй»/«третьему»/«1» → индекс с нуля. */
    fun ordinal(s: String): Int? {
        val t = norm(s)
        val words = mapOf(
            "перв" to 0, "втор" to 1, "трет" to 2, "четверт" to 3, "пят" to 4
        )
        for ((stem, idx) in words) {
            if (Regex("(?:^|\\s)$stem[а-я]*").containsMatchIn(t)) return idx
        }
        Regex("^(\\d)$").find(t)?.let { m -> return m.groupValues[1].toInt() - 1 }
        Regex("номер\\s*(\\d)").find(t)?.let { m -> return m.groupValues[1].toInt() - 1 }
        return null
    }

    /** «со второй сим», «через первую симку», «sim 2» → индекс SIM (0/1). */
    fun simChoice(s: String): Int? {
        val t = norm(s)
        val word = Regex("(?:со|с|через|на|по)?\\s*(перв|втор|трет)[а-я]*\\s*(?:сим|sim)")
        word.find(t)?.let { m ->
            return when (m.groupValues[1]) {
                "перв" -> 0
                "втор" -> 1
                else -> 2
            }
        }
        Regex("sim\\s*([123])").find(t)?.let { return it.groupValues[1].toInt() - 1 }
        Regex("(?:сим|симк)[а-я]*\\s*([123])").find(t)?.let { return it.groupValues[1].toInt() - 1 }
        return null
    }

    /** Убираем из имени хвост «со второй сим», чтобы не искать такой контакт. */
    fun stripSim(s: String): String = s
        .replace(Regex("\\s*(?:со|с|через|на|по)\\s+(?:перв|втор|трет)[а-я]*\\s*(?:сим|sim)[а-я]*"), " ")
        .replace(Regex("\\s*sim\\s*[123]\\b"), " ")
        .replace(Regex("\\s*(?:сим|симк)[а-я]*\\s*[123]\\b"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Русские окончания: 1 минута, 2 минуты, 5 минут. */
    fun plural(n: Int, one: String, few: String, many: String): String {
        val a = Math.abs(n) % 100
        val b = a % 10
        return when {
            a in 11..14 -> "$n $many"
            b == 1 -> "$n $one"
            b in 2..4 -> "$n $few"
            else -> "$n $many"
        }
    }

    /** «4 минуты 5 секунд» для доклада о завершённом звонке. */
    fun durationSpeech(seconds: Long): String {
        if (seconds <= 0) return "меньше секунды"
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        val parts = ArrayList<String>()
        if (h > 0) parts.add(plural(h.toInt(), "час", "часа", "часов"))
        if (m > 0) parts.add(plural(m.toInt(), "минута", "минуты", "минут"))
        if (s > 0 && h == 0L) parts.add(plural(s.toInt(), "секунда", "секунды", "секунд"))
        return if (parts.isEmpty()) "меньше секунды" else parts.joinToString(" ")
    }

    /** «Иван Петров · +7 701 123 45 67 (мобильный)». */
    fun describe(c: Candidate): String {
        val tail = if (c.label.isBlank()) "" else " (${c.label})"
        return "${c.name}: ${c.number}$tail"
    }
}
