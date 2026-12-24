package dev.clockit.app.alarm

import dev.clockit.core.Settings
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** What the phone does at a set time besides the rules. */
object Chores {
    /** 23:59: saves the day and shows the summary. */
    const val SUMMARY = "summary"
    /** 04:05: the day before is over in both senses. */
    const val DAY_END = "day_end"
    /** Reads the calendar for tomorrow's event rules. */
    const val CALENDAR = "calendar"
    /** Sunday evening. */
    const val WEEKLY = "weekly"
    val ALL = listOf(SUMMARY, DAY_END, CALENDAR, WEEKLY)

    fun times(now: Long, zone: ZoneId, settings: Settings): Map<String, Long> = buildMap {
        put(SUMMARY, next(now, zone, LocalTime.of(23, 59)))
        put(DAY_END, next(now, zone, LocalTime.of(4, 5)))
        settings.calendarCheck?.let { put(CALENDAR, next(now, zone, LocalTime.parse(it))) }
        if (settings.weeklyReport) put(WEEKLY, next(now, zone, LocalTime.of(19, 0), DayOfWeek.SUNDAY))
    }

    private fun next(now: Long, zone: ZoneId, time: LocalTime, day: DayOfWeek? = null): Long {
        var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        while (true) {
            val at = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
            if (at > now && (day == null || date.dayOfWeek == day)) return at
            date = date.plusDays(1)
        }
    }
}
