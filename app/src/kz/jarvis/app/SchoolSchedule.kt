package kz.jarvis.app

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Deterministic schedule checks; all schedule decisions use the configured zone, never device defaults. */
object SchoolSchedule {
    const val DEFAULT_ZONE = "Asia/Almaty"
    const val DEFAULT_START_MINUTES = 8 * 60
    const val DEFAULT_END_MINUTES = 14 * 60

    fun isActive(
        instant: Instant,
        zoneId: String = DEFAULT_ZONE,
        startMinutes: Int = DEFAULT_START_MINUTES,
        endMinutes: Int = DEFAULT_END_MINUTES
    ): Boolean {
        if (startMinutes !in 0..1439 || endMinutes !in 1..1440 || startMinutes >= endMinutes) return false
        val local = ZonedDateTime.ofInstant(instant, ZoneId.of(zoneId))
        val minuteOfDay = local.hour * 60 + local.minute
        return local.dayOfWeek in WEEKDAYS && minuteOfDay >= startMinutes && minuteOfDay < endMinutes
    }

    fun formatTime(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

    fun parseTime(value: String, fallback: Int): Int = runCatching {
        val time = LocalTime.parse(value)
        time.hour * 60 + time.minute
    }.getOrDefault(fallback)

    private val WEEKDAYS = setOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY
    )
}
