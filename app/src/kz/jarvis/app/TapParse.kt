package kz.jarvis.app

/**
 * Разбор «нажми 300 800» — нажатие по координатам.
 *
 * Зачем отдельный файл: голосовое нажатие должно быть предсказуемым, а его
 * разбор — проверяемым без телефона. Здесь только текст: «нажми 300 800»,
 * «нажми по координатам 300, 800», «тапни 300 на 800», «нажми 40% 70%»,
 * «нажми в центре», «нажми справа внизу».
 *
 * Сам жест делает [Hands] через сервис специальных возможностей: без него
 * Android не даёт касаться чужих окон.
 */
object TapParse {

    /**
     * Куда жать. Либо пиксели ([x], [y]), либо доли экрана ([fx], [fy] от 0 до 1).
     */
    data class Tap(
        val x: Int?,
        val y: Int?,
        val fx: Double?,
        val fy: Double?,
        val durationMs: Long = 60
    ) {
        val relative: Boolean get() = fx != null && fy != null

        /** Как сказать об этом вслух. */
        fun describe(): String = if (relative) {
            "в точке ${pct(fx ?: 0.0)}% × ${pct(fy ?: 0.0)}%"
        } else {
            "в точке ${x ?: 0}, ${y ?: 0}"
        }

        private fun pct(v: Double): Int = Math.round(v * 100).toInt()
    }

    private val VERB = Regex("(нажми|нажмите|нажать|тапни|тапните|тыкни|кликни|ткни)")

    private val NOISE = listOf(
        "пожалуйста", "по координатам", "координаты", "координат", "в точке", "точке",
        "на экране", "экран", "сэр", "джарвис", "точка", "место"
    )

    /** Слова-места: «справа внизу», «слева сверху», «по центру». */
    private data class Spot(val fx: Double, val fy: Double)

    fun parse(raw: String): Tap? {
        var s = raw.trim().lowercase(java.util.Locale.ROOT).replace('ё', 'е')
        if (s.isEmpty()) return null
        if (!VERB.containsMatchIn(s)) return null
        s = s.replace(VERB, " ").trim()
        for (w in NOISE) s = s.replace(w, " ")
        s = s.replace(Regex("[^0-9a-zа-я%.\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (s.isEmpty()) return null

        // доли экрана: «40% 70%», «40 процентов 70 процентов»
        val percent = Regex("(\\d{1,3})\\s*(?:%|процент[а-я]*)").findAll(s).toList()
        if (percent.size >= 2) {
            val fx = percent[0].groupValues[1].toDoubleOrNull() ?: return null
            val fy = percent[1].groupValues[1].toDoubleOrNull() ?: return null
            if (fx !in 0.0..100.0 || fy !in 0.0..100.0) return null
            return Tap(null, null, fx / 100.0, fy / 100.0)
        }

        // пиксели: «300 800», «300, 800», «300 на 800», «300x800», «300 х 800»
        val digits = Regex("\\d{1,5}").findAll(s).map { it.value }.toList()
        if (digits.size >= 2) {
            val x = digits[0].toIntOrNull() ?: return null
            val y = digits[1].toIntOrNull() ?: return null
            if (x !in 0..30_000 || y !in 0..30_000) return null
            return Tap(x, y, null, null)
        }

        // «в центре», «справа внизу» — без чисел
        val spot = spot(s) ?: return null
        return Tap(null, null, spot.fx, spot.fy)
    }

    private fun spot(s: String): Spot? {
        val left = Regex("\\bслев|лев").containsMatchIn(s)
        val right = Regex("\\bсправ|прав").containsMatchIn(s)
        val top = Regex("\\bсверху|верх|вверху").containsMatchIn(s)
        val bottom = Regex("\\bснизу|низ|внизу").containsMatchIn(s)
        val center = Regex("центр|середин").containsMatchIn(s)
        if (center && !left && !right && !top && !bottom) return Spot(0.5, 0.5)
        if (!left && !right && !top && !bottom) return null
        val fx = when {
            left -> 0.15
            right -> 0.85
            else -> 0.5
        }
        val fy = when {
            top -> 0.15
            bottom -> 0.85
            else -> 0.5
        }
        return Spot(fx, fy)
    }

    /** Короткая подсказка для справки. */
    fun hint(): String =
        "«нажми 300 800» — касание в этой точке экрана; ещё можно «нажми 40% 70%», " +
            "«нажми в центре», «нажми справа внизу»."
}
