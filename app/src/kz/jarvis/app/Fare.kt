package kz.jarvis.app

/**
 * Оплата проезда: распознавание команды, поиск пятизначного номера оплаты и
 * текст просьбы к мультимодальной модели.
 *
 * Как это устроено в жизни (Астана, приложение Avtobys): в приложении есть
 * раздел «Оплата по бортовому номеру» — там вводится код, указанный на
 * наклейке с QR-кодом или на валидаторе в салоне (тот самый пятизначный
 * номер транспорта). Номер нельзя «узнать из воздуха»: он есть только на
 * самом устройстве в автобусе, поэтому Джарвис смотрит камерой на валидатор,
 * читает номер, копирует его в буфер и открывает приложение оплаты.
 * Подтверждение платежа остаётся за человеком: деньги без подтверждения не
 * уходят никогда.
 *
 * Источники (проверено при разработке): пресс-релиз акимата Астаны и
 * cts.gov.kz об оплате по бортовому номеру в приложении Avtobys.
 *
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object Fare {

    /** «Джарвис, оплати проезд». */
    private val COMMAND_RE = Regex(
        "оплати(?:ть)?\\s+(?:проезд|автобус|транспорт|билет)|" +
            "заплати(?:ть)?\\s+(?:за\\s+)?проезд|" +
            "оплата\\s+проезда|проезд\\s+оплати|" +
            "я\\s+в\\s+автобусе|оплати\\s+поездку|" +
            "квиток\\s+за\\s+проезд|оплати\\s+валидатор"
    )

    /** «Джарвис, оплати проезд 45217» — номер назвали сразу. */
    private val WITH_CODE = Regex(
        "(?:^|\\s)((?:\\d[\\s-]?){5})(?:\\s|$)"
    )

    fun isCommand(raw: String): Boolean {
        val s = raw.lowercase(java.util.Locale.ROOT).replace('ё', 'е').trim()
        if (s.isEmpty()) return false
        return COMMAND_RE.containsMatchIn(s)
    }

    /**
     * Номер оплаты из текста: пять цифр, возможно названных по одной
     * («четыре пять два один семь» → 45217 или «4 5 2 1 7»).
     *
     * Отбрасываем явно не номера: 00000, 2024/2025 (годы), 10000/50000
     * (похоже на суммы и степени), а также любые пятизначные, начинающиеся
     * с нуля — в валидаторах таких нет.
     */
    fun parseCode(raw: String): String? {
        if (raw.isBlank()) return null
        val text = raw.lowercase(java.util.Locale.ROOT)

        // 1. цифры подряд, в том числе разделённые пробелами или дефисами
        val grouped = Regex("(?<![\\d])((?:\\d[\\s-]?){5})(?![\\d])").findAll(text)
        for (m in grouped) {
            val digits = m.groupValues[1].filter { it.isDigit() }
            if (plausible(digits)) return digits
        }

        // 2. цифры словами: «четыре пять два один семь»
        val words = text.split(Regex("[^а-яa-z0-9]+")).filter { it.isNotBlank() }
        val run = StringBuilder()
        for (w in words) {
            val d = digitOf(w)
            if (d == null) {
                run.setLength(0)
                continue
            }
            run.append(d)
            if (run.length == 5) return run.toString()
            if (run.length > 5) run.delete(0, run.length - 1)
        }
        return null
    }

    /** Похоже ли на номер валидатора, а не на год и не на сумму. */
    fun plausible(code: String): Boolean {
        if (code.length != 5 || !code.all { it.isDigit() }) return false
        if (code == "00000") return false
        if (code.startsWith("0")) return false
        if (code in setOf("19999", "20230", "20240", "20250", "20260", "20270")) return false
        if (code in setOf("10000", "20000", "30000", "40000", "50000", "100000")) return false
        return true
    }

    /** Слово → цифра (для продиктованного по одной цифре номера). */
    fun digitOf(word: String): Char? = when (word.trim().lowercase(java.util.Locale.ROOT)) {
        "0", "ноль", "нуль", "zero" -> '0'
        "1", "один", "одна", "one" -> '1'
        "2", "два", "две", "two" -> '2'
        "3", "три", "three" -> '3'
        "4", "четыре", "four" -> '4'
        "5", "пять", "five" -> '5'
        "6", "шесть", "six" -> '6'
        "7", "семь", "seven" -> '7'
        "8", "восемь", "eight" -> '8'
        "9", "девять", "nine" -> '9'
        else -> null
    }

    /** Как произнести номер: по одной цифре, иначе голос читает «сорок пять тысяч». */
    fun spoken(code: String): String {
        val names = mapOf(
            '0' to "ноль", '1' to "один", '2' to "два", '3' to "три", '4' to "четыре",
            '5' to "пять", '6' to "шесть", '7' to "семь", '8' to "восемь", '9' to "девять"
        )
        val parts = code.filter { it.isDigit() }.mapNotNull { names[it] }
        if (parts.isEmpty()) return code
        return parts.joinToString(", ")
    }

    /** Красиво для экрана: 4 5217 — так номер легче сверить с валидатором. */
    fun grouped(code: String): String =
        if (code.length <= 2) code else code.substring(0, 1) + " " + code.substring(1)

    /**
     * Просьба к модели по кадру с валидатора: нужен именно пятизначный номер
     * оплаты, а не маршрут и не время.
     */
    fun visionQuestion(): String =
        "На кадре — валидатор или наклейка с QR-кодом в салоне автобуса. Найди " +
            "пятизначный номер транспорта: именно он вводится в Avtobys в разделе " +
            "«Оплата по бортовому номеру». Ответь одной строкой: сначала пять цифр " +
            "по одной через пробел, затем, если видно, «маршрут N». " +
            "Если пяти цифр не видно — ответь «номер не видно»."

    fun visionSystem(): String =
        "Ты — Джарвис и помогаешь оплатить проезд. Ты получаешь ОДИН кадр с камеры " +
            "телефона, снятый в салоне автобуса. Ты не выдумываешь цифры: если номер " +
            "нечитаем, так и говоришь. Никаких советов по деньгам сверх номера не даёшь."

    /** Подпись панели. */
    fun header(): String = "JARVIS · ОПЛАТА ПРОЕЗДА"

    /**
     * Как искать приложение оплаты среди установленных: по названию.
     * Avtobys в Казахстане ставится именно так, но пользователь мог поставить
     * другое — тогда подойдёт любое с «автобус»/«транспорт»/«оплат» в названии.
     */
    fun appMatches(label: String): Boolean {
        val l = label.lowercase(java.util.Locale.ROOT)
        return l.contains("avtobys") || l.contains("автобис") || l.contains("автобус") ||
            l.contains("avtobus") || l.contains("транспорт") || l.contains("проезд") ||
            l.contains("onay") || l.contains("оңай") || l.contains("оплата проезда")
    }

    /** Слова, которыми можно назвать приложение оплаты, чтобы Джарвис его запомнил. */
    fun isAppBinding(raw: String): Boolean =
        Regex("(?:запомни|это|привяжи|используй).*(?:avtobys|автобис|приложение оплаты)|" +
            "оплата проезда через").containsMatchIn(raw.lowercase(java.util.Locale.ROOT))
}
