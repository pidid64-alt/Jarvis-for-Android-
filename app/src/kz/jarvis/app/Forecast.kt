package kz.jarvis.app

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Прогноз погоды на дни вперёд — без Android и без ключей, поэтому файл
 * покрыт scripts/test-logic.sh.
 *
 * Почему отдельным файлом: раньше «погода на завтра» разбиралась как город
 * «завтра» (шаблон «на <что-то>» ловил слово времени), и сервис честно
 * отвечал текущей погодой. Здесь — разбор «на какой день» и человеческий
 * текст ответа; сеть живёт в [Weather].
 *
 * Источник данных — Open-Meteo (без ключа): дневные максимум/минимум,
 * вероятность осадков и код погоды WMO на семь дней.
 */
object Forecast {

    /** Что именно спросили. */
    enum class Range { NOW, TODAY, TOMORROW, DAY_AFTER, THREE, WEEK, WEEKDAY }

    /** Один день прогноза. */
    data class Day(
        val date: String,
        val code: Int,
        val tMax: Int,
        val tMin: Int,
        val rain: Int
    )

    /**
     * Служебные слова и слова времени. Границы слова заданы явно
     * (`(?<![\p{L}])…(?![\p{L}])`), потому что java-«\b» не понимает
     * кириллицу: иначе «за» съедало «завтра» и оставалось «тра».
     */
    private val WEATHER_WORDS = Regex(
        "(?<![\\p{L}])(?:" +
            "погод[а-яa-z0-9]*|прогноз[а-яa-z0-9]*|температур[а-яa-z0-9]*|градус[а-яa-z0-9]*|" +
            "дожд[а-я]*|снег[а-я]*|ветер|жарко|холодно|тепло|на улице|за окном|" +
            "сколько|какая|какой|какое|будет|ли|сейчас|скажи|покажи|мне|сэр|джарвис|" +
            "что|за|на|по|в|во|с|до|день|дня|дней|сутки|суток|недел[а-я]*|" +
            "сегодня|сегодняшн[а-я]*|завтра|завтрашн[а-я]*|послезавтра|" +
            "утром|днём|днем|вечером|ночью|числа|ближайш[а-я]*" +
            ")(?![\\p{L}])"
    )

    private val WEEKDAYS = listOf(
        "понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье"
    )

    /** «в среду», «в субботу» → 3 и 6 (ISO, с понедельника = 1). */
    fun weekdayOf(phrase: String): Int? {
        val s = phrase.lowercase(Locale.ROOT).replace('ё', 'е')
        if (!Regex("\\bв\\s+").containsMatchIn(s) && !Regex("\\bна\\s+").containsMatchIn(s)) {
            return null
        }
        val forms = mapOf(
            1 to listOf("понедельник", "понедельника"),
            2 to listOf("вторник", "вторника"),
            3 to listOf("среду", "среды", "среда"),
            4 to listOf("четверг", "четверга"),
            5 to listOf("пятницу", "пятницы", "пятница"),
            6 to listOf("субботу", "субботы", "суббота"),
            7 to listOf("воскресенье", "воскресенья")
        )
        for ((day, words) in forms) {
            if (words.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(s) }) return day
        }
        return null
    }

    /** Какой период просят. По умолчанию — текущая погода, как и раньше. */
    fun rangeOf(phrase: String): Range {
        val s = phrase.lowercase(Locale.ROOT).replace('ё', 'е')
        if (weekdayOf(s) != null) return Range.WEEKDAY
        if (Regex("\\bпослезавтра").containsMatchIn(s)) return Range.DAY_AFTER
        if (Regex("\\bна\\s+недел|\\bнедел[юи]\\b|\\bна\\s+7\\s+дн|\\bна\\s+семь\\s+дн|" +
                "\\bна\\s+выходн").containsMatchIn(s)) {
            return Range.WEEK
        }
        if (Regex("\\bна\\s+(?:три|3)\\s+дн|\\bтри\\s+дня").containsMatchIn(s)) return Range.THREE
        if (Regex("\\bзавтра").containsMatchIn(s)) return Range.TOMORROW
        if (Regex("\\bсегодня").containsMatchIn(s)) return Range.TODAY
        return Range.NOW
    }

    /**
     * Город из фразы. Слова времени и служебные слова выкидываем, поэтому
     * «погода на завтра» больше не превращается в город «завтра».
     */
    fun cityOf(phrase: String): String? {
        var s = " " + phrase.lowercase(Locale.ROOT).replace('ё', 'е') + " "
        s = Regex("[^\\p{L}\\p{N}\\s-]").replace(s, " ")
        // названия дней недели — тоже не город
        for (w in WEEKDAYS) {
            s = Regex("(?<![\\p{L}])" + w + "[а-я]*(?![\\p{L}])").replace(s, " ")
        }
        s = WEATHER_WORDS.replace(s, " ")
        val city = s.replace(Regex("\\s+"), " ").trim().trim('-').trim()
        if (city.length < 3) return null
        // одно слово из букв — уже похоже на город; несколько слов тоже берём
        return city.split(' ').joinToString(" ") { w ->
            w.replaceFirstChar { it.uppercase(Locale.ROOT) }
        }
    }

    // ------------------------------------------------------------- разбор JSON

    /** Значения массива по ключу: `"time":[...]`. */
    private fun array(json: String, key: String): List<String> {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)
            ?: return emptyList()
        return m.groupValues[1].split(',').map { it.trim().trim('"') }.filter { it.isNotEmpty() }
    }

    /** null в JSON сервер ставит вместо отсутствующего значения — сохраняем позицию. */
    private fun numbers(json: String, key: String): List<Int?> =
        array(json, key).map { it.toDoubleOrNull()?.toInt() }

    /** Дневной прогноз из ответа Open-Meteo. Пустой список — не разобрали. */
    fun daysFromJson(json: String): List<Day> {
        val dates = array(json, "time").filter { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
        if (dates.isEmpty()) return emptyList()
        val codes = numbers(json, "weather_code")
        val max = numbers(json, "temperature_2m_max")
        val min = numbers(json, "temperature_2m_min")
        val rain = numbers(json, "precipitation_probability_max")
        return dates.indices.map { i ->
            Day(
                date = dates[i],
                code = codes.getOrNull(i) ?: 0,
                tMax = max.getOrNull(i) ?: 0,
                tMin = min.getOrNull(i) ?: 0,
                rain = rain.getOrNull(i) ?: -1
            )
        }
    }

    /** Название места из ответа геокодера Open-Meteo. */
    fun placeFromJson(json: String): String? =
        Regex("\"name\"\\s*:\\s*\"([^\"]{2,60})\"").find(json)?.groupValues?.get(1)

    /** Координаты из ответа геокодера: широта и долгота. */
    fun coordsFromJson(json: String): Pair<Double, Double>? {
        val lat = Regex("\"latitude\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json)
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val lon = Regex("\"longitude\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json)
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        return lat to lon
    }

    // ------------------------------------------------------------- текст ответа

    /** Код WMO → человеческое описание. */
    fun describe(code: Int): String = when (code) {
        0 -> "ясно"
        1 -> "почти ясно"
        2 -> "переменная облачность"
        3 -> "пасмурно"
        45, 48 -> "туман"
        51, 53, 55 -> "морось"
        56, 57 -> "ледяная морось"
        61 -> "небольшой дождь"
        63 -> "дождь"
        65 -> "сильный дождь"
        66, 67 -> "ледяной дождь"
        71 -> "небольшой снег"
        73 -> "снег"
        75 -> "сильный снег"
        77 -> "снежная крупа"
        80, 81 -> "ливень"
        82 -> "сильный ливень"
        85, 86 -> "снегопад"
        95 -> "гроза"
        96, 99 -> "гроза с градом"
        else -> "без осадков"
    }

    /** Название дня для фразы: «сегодня», «завтра», «в среду». */
    fun dayLabel(day: Day, index: Int): String = when (index) {
        0 -> "сегодня"
        1 -> "завтра"
        2 -> "послезавтра"
        else -> {
            val dow = try {
                LocalDate.parse(day.date, DateTimeFormatter.ISO_LOCAL_DATE).dayOfWeek.value
            } catch (e: Exception) {
                0
            }
            if (dow in 1..7) "в " + weekdayForms[dow - 1] else day.date
        }
    }

    /** Винительный падеж — «в среду», «в пятницу». */
    private val weekdayForms = listOf(
        "понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье"
    )

    /** Один день: «завтра — облачно, днём 3, ночью −5, дождь 40%». */
    private fun dayText(day: Day, index: Int): String {
        val rain = if (day.rain in 0..100) ", осадки ${day.rain}%" else ""
        return "${dayLabel(day, index)} — ${describe(day.code)}, " +
            "днём ${pretty(day.tMax)}, ночью ${pretty(day.tMin)}$rain"
    }

    private fun pretty(t: Int): String = when {
        t > 0 -> "+$t°"
        t < 0 -> "−${-t}°"
        else -> "0°"
    }

    /**
     * Ответ на запрос: для одного дня — короткая фраза, для недели — по дням.
     * [days] — прогноз с сегодняшнего дня.
     */
    fun speech(days: List<Day>, range: Range, weekday: Int?, city: String?): String {
        if (days.isEmpty()) return "Не разобрал прогноз с сервера, сэр."
        val place = if (city.isNullOrBlank()) "" else " в $city"
        return when (range) {
            Range.TODAY -> "Сегодня$place: ${dayText(days[0], 0).substringAfter("— ")}."
            Range.TOMORROW -> if (days.size > 1) {
                "Завтра$place: ${dayText(days[1], 1).substringAfter("— ")}."
            } else {
                "Прогноз на завтра сервер не дал, сэр. Сегодня: " +
                    dayText(days[0], 0).substringAfter("— ") + "."
            }
            Range.DAY_AFTER -> if (days.size > 2) {
                "Послезавтра$place: ${dayText(days[2], 2).substringAfter("— ")}."
            } else {
                "На послезавтра прогноза нет, сэр. " + speech(days, Range.TOMORROW, null, city)
            }
            Range.THREE -> {
                val take = days.take(3)
                "Погода на три дня$place: " +
                    take.mapIndexed { i, d -> dayText(d, i) }.joinToString(". ") + "."
            }
            Range.WEEK -> {
                val take = days.take(7)
                "Погода на неделю$place: " +
                    take.mapIndexed { i, d -> dayText(d, i) }.joinToString(". ") + "."
            }
            Range.WEEKDAY -> {
                val idx = days.indexOfFirst { d ->
                    try {
                        LocalDate.parse(d.date, DateTimeFormatter.ISO_LOCAL_DATE)
                            .dayOfWeek.value == weekday
                    } catch (e: Exception) {
                        false
                    }
                }
                if (idx < 0 || weekday == null) {
                    "На этот день прогноза нет, сэр — есть только на неделю вперёд. " +
                        speech(days, Range.TODAY, null, city)
                } else {
                    val label = weekdayForms[weekday - 1]
                    "В ${label.replaceFirstChar { it.uppercase(Locale.ROOT) }} " +
                        "(${monthDay(days[idx].date)})" +
                        "$place: ${dayText(days[idx], idx).substringAfter("— ")}."
                }
            }
            Range.NOW -> "Сегодня$place: ${dayText(days[0], 0).substringAfter("— ")}."
        }
    }

    /** «26 декабря» из «2026-12-26». */
    fun monthDay(date: String): String = try {
        val d = LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE)
        d.dayOfMonth.toString() + " " + months[d.monthValue - 1]
    } catch (e: Exception) {
        date
    }

    private val months = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )
}
