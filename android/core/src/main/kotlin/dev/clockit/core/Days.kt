package dev.clockit.core

import java.time.LocalDate
import java.time.ZoneId

/** One usage event, already freed from Android types. */
data class UsageEvent(val at: Long, val type: Type, val pkg: String? = null) {
    enum class Type { APP_FRONT, APP_BACK, SCREEN_ON, SCREEN_OFF, UNLOCK, LOCK, SHUTDOWN, STARTUP }
}

object Days {
    /** Unlock to lock. Closes intervals at shutdown, and at screen off when no lock event follows. */
    fun activity(events: List<UsageEvent>, now: Long): List<Interval> = TODO()

    /**
     * Facts for [date] (docs/PROTOCOL.md, Day facts). [events] should reach from a day before to 04:00 the day after.
     * [ignored] are packages that don't count: ClockIt, launchers, the system UI.
     */
    fun facts(date: LocalDate, zone: ZoneId, events: List<UsageEvent>, now: Long, ignored: Set<String>, label: (String) -> String): DayFacts = TODO()
}

/** Screen time over a period, ready to draw. */
enum class Period { TODAY, WEEK, MONTH, M3, M6, Y1 }

data class Usage(
    val from: LocalDate,
    val to: LocalDate,
    /** Today's total for TODAY, the average over days that have data for the rest. */
    val headlineMs: Long,
    val totalMs: Long,
    /** Percent over (+) or under (-) the comparison: the daily average of the 28 days before for TODAY, the period before for the rest. Null without enough data. */
    val changePercent: Int?,
    val unlocksPerDay: Int,
    val apps: List<App>,
    val bars: List<Bar>,
    /** Averages for MONTH and longer. Minutes after 04:00, so that 00:09 sorts after 23:58. */
    val averageFirstUnlock: String?,
    val averageLastLock: String?,
) {
    data class App(val pkg: String, val name: String, val ms: Long)
    /** [label] null means draw none. [from] and [to] tell which days it stands for. */
    data class Bar(val label: String?, val ms: Long, val current: Boolean, val from: LocalDate, val to: LocalDate)
}

object Stats {
    /** Weeks start on Monday. TODAY has 24 bars (hours), WEEK 7, MONTH one per day, M3 weeks, M6 and Y1 months. */
    fun usage(period: Period, today: LocalDate, days: Map<LocalDate, DayFacts>, pkg: String? = null): Usage = TODO()

    fun routine(range: Range, date: LocalDate, today: LocalDate, routines: Map<LocalDate, Routine>, days: Map<LocalDate, DayFacts>): RoutineStats = TODO()
}

enum class Range { WEEK, MONTH, YEAR }

/** The Statistics screen. All "a day" numbers are averages over sorted days. Minutes unless named otherwise. */
data class RoutineStats(
    val from: LocalDate,
    val to: LocalDate,
    val sortedDays: Int,
    val split: Split,
    /** Difference to the period before, null without data there. */
    val splitChange: Split?,
    /** One per day (WEEK), week (MONTH) or month (YEAR). */
    val bars: List<Bar>,
    val focus: Int, val focusChangePercent: Int?,
    val phone: Int, val phoneChangePercent: Int?,
    val active: Int, val activeChangePercent: Int?,
    val unlocks: Int, val unlocksChange: Int?,
    val planned: Int, val happened: Int,
    /** Average phone minutes a day for this and the three periods before, oldest first. */
    val phoneTrend: List<Trend>,
    val streaks: List<Streak>,
    val topApps: List<TopApp>,
) {
    data class Bar(val label: String, val split: Split, val current: Boolean)
    data class Trend(val from: LocalDate, val to: LocalDate, val minutes: Int)
    /** [last] are the seven days up to the end of the period, oldest first. */
    data class Streak(val name: String, val days: Int, val last: List<Boolean>)
    data class TopApp(val name: String, val minutes: Int, val wasted: Int)
}
