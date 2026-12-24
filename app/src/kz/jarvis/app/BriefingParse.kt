package kz.jarvis.app

import java.util.Calendar
import java.util.Locale

/**
 * Разбор «секретарских» фраз для ежедневного доклада: какой период просят
 * («сегодня», «завтра», «на неделю»), подтверждение опасных действий,
 * тихие часы, а также голосовое создание / перенос / удаление событий.
 *
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object BriefingParse {

    /** Период доклада. */
    enum class Range { TODAY, TOMORROW, WEEK }

    /** Вид доклада: утренний, вечерний (о завтрашнем дне) или по запросу. */
    enum class Kind { MORNING, EVENING, ON_DEMAND }

    /** Черновик события, созданного голосом. */
    data class NewEvent(
        val title: String,
        val startMillis: Long,
        val durationMin: Int
    )

    /** Событие, у которого известен только заголовок (время спросим отдельно). */
    data class DraftEvent(val title: String)

    /** Перенос события: что искать и на какой момент перенести. */
    data class MoveEvent(val query: String, val startMillis: Long)

    /** Тихие часы: [from] и [to] — минуты от полуночи. */
    data class Quiet(val from: Int, val to: Int) {
        fun contains(minuteOfDay: Int): Boolean =
            if (from == to) false
            else if (from < to) minuteOfDay >= from && minuteOfDay < to
            else minuteOfDay >= from || minuteOfDay < to
    }

    private val PLAN_WORDS = Regex(
        "план|расписан|дела|событ|заплан|календар|доклад|занят|встреч|мероприят"
    )

    // ------------------------------------------------------------- период

    /**
     * Какое расписание просят. null — фраза не про планы, её должны обработать
     * другие разделы (погода, напоминания, вопросы к модели).
     */
    fun rangeOf(raw: String): Range? {
        val s = TimeParse.foldNumbers(raw).lowercase(Locale.ROOT).replace('ё', 'е')
        if (Regex("что такое|кто такой|объясни|определение").containsMatchIn(s)) return null
        val asks = Regex("^(?:что|какие|какое|сколько|расскажи|покажи|есть ли|доложи|скажи|планы)")
            .containsMatchIn(s)
        val hasMarker = Regex("завтра|сегодня|недел").containsMatchIn(s)
        if (!PLAN_WORDS.containsMatchIn(s) && !(asks && hasMarker)) return null
        // «напомни про встречу» — это напоминание, а не доклад
        if (Regex("напомни|поставь будильник|таймер").containsMatchIn(s)) return null

        if (Regex("недел|семь дн").containsMatchIn(s)) return Range.WEEK
        if (Regex("завтра|завтрашн").containsMatchIn(s)) return Range.TOMORROW
        if (Regex("сегодня|сегодняшн|на день").containsMatchIn(s)) return Range.TODAY
        // «какие у меня дела», «что по плану», «есть ли у меня встречи»
        if (Regex("^(?:что|какие|какое|сколько|расскажи|покажи|есть ли|доложи|скажи)")
                .containsMatchIn(s)
        ) return Range.TODAY
        return null
    }

    /** «утренний доклад», «вечерний доклад», «сделай доклад». */
    fun kindOf(raw: String): Kind? {
        val s = raw.lowercase(Locale.ROOT).replace('ё', 'е')
        if (Regex("утренн|с утра|доброе утро").containsMatchIn(s) &&
            Regex("доклад|сводк|бриф|итог").containsMatchIn(s)
        ) return Kind.MORNING
        if (Regex("вечерн|на вечер").containsMatchIn(s) &&
            Regex("доклад|сводк|бриф|итог").containsMatchIn(s)
        ) return Kind.EVENING
        if (Regex("^(?:сделай|проведи|зачитай|дай)?\\s*доклад$").containsMatchIn(s)) return Kind.ON_DEMAND
        return null
    }

    /** Согласие на опасное действие («да», «подтверждаю», «удали»). */
    fun confirm(raw: String): Boolean {
        val s = raw.lowercase(Locale.ROOT).replace('ё', 'е').trim().trim('.', '!', ',')
        return Regex("^(?:да|давай|ага|угу|конечно|верно|подтверждаю|подтверди|" +
            "согласен|согласна|ок|окей|хорошо|точно|именно так|все верно|делай)$")
            .matches(s) || Regex("^да,?\\s+(?:подтверждаю|верно|удаляй|переноси|делай)")
            .containsMatchIn(s)
    }

    /** Отказ («нет», «отмена»). */
    fun decline(raw: String): Boolean {
        val s = raw.lowercase(Locale.ROOT).replace('ё', 'е').trim().trim('.', '!', ',')
        return Regex("^(?:нет|не надо|не нужно|отмена|отмени|неа|не хочу|оставь)$").matches(s)
    }

    // --------------------------------------------------------- тихие часы

    /** «07:30» → 450; «7» → 420. null — строку не разобрать. */
    fun minuteOfDay(hhmm: String): Int? {
        val s = hhmm.trim()
        Regex("^(\\d{1,2})[:.](\\d{2})$").find(s)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return null
            val min = m.groupValues[2].toIntOrNull() ?: return null
            if (h !in 0..23 || min !in 0..59) return null
            return h * 60 + min
        }
        val h = s.toIntOrNull() ?: return null
        if (h !in 0..23) return null
        return h * 60
    }

    fun clockText(minuteOfDay: Int): String {
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        return "%02d:%02d".format(m / 60, m % 60)
    }

    fun quietOf(from: String, to: String): Quiet? {
        val a = minuteOfDay(from) ?: return null
        val b = minuteOfDay(to) ?: return null
        return Quiet(a, b)
    }

    /** Тихие часы по умолчанию: 23:00–07:00. */
    val DEFAULT_QUIET = Quiet(23 * 60, 7 * 60)

    fun inQuiet(now: Long, quiet: Quiet?): Boolean {
        if (quiet == null) return false
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        return quiet.contains(cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE))
    }

    // ------------------------------------------------- создание события

    private val EVENT_NOUN = Regex(
        "событие|события|встреч[а-я]*|дел[а-я]*|задач[а-я]*|запись|созвон|мероприят[а-я]*"
    )

    private val CREATE_VERB = Regex(
        "^(?:добавь|добавить|создай|создать|запланируй|запланировать|поставь|внеси|назначь)" +
            "(?:\\s+в\\s+календар[а-я]*)?\\s*(.*)$"
    )

    /**
     * «добавь встречу с Иваном завтра в 15:30».
     * Если время не названо — вернётся [DraftEvent]: Джарвис спросит время.
     */
    fun newEvent(raw: String, now: Long): Any? {
        val s = TimeParse.foldNumbers(raw).lowercase(Locale.ROOT).replace('ё', 'е').trim()
        val body = CREATE_VERB.find(s)?.groupValues?.get(1)?.trim() ?: return null
        if (body.isEmpty()) return null
        // «добавь в список покупок молоко» — это списки, не календарь
        if (Regex("в список|в заметк|покупк").containsMatchIn(s)) return null

        val noun = EVENT_NOUN.find(body)?.value
        var rest = body
        if (noun != null) rest = body.removeRange(EVENT_NOUN.find(body)!!.range).trim()

        val day = dayOffset(rest, now)
        val time = findClock(rest)
        var title = rest
        if (day != null) title = title.replace(day.first, " ")
        if (time != null) title = title.replace(time.first, " ")
        title = title
            .replace(Regex("\\b(?:завтра|сегодня|послезавтра)\\b"), " ")
            .replace(Regex("\\bв\\s+(?:понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)\\b"), " ")
            .replace(Regex("\\bна\\s+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim().trim(',', '.', '-', '—', ':')

        val titleText = buildTitle(noun, title)
        if (titleText.isEmpty()) return null
        if (time == null) return DraftEvent(titleText)

        val start = startMillis(now, day?.second ?: 0, time.second.first, time.second.second)
        return NewEvent(titleText, start, duration(rest))
    }

    /** «перенеси встречу с врачом на 18:00». */
    fun moveEvent(raw: String, now: Long): MoveEvent? {
        val s = TimeParse.foldNumbers(raw).lowercase(Locale.ROOT).replace('ё', 'е').trim()
        val m = Regex("^(?:перенеси|перенести|переставь|сдвинь)\\s+(.*)$").find(s) ?: return null
        val body = m.groupValues[1].trim()
        val time = findClock(body) ?: return null
        val onIdx = Regex("\\s(?:на|к)\\s+" + Regex.escape(time.first)).find(body)
            ?: Regex("\\s(?:на|к)\\s").findAll(body).lastOrNull() ?: return null
        var query = body.substring(0, onIdx.range.first).trim()
        query = query.removePrefix("событие ").removePrefix("встречу ").removePrefix("встреча ")
            .removePrefix("дело ").removePrefix("задачу ").trim()
            .removePrefix("со ").removePrefix("с ").removePrefix("о ").removePrefix("об ").trim()
        if (query.length < 2) return null
        val day = dayOffset(body, now)
        val start = startMillis(now, day?.second ?: 0, time.second.first, time.second.second)
        return MoveEvent(query, start)
    }

    /** «удали событие «встреча с врачом»», «отмени встречу с врачом». */
    fun deleteEvent(raw: String): String? {
        val s = TimeParse.foldNumbers(raw).lowercase(Locale.ROOT).replace('ё', 'е').trim()
        val m = Regex("^(?:удали|удалить|отмени|отменить|убери|сотри)\\s+(.*)$").find(s)
            ?: return null
        var q = m.groupValues[1].trim()
        if (Regex("напоминание|список|покупк|заметк|таймер").containsMatchIn(q)) return null
        q = q.removePrefix("событие ").removePrefix("события ").removePrefix("из календаря ")
            .trim()
            .trim('"', '«', '»', '\'')
        return if (q.length >= 2) q else null
    }

    /** «во сколько?» — ответ пользователя временем, для отложенного события. */
    fun clockAnswer(raw: String, now: Long): Long? {
        val s = TimeParse.foldNumbers(raw).lowercase(Locale.ROOT).replace('ё', 'е').trim()
        val time = findClock(s) ?: return null
        val day = dayOffset(s, now)
        return startMillis(now, day?.second ?: 0, time.second.first, time.second.second)
    }

    // ------------------------------------------------------------- внутри

    /**
     * День события: («слово», смещение в днях). Неделя считается от сегодня:
     * «в пятницу» — ближайшая пятница (сегодняшняя, если время ещё впереди).
     */
    private fun dayOffset(s: String, now: Long): Pair<String, Int>? {
        Regex("послезавтра").find(s)?.let { return it.value to 2 }
        Regex("завтра").find(s)?.let { return it.value to 1 }
        Regex("сегодня").find(s)?.let { return it.value to 0 }
        val wd = Regex("в\\s+(понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)")
            .find(s) ?: return null
        val target = when (wd.groupValues[1]) {
            "понедельник" -> Calendar.MONDAY
            "вторник" -> Calendar.TUESDAY
            "среду" -> Calendar.WEDNESDAY
            "четверг" -> Calendar.THURSDAY
            "пятницу" -> Calendar.FRIDAY
            "субботу" -> Calendar.SATURDAY
            else -> Calendar.SUNDAY
        }
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val today = cal.get(Calendar.DAY_OF_WEEK)
        var delta = (target - today + 7) % 7
        if (delta == 0) delta = 0 else delta
        return wd.value to delta
    }

    /** Время из фразы: («слово», (часы, минуты)). */
    private fun findClock(s: String): Pair<String, Pair<Int, Int>>? {
        val re = Regex(
            "(?:^|\\s)(?:в|на|к)\\s+(\\d{1,2}[:.]\\d{2}|\\d{1,2}(?:\\s*час[а-я]*)?(?:\\s*(?:утра|дня|вечера|ночи))?)"
        )
        val m = re.find(s) ?: return null
        val clock = TimeParse.clockOf(m.groupValues[1]) ?: return null
        return m.value.trim() to (clock.hour to clock.minute)
    }

    private fun duration(s: String): Int {
        Regex("на\\s+(\\d+)\\s*(?:минут|мин)").find(s)?.let { m ->
            m.groupValues[1].toIntOrNull()?.let { if (it in 5..600) return it }
        }
        Regex("на\\s+(\\d+)\\s*час").find(s)?.let { m ->
            m.groupValues[1].toIntOrNull()?.let { if (it in 1..12) return it * 60 }
        }
        if (Regex("на\\s+час\\b|полтора часа|на полтора часа").containsMatchIn(s)) return 90
        if (Regex("полчаса|на полчаса").containsMatchIn(s)) return 30
        return 60
    }

    private fun startMillis(now: Long, dayDelta: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, dayDelta)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // время уже прошло и день не назван — переносим на завтра
        if (dayDelta == 0 && cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun buildTitle(noun: String?, rest: String): String {
        val base = when {
            noun == null -> ""
            noun.startsWith("встреч") -> "Встреча"
            noun.startsWith("событ") -> "Событие"
            noun.startsWith("дел") -> "Дело"
            noun.startsWith("задач") -> "Задача"
            noun.startsWith("созвон") -> "Созвон"
            noun.startsWith("мероприят") -> "Мероприятие"
            else -> "Событие"
        }
        val tail = rest
            .replace(Regex("^(?:со|с|о|об|про|по|для|к)\\s+"), "")
            .trim()
            .let { t ->
                // «с иваном» → «с Иваном», а не «С Иваном»
                val keep = Regex("^(со|с|о|об|про|по|для|к)\\s+(.*)$").find(rest.trim())
                if (keep != null) {
                    val prep = keep.groupValues[1]
                    val word = keep.groupValues[2].trim()
                    "$prep " + word.replaceFirstChar { it.uppercaseChar() }
                } else {
                    t.replaceFirstChar { it.uppercaseChar() }
                }
            }
        val withPrep = Regex("^(?:со|с|о|об|про|по|для|к)\\s").containsMatchIn(tail)
        val joined = when {
            base.isEmpty() && tail.isEmpty() -> ""
            base.isEmpty() -> tail
            tail.isEmpty() -> base
            withPrep -> "$base $tail"
            else -> "$base: $tail"
        }
        return joined.replaceFirstChar { it.uppercaseChar() }
    }
}
