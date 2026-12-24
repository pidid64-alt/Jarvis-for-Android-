package kz.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Работа с настоящим календарём Android через CalendarContract:
 * чтение событий (включая Google-календарь, если он синхронизирован),
 * создание, перенос и удаление — только по действию пользователя.
 *
 * Ничего не выдумывает: если событий нет или нет разрешения, так и говорит.
 */
object CalendarStore {

    data class Event(
        val id: Long,
        val instanceId: Long,
        val title: String,
        val start: Long,
        val end: Long,
        val allDay: Boolean,
        val location: String = "",
        val calendar: String = ""
    ) {
        val minutes: Int get() = ((end - start) / 60_000L).toInt().coerceAtLeast(0)
    }

    data class CalendarInfo(val id: Long, val name: String, val account: String, val primary: Boolean)

    // ------------------------------------------------------------ разрешения

    fun canRead(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun canWrite(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Просим оба разрешения (только из Activity). Возвращает текст для ответа. */
    fun requestPermissions(c: Context): String = if (c is Activity) {
        c.requestPermissions(
            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 51
        )
        "Нужен доступ к календарю, сэр. Подтвердите запрос и повторите команду."
    } else {
        "Нужен доступ к календарю, сэр. Откройте приложение и выдайте разрешение."
    }

    // ---------------------------------------------------------------- чтение

    /** События за промежуток [from, to). */
    fun events(c: Context, from: Long, to: Long, limit: Int = 60): List<Event>? {
        if (!canRead(c)) return null
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances._ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME
        )
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, from)
        ContentUris.appendId(builder, to)

        val out = ArrayList<Event>()
        val cur = try {
            c.contentResolver.query(
                builder.build(), projection, null, null,
                CalendarContract.Instances.BEGIN + " ASC"
            )
        } catch (e: Exception) {
            null
        } ?: return null
        cur.use { cursor ->
            while (cursor.moveToNext() && out.size < limit) {
                val title = cursor.getString(2)?.trim().orEmpty().ifBlank { "Без названия" }
                val begin = cursor.getLong(3)
                val end = cursor.getLong(4).let { if (it <= begin) begin + 30 * 60_000L else it }
                out.add(
                    Event(
                        id = cursor.getLong(0),
                        instanceId = cursor.getLong(1),
                        title = title,
                        start = begin,
                        end = end,
                        allDay = cursor.getInt(5) == 1,
                        location = cursor.getString(6).orEmpty(),
                        calendar = cursor.getString(7).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun calendars(c: Context): List<CalendarInfo> {
        if (!canRead(c)) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY
        )
        val out = ArrayList<CalendarInfo>()
        val cur = try {
            c.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, projection, null, null, null
            )
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        cur.use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    CalendarInfo(
                        id = cursor.getLong(0),
                        name = cursor.getString(1).orEmpty(),
                        account = cursor.getString(2).orEmpty(),
                        primary = !cursor.isNull(3) && cursor.getInt(3) == 1
                    )
                )
            }
        }
        return out
    }

    /** Календарь, в который пишем по умолчанию: выбранный в настройках → основной → первый. */
    fun writeCalendarId(c: Context): Long? {
        val chosen = Prefs.calendarId(c)
        val list = calendars(c)
        if (chosen != 0L && list.any { it.id == chosen }) return chosen
        return list.firstOrNull { it.primary }?.id ?: list.firstOrNull()?.id
    }

    // --------------------------------------------------------------- запись

    /** Создаёт событие. Возвращает id события или null. */
    fun insert(c: Context, title: String, start: Long, durationMin: Int): Long? {
        if (!canWrite(c)) return null
        val calId = writeCalendarId(c) ?: return null
        val end = start + durationMin.coerceIn(5, 24 * 60) * 60_000L
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title.take(200))
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.HAS_ALARM, 1)
        }
        val uri = try {
            c.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        } catch (e: Exception) {
            null
        } ?: return null
        val id = uri.lastPathSegment?.toLongOrNull()
        // напоминание за 10 минут — системный будильник календаря
        if (id != null) {
            try {
                c.contentResolver.insert(
                    CalendarContract.Reminders.CONTENT_URI,
                    ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, id)
                        put(CalendarContract.Reminders.MINUTES, 10)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    }
                )
            } catch (e: Exception) {
                // календарь может не поддерживать напоминания — событие всё равно создано
            }
        }
        return id
    }

    /** Перенос события на новое время (длительность сохраняется). */
    fun move(c: Context, eventId: Long, newStart: Long): Boolean {
        if (!canWrite(c)) return false
        val old = try {
            c.contentResolver.query(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                arrayOf(CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND),
                null, null, null
            )?.use { cur -> if (cur.moveToFirst()) cur.getLong(0) to cur.getLong(1) else null }
        } catch (e: Exception) {
            null
        }
        val duration = if (old != null && old.second > old.first) old.second - old.first else 60 * 60_000L
        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, newStart)
            put(CalendarContract.Events.DTEND, newStart + duration)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        return try {
            c.contentResolver.update(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                values, null, null
            ) > 0
        } catch (e: Exception) {
            false
        }
    }

    /** Удаляет событие. */
    fun delete(c: Context, eventId: Long): Boolean {
        if (!canWrite(c)) return false
        return try {
            c.contentResolver.delete(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                null, null
            ) > 0
        } catch (e: Exception) {
            false
        }
    }

    /** Самый похожий по названию будущий/сегодняшний событие для «перенеси …». */
    fun find(c: Context, query: String, now: Long = System.currentTimeMillis()): Event? {
        val needle = query.lowercase(Locale.ROOT).trim()
        if (needle.length < 2) return null
        val from = now - 6 * 3600_000L
        val to = now + 31L * 24 * 3600_000L
        val list = events(c, from, to, 200) ?: return null
        val scored = list.mapNotNull { ev ->
            val title = ev.title.lowercase(Locale.ROOT)
            val score = when {
                title == needle -> 100
                title.contains(needle) -> 80
                needle.split(' ').filter { it.length >= 3 }.any { title.contains(it) } -> 50
                else -> 0
            }
            if (score > 0) ev to score else null
        }
        return scored.maxByOrNull { it.second }?.first
    }

    // ------------------------------------------------------------- формат

    fun timeText(millis: Long): String =
        java.text.SimpleDateFormat("HH:mm", Locale("ru")).format(java.util.Date(millis))

    fun dayText(millis: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = millis }
        val fmt = java.text.SimpleDateFormat("d MMMM", Locale("ru"))
        val week = java.text.SimpleDateFormat("EEEE", Locale("ru")).format(java.util.Date(millis))
        return "${fmt.format(cal.time)} (${week.lowercase(Locale("ru"))})"
    }

    /** «Сегодня», «Завтра» или «12 мая» — относительно [now]. */
    fun relativeDay(millis: Long, now: Long = System.currentTimeMillis()): String {
        val a = startOfDay(millis)
        val today = startOfDay(now)
        val diff = ((a - today) / 86_400_000L).toInt()
        return when (diff) {
            0 -> "сегодня"
            1 -> "завтра"
            2 -> "послезавтра"
            -1 -> "вчера"
            else -> dayText(millis)
        }
    }

    fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun endOfDay(millis: Long): Long = startOfDay(millis) + 86_400_000L
}
