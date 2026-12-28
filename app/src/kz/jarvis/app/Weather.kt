package kz.jarvis.app

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Погода без API-ключей.
 *
 * Два источника:
 *  • Open-Meteo — прогноз по дням (сегодня … неделя): максимум/минимум,
 *    вероятность осадков, код погоды WMO. Координаты берём у геокодера
 *    Open-Meteo по названию города, а если город не назвали — у телефона
 *    ([Geo.lastKnown]).
 *  • wttr.in — текущая погода одной строкой, как и раньше. Он же запасной
 *    вариант, если прогноза по дням получить не удалось.
 *
 * Вызывается из фонового потока (см. CommandEngine.Outcome.async).
 */
object Weather {

    /** Текущая погода одной строкой (wttr.in). */
    fun fetch(city: String?): String {
        val place = city?.trim().orEmpty()
        val fmt = "%l: %c %t (ощущается %f), ветер %w, влажность %h"
        val url = "https://wttr.in/" + enc(place) +
            "?format=" + enc(fmt) + "&lang=ru"
        val code = IntArray(1)
        val text = get(url, code) ?: return "Нет связи с сервером погоды: ошибка сети"
        val clean = text.replace(Regex("[\\u2600-\\u27BF\\uFE0F]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return when {
            code[0] !in 200..299 -> "Сервер погоды ответил ошибкой ${code[0]}, сэр."
            clean.length < 3 || !clean.any { it.isDigit() } ->
                "Не разобрал ответ сервера погоды, сэр."
            else -> "Погода: $clean"
        }
    }

    /**
     * Погода на конкретный день, на три дня, на неделю или на названный день
     * недели. Всегда возвращает человеческий текст, даже если сеть подвела.
     */
    fun answer(
        c: android.content.Context,
        city: String?,
        range: Forecast.Range,
        weekday: Int?
    ): String {
        var coords: Pair<Double, Double>? = null
        var name: String? = city

        if (city != null) {
            // «в Астане» / «в Москве» — геокодер ждёт название, поэтому пробуем
            // ещё и форму без окончания: «Астан», «Москв» он тоже понимает
            for (variant in variants(city)) {
                val json = get(
                    "https://geocoding-api.open-meteo.com/v1/search?name=" + enc(variant) +
                        "&count=1&language=ru&format=json"
                ) ?: continue
                coords = Forecast.coordsFromJson(json)
                if (coords != null) {
                    name = Forecast.placeFromJson(json) ?: city
                    break
                }
            }
        } else {
            // город не назвали — берём последнее известное место телефона
            val fix = Geo.lastKnown(c)
            if (fix != null) coords = fix.lat to fix.lng
        }

        if (coords != null) {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min," +
                    "precipitation_probability_max&timezone=auto&forecast_days=7",
                coords.first, coords.second
            )
            val json = get(url)
            val days = if (json != null) Forecast.daysFromJson(json) else emptyList()
            if (days.isNotEmpty()) return Forecast.speech(days, range, weekday, name)
        }

        // запасной путь: текущая погода текстом, но с честной оговоркой
        val now = fetch(city).removePrefix("Погода: ")
        return if (range == Forecast.Range.NOW) {
            "Погода: $now"
        } else {
            "Прогноз по дням получить не удалось, сэр. Сейчас: $now"
        }
    }

    /** Варианты названия: как сказали, и без падежного окончания. */
    private fun variants(city: String): List<String> {
        val out = LinkedHashSet<String>()
        out.add(city)
        val cut = city.trim()
        if (cut.length >= 4) {
            out.add(cut.dropLast(1))
            out.add(cut.dropLast(2))
        }
        return out.filter { it.length >= 3 }.toList()
    }

    // --------------------------------------------------------------- сеть

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Тело ответа или null; код ответа кладём в [codeOut]. */
    private fun get(url: String, codeOut: IntArray? = null): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 9000
        conn.readTimeout = 12000
        conn.setRequestProperty("User-Agent", "Jarvis/Android")
        val code = conn.responseCode
        codeOut?.set(0, code)
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }
        conn.disconnect()
        if (code in 200..299) text else null
    } catch (e: Exception) {
        null
    }
}
