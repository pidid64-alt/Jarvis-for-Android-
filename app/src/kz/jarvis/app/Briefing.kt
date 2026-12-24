package kz.jarvis.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Ежедневный доклад: собирает настоящее расписание из календаря Android,
 * напоминаний Джарвиса, заметок, погоды (если включена) и — при выданном
 * доступе — считает активные уведомления. Умеет утренний и вечерний доклад,
 * тихие часы, напоминание о приближении события и голосовое создание,
 * перенос и удаление событий с подтверждением.
 *
 * Ничего не придумывает: нет данных — так и говорит.
 */
object Briefing {

    const val KIND_MORNING = "morning"
    const val KIND_EVENING = "evening"
    const val KIND_EVENT = "event_soon"

    private const val PREF = "jarvis_briefing"
    private const val K_PENDING = "pending"
    private const val K_ARMED_EVENTS = "armed_events"

    private const val REQ_MORNING = 9301
    private const val REQ_EVENING = 9302
    private const val REQ_EVENT = 9400

    /** Отложенное действие с календарём, ждущее подтверждения. */
    data class Pending(
        val action: String,      // add / move / delete
        val title: String,
        val start: Long,         // новое (или создаваемое) время
        val eventId: Long,
        val oldStart: Long
    )

    // ------------------------------------------------------------- отчёты

    /** Полный доклад на указанный период. [weather] — уже полученная погода. */
    fun compose(
        c: Context,
        range: BriefingParse.Range,
        now: Long = System.currentTimeMillis(),
        weather: String? = null,
        greeting: String? = null
    ): String {
        val sb = StringBuilder()
        val hello = greeting ?: when {
            range == BriefingParse.Range.TOMORROW -> "Сэр."
            isMorning(now) -> "Доброе утро, сэр."
            isEvening(now) -> "Добрый вечер, сэр."
            else -> "Слушаю, сэр."
        }
        sb.append(hello).append(' ')

        when (range) {
            BriefingParse.Range.TODAY -> sb.append("Сегодня ").append(CalendarStore.dayText(now)).append('.')
            BriefingParse.Range.TOMORROW -> {
                val t = now + 86_400_000L
                sb.append("Завтра ").append(CalendarStore.dayText(t)).append('.')
            }
            BriefingParse.Range.WEEK -> sb.append("Расписание на неделю, начиная с ")
                .append(CalendarStore.dayText(now)).append('.')
        }

        sb.append('\n').append(calendarPart(c, range, now))
        remindersPart(c, range, now)?.let { sb.append('\n').append(it) }
        notesPart(c)?.let { sb.append('\n').append(it) }
        notificationsPart(c)?.let { sb.append('\n').append(it) }
        if (!weather.isNullOrBlank()) sb.append('\n').append(weather.trim())

        sb.append('\n').append(closing(range, now))
        return sb.toString()
    }

    private fun calendarPart(c: Context, range: BriefingParse.Range, now: Long): String {
        if (!Prefs.briefingCalendar(c)) return "Календарь в докладе отключён в настройках."
        if (!CalendarStore.canRead(c)) {
            return "Календарь мне недоступен: нет разрешения. Дайте доступ — и я расскажу о событиях."
        }
        val from: Long
        val to: Long
        when (range) {
            BriefingParse.Range.TODAY -> {
                from = now; to = CalendarStore.endOfDay(now)
            }
            BriefingParse.Range.TOMORROW -> {
                from = CalendarStore.endOfDay(now)
                to = CalendarStore.endOfDay(from)
            }
            BriefingParse.Range.WEEK -> {
                from = now; to = CalendarStore.endOfDay(now) + 6 * 86_400_000L
            }
        }
        val events = CalendarStore.events(c, from, to, 60)
        if (events == null) return "Не смог прочитать календарь, сэр."

        if (events.isEmpty()) {
            return when (range) {
                BriefingParse.Range.TODAY -> "В календаре на сегодня событий нет."
                BriefingParse.Range.TOMORROW -> "В календаре на завтра событий нет."
                BriefingParse.Range.WEEK -> "На неделе событий в календаре нет."
            }
        }

        val sb = StringBuilder()
        if (range == BriefingParse.Range.WEEK) {
            sb.append("Событий на неделе: ").append(events.size).append('.')
            var currentDay = -1L
            for (e in events.take(24)) {
                val day = CalendarStore.startOfDay(e.start)
                if (day != currentDay) {
                    currentDay = day
                    sb.append('\n').append(CalendarStore.dayText(day)).append(": ")
                } else {
                    sb.append("; ")
                }
                sb.append(timeOf(e)).append(' ').append(e.title)
            }
            sb.append('.')
            return sb.toString()
        }

        sb.append(if (range == BriefingParse.Range.TODAY) "Событий на сегодня: " else "Событий на завтра: ")
            .append(events.size).append('.')
        for (e in events.take(12)) {
            sb.append('\n').append(timeOf(e)).append(" — ").append(e.title)
            val place = e.location.trim()
            if (place.isNotEmpty()) sb.append(", ").append(place.take(60))
            if (!e.allDay && e.minutes > 0) {
                sb.append(" (").append(CallMatch.plural(e.minutes, "минута", "минуты", "минут")).append(')')
            }
        }
        return sb.toString()
    }

    private fun timeOf(e: CalendarStore.Event): String =
        if (e.allDay) "весь день" else CalendarStore.timeText(e.start)

    private fun remindersPart(c: Context, range: BriefingParse.Range, now: Long): String? {
        if (!Prefs.briefingReminders(c)) return null
        val items = ReminderScheduler.items(c).filter {
            it.kind == ReminderScheduler.KIND_REMINDER && inRange(it.at, range, now)
        }
        if (items.isEmpty()) {
            return if (range == BriefingParse.Range.TODAY) "Напоминаний на сегодня нет." else null
        }
        val sb = StringBuilder("Напоминаний: ").append(items.size).append('.')
        for (it in items.take(6)) {
            sb.append(' ').append(CalendarStore.timeText(it.at)).append(" — ").append(it.text.take(80)).append(';')
        }
        return sb.toString().trimEnd(';')
    }

    private fun notesPart(c: Context): String? {
        if (!Prefs.briefingNotes(c)) return null
        val count = Lists.count(c, Lists.NOTES)
        val shop = Lists.count(c, Lists.SHOP)
        if (count == 0 && shop == 0) return null
        val sb = StringBuilder()
        if (count > 0) {
            val shown = Lists.show(c, Lists.NOTES).removePrefix("В списке заметок ")
            sb.append("В заметках ").append(shown.take(220))
        }
        if (shop > 0) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append("В списке покупок пунктов: ").append(shop).append('.')
        }
        return sb.toString()
    }

    /** Активные уведомления — только если выдан доступ к уведомлениям. */
    private fun notificationsPart(c: Context): String? {
        if (!Prefs.briefingNotifications(c)) return null
        val nm = c.getSystemService(android.app.NotificationManager::class.java) ?: return null
        val active = try {
            nm.activeNotifications
        } catch (e: Exception) {
            null
        } ?: return null
        if (active.isEmpty()) return null
        val apps = active.mapNotNull { s ->
            try {
                val pm = c.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(s.packageName, 0)).toString()
            } catch (e: Exception) {
                null
            }
        }.distinct().take(4)
        val who = if (apps.isEmpty()) "" else " (${apps.joinToString(", ")})"
        return "В шторке уведомлений: ${active.size}$who."
    }

    private fun closing(range: BriefingParse.Range, now: Long): String = when (range) {
        BriefingParse.Range.TODAY -> "Хотите, расскажу подробнее о любом событии?"
        BriefingParse.Range.TOMORROW -> "Это всё на завтра, сэр."
        BriefingParse.Range.WEEK -> "Могу рассказать подробнее о любом дне."
    }

    private fun inRange(at: Long, range: BriefingParse.Range, now: Long): Boolean {
        val todayEnd = CalendarStore.endOfDay(now)
        return when (range) {
            BriefingParse.Range.TODAY -> at in now..todayEnd
            BriefingParse.Range.TOMORROW -> at in todayEnd..(todayEnd + 86_400_000L)
            BriefingParse.Range.WEEK -> at in now..(todayEnd + 6 * 86_400_000L)
        }
    }

    private fun isMorning(now: Long): Boolean =
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) < 12

    private fun isEvening(now: Long): Boolean =
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) >= 17

    // ----------------------------------------------------- автоматический доклад

    /** Текст автоматического доклада (утро — сегодня, вечер — завтра). */
    fun scheduledText(c: Context, kind: String, now: Long = System.currentTimeMillis()): String {
        val weather = if (Prefs.briefingWeather(c) && kind == KIND_MORNING) {
            try {
                Weather.fetch("")
            } catch (e: Exception) {
                null
            }
        } else null
        return when (kind) {
            KIND_EVENING -> compose(c, BriefingParse.Range.TOMORROW, now, null, "Добрый вечер, сэр.")
            else -> compose(c, BriefingParse.Range.TODAY, now, weather, "Доброе утро, сэр.")
        }
    }

    /** Сработал будильник доклада или напоминание о событии. */
    fun onAlarm(c: Context, kind: String, eventTitle: String?, eventAt: Long) {
        val now = System.currentTimeMillis()
        if (kind == KIND_EVENT) {
            if (BriefingParse.inQuiet(now, Prefs.quiet(c))) return
            val title = eventTitle?.trim().orEmpty().ifBlank { "Событие" }
            val minutes = ((eventAt - now) / 60_000L).toInt().coerceAtLeast(1)
            val text = "Сэр, через ${CallMatch.plural(minutes, "минуту", "минуты", "минут")} — $title."
            Notify.briefing(c, "Джарвис · напоминание", text)
            if (Prefs.briefingVoice(c)) Speaker.once(c, text)
            scheduleAll(c)
            return
        }

        val text = try {
            scheduledText(c, kind)
        } catch (e: Exception) {
            "Не смог собрать доклад, сэр: ${e.message?.take(80)}"
        }
        val quiet = BriefingParse.inQuiet(now, Prefs.quiet(c))
        if (!quiet) {
            Notify.briefing(
                c,
                if (kind == KIND_EVENING) "Джарвис · вечерний доклад" else "Джарвис · утренний доклад",
                text
            )
            if (Prefs.briefingVoice(c)) Speaker.once(c, speakable(text))
        } else {
            // тихие часы: доклад ждёт в уведомлении, без голоса
            Notify.briefing(c, "Джарвис · доклад (тихие часы)", text)
        }
        Prefs.setLastBriefing(c, now)
        scheduleAll(c)
    }

    /** Озвучиваемая версия доклада: без длинных перечислений и без эмодзи. */
    fun speakable(text: String): String {
        val lines = text.split('\n').filter { it.isNotBlank() }
        return lines.joinToString(". ").replace(Regex("\\s+"), " ")
            .replace("..", ".").take(1100)
    }

    // ----------------------------------------------------------- расписание

    /** Ставит будильники утреннего и вечернего доклада и напоминания о событиях. */
    fun scheduleAll(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager? ?: return
        val now = System.currentTimeMillis()

        if (Prefs.briefingMorning(c)) {
            val at = nextClock(Prefs.briefingMorningTime(c), now)
            if (at != null) arm(am, REQ_MORNING, at, alarm(c, KIND_MORNING, null, 0))
        }
        if (Prefs.briefingEvening(c)) {
            val at = nextClock(Prefs.briefingEveningTime(c), now)
            if (at != null) arm(am, REQ_EVENING, at, alarm(c, KIND_EVENING, null, 0))
        }
        armEventReminders(c, am, now)
    }

    /** Напоминания за 15 минут до событий ближайших двух часов. */
    private fun armEventReminders(c: Context, am: AlarmManager, now: Long) {
        val armed = Prefs.armedEvents(c)
        val keep = LinkedHashSet<String>()
        if (!CalendarStore.canRead(c) || !Prefs.briefingCalendar(c)) {
            Prefs.setArmedEvents(c, emptySet())
            return
        }
        val events = CalendarStore.events(c, now, now + 2 * 3600_000L, 20) ?: return
        var index = 0
        for (e in events) {
            if (index >= 12) break
            val key = "${e.id}@${e.start}"
            val fireAt = e.start - 15 * 60_000L
            if (fireAt <= now + 30_000L) continue
            keep.add(key)
            if (armed.contains(key)) continue     // уже поставлен
            arm(am, REQ_EVENT + index, fireAt, alarm(c, KIND_EVENT, e.title, e.start))
            index++
        }
        Prefs.setArmedEvents(c, keep)
    }

    private fun alarm(c: Context, kind: String, title: String?, at: Long): PendingIntent =
        PendingIntent.getBroadcast(
            c,
            when (kind) {
                KIND_MORNING -> REQ_MORNING
                KIND_EVENING -> REQ_EVENING
                else -> REQ_EVENT + (title.hashCode() and 0x3F)
            },
            Intent(c, BriefingReceiver::class.java)
                .putExtra(BriefingReceiver.EXTRA_KIND, kind)
                .putExtra(BriefingReceiver.EXTRA_TITLE, title)
                .putExtra(BriefingReceiver.EXTRA_AT, at),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun arm(am: AlarmManager, req: Int, at: Long, pi: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: Exception) {
            try {
                am.set(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (e2: Exception) {
                // без будильников доклад останется доступен по голосовой команде
            }
        }
    }

    /** Ближайшее наступление «ЧЧ:ММ» после [now]. */
    fun nextClock(hhmm: String, now: Long): Long? {
        val minute = BriefingParse.minuteOfDay(hhmm) ?: return null
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minute / 60)
            set(Calendar.MINUTE, minute % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    // ------------------------------------------- события голосом: подтверждение

    fun pending(c: Context): Pending? {
        val raw = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(K_PENDING, null)
            ?: return null
        return try {
            val o = JSONObject(raw)
            Pending(
                o.optString("action"),
                o.optString("title"),
                o.optLong("start"),
                o.optLong("eventId"),
                o.optLong("oldStart")
            )
        } catch (e: Exception) {
            null
        }
    }

    fun stage(c: Context, p: Pending) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(
                K_PENDING,
                JSONObject()
                    .put("action", p.action)
                    .put("title", p.title)
                    .put("start", p.start)
                    .put("eventId", p.eventId)
                    .put("oldStart", p.oldStart)
                    .toString()
            )
            .apply()
    }

    fun clearPending(c: Context) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(K_PENDING).apply()
    }

    /** Что именно будет сделано — для вопроса «подтверждаете?». */
    fun describePending(c: Context, p: Pending): String = when (p.action) {
        "delete" -> "Удалить событие «${p.title}» (${whenText(p.oldStart)})?"
        "move" -> "Перенести «${p.title}» с ${whenText(p.oldStart)} на ${whenText(p.start)}?"
        else -> "Добавить «${p.title}» на ${whenText(p.start)}?"
    }

    /** Применяет отложенное действие. Возвращает текст ответа. */
    fun confirmPending(c: Context): String {
        val p = pending(c) ?: return "Нечего подтверждать, сэр."
        clearPending(c)
        if (!CalendarStore.canWrite(c)) return CalendarStore.requestPermissions(c)
        return when (p.action) {
            "delete" -> if (CalendarStore.delete(c, p.eventId)) {
                "Удалил событие «${p.title}» из календаря, сэр."
            } else {
                "Не смог удалить событие — календарь не дал доступа, сэр."
            }
            "move" -> if (CalendarStore.move(c, p.eventId, p.start)) {
                scheduleAll(c)
                "Готово, сэр: «${p.title}» перенесено на ${whenText(p.start)}."
            } else {
                "Не смог перенести событие, сэр: календарь не принял изменение."
            }
            "add" -> {
                val id = CalendarStore.insert(c, p.title, p.start, 60)
                if (id != null) {
                    scheduleAll(c)
                    "Добавил в календарь: «${p.title}», ${whenText(p.start)}."
                } else {
                    "Не смог создать событие, сэр. Проверьте, что календарь доступен для записи."
                }
            }
            else -> "Не понял, что подтверждать, сэр."
        }
    }

    fun whenText(millis: Long): String =
        "${CalendarStore.relativeDay(millis)} в ${CalendarStore.timeText(millis)}"

    // -------------------------------------------------— голосовые действия

    /**
     * «добавь встречу с врачом завтра в 15:00» — создаёт событие сразу,
     * а если время не названо, спрашивает его и ждёт ответа.
     */
    fun addByVoice(c: Context, parsed: Any): String {
        if (!CalendarStore.canRead(c) || !CalendarStore.canWrite(c)) {
            return CalendarStore.requestPermissions(c)
        }
        return when (parsed) {
            is BriefingParse.DraftEvent -> {
                stage(c, Pending("add", parsed.title, 0L, 0L, 0L))
                "На какое время поставить «${parsed.title}», сэр?"
            }
            is BriefingParse.NewEvent -> {
                val id = CalendarStore.insert(c, parsed.title, parsed.startMillis, parsed.durationMin)
                if (id == null) {
                    "Не смог создать событие, сэр: календарь не принял запись."
                } else {
                    scheduleAll(c)
                    "Добавил в календарь: «${parsed.title}», ${whenText(parsed.startMillis)}."
                }
            }
            else -> "Не разобрал событие, сэр."
        }
    }

    /** «перенеси встречу с врачом на 18:00» — спрашивает подтверждение. */
    fun moveByVoice(c: Context, move: BriefingParse.MoveEvent): String {
        if (!CalendarStore.canRead(c)) return CalendarStore.requestPermissions(c)
        val event = CalendarStore.find(c, move.query)
            ?: return "Не нашёл в календаре событие «${move.query}», сэр."
        val p = Pending("move", event.title, move.startMillis, event.id, event.start)
        stage(c, p)
        return describePending(c, p) + " Скажите «подтверждаю»."
    }

    /** «удали событие …» — спрашивает подтверждение. */
    fun deleteByVoice(c: Context, query: String): String {
        if (!CalendarStore.canRead(c)) return CalendarStore.requestPermissions(c)
        val event = CalendarStore.find(c, query)
            ?: return "Не нашёл в календаре событие «$query», сэр."
        val p = Pending("delete", event.title, 0L, event.id, event.start)
        stage(c, p)
        return describePending(c, p) + " Скажите «подтверждаю»."
    }

    /** Пользователь назвал время для отложенного события без времени. */
    fun setPendingTime(c: Context, start: Long): String {
        val p = pending(c) ?: return "Я ничего не планировал, сэр."
        if (p.action != "add") return "Жду подтверждения другого действия, сэр."
        val updated = p.copy(start = start)
        stage(c, updated)
        return describePending(c, updated) + " Скажите «подтверждаю»."
    }

    /** Что голосом можно сделать с календарём — подсказка. */
    fun help(): String = """
        Секретарь и планы:
        • «что сегодня по плану», «какие у меня дела», «что у меня завтра», «что запланировано на неделю»
        • «добавь встречу с Иваном завтра в 15:30»
        • «перенеси встречу с Иваном на 18:00» — спрошу подтверждение
        • «удали событие встреча с Иваном» — спрошу подтверждение
        • «утренний доклад», «вечерний доклад» — прочитать сейчас
        • «тихие часы с 23 до 7» — чтобы доклад не будил
    """.trimIndent()

}
