package dev.clockit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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
    /** [ms] is a daily average when the bar stands for more than a day. [label] null means draw none. [from] and [to] tell which days it stands for. */
    data class Bar(val label: String?, val ms: Long, val current: Boolean, val from: LocalDate, val to: LocalDate)
}

object Stats {
    /**
     * Weeks start on Monday. TODAY has 24 bars (hours), WEEK 7, MONTH one per day, M3 weeks, M6 and Y1 months.
     * All of them end with the current day, week or month. M3 is 13 whole weeks.
     */
    fun usage(
        period: Period, today: LocalDate, days: Map<LocalDate, DayFacts>, pkg: String? = null,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Usage {
        val monday = monday(today)
        val month = today.withDayOfMonth(1)
        val span = when (period) {
            Period.TODAY -> Span(today, today)
            Period.WEEK -> Span(monday, monday.plusDays(6))
            Period.MONTH -> months(month, 1)
            Period.M3 -> Span(monday.minusWeeks(12), monday.plusDays(6))
            Period.M6 -> months(month.minusMonths(5), 6)
            Period.Y1 -> months(month.minusMonths(11), 12)
        }
        val before = when (period) {
            Period.TODAY -> Span(today.minusDays(28), today.minusDays(1))
            Period.WEEK -> Span(monday.minusWeeks(1), monday.minusDays(1))
            Period.MONTH -> months(month.minusMonths(1), 1)
            Period.M3 -> Span(span.from.minusWeeks(13), span.from.minusDays(1))
            Period.M6 -> months(month.minusMonths(11), 6)
            Period.Y1 -> months(month.minusMonths(23), 12)
        }
        val enough = when (period) {
            Period.TODAY, Period.WEEK -> 3
            Period.MONTH -> 7
            Period.M3 -> 14
            Period.M6, Period.Y1 -> 28
        }
        val past = days.filterKeys { it <= today }
        val here = past.filterKeys { it in span }
        val there = past.filterKeys { it in before }
        val ms = { facts: DayFacts -> if (pkg == null) facts.screenMs else facts.apps.firstOrNull { it.pkg == pkg }?.ms ?: 0 }
        val average = here.values.averageOf { ms(it).toDouble() }

        val bars = when (period) {
            Period.TODAY -> {
                val facts = here[today]
                val hours = if (pkg == null) facts?.hoursMs else facts?.apps?.firstOrNull { it.pkg == pkg }?.hoursMs
                (0..23).map { Usage.Bar(if (it % 6 == 0 || it == 23) it.toString().padStart(2, '0') else null, hours?.getOrNull(it) ?: 0, false, today, today) }
            }
            else -> {
                val spans = when (period) {
                    Period.WEEK, Period.MONTH -> span.days().map { Span(it, it) }
                    Period.M3 -> (0L..12L).map { Span(span.from.plusWeeks(it), span.from.plusWeeks(it).plusDays(6)) }
                    else -> span.months()
                }
                val labels = labels(period, spans)
                spans.mapIndexed { i, it ->
                    val value = here.filterKeys { day -> day in it }.values.averageOf { facts -> ms(facts).toDouble() }
                    Usage.Bar(labels[i], (value ?: 0.0).roundToLong(), today in it, it.from, it.to)
                }
            }
        }
        val long = period != Period.TODAY && period != Period.WEEK
        return Usage(
            from = span.from,
            to = span.to,
            headlineMs = (average ?: 0.0).roundToLong(),
            totalMs = here.values.sumOf(ms),
            changePercent = if (there.size < enough) null else percent(average, there.values.averageOf { ms(it).toDouble() }),
            unlocksPerDay = here.values.averageOf { it.unlocks.toDouble() }.rounded(),
            apps = apps(here, pkg),
            bars = bars,
            averageFirstUnlock = if (long) averageClock(here.values.mapNotNull { it.firstUnlock }, zone) else null,
            averageLastLock = if (long) averageClock(here.values.mapNotNull { it.lastLock }, zone) else null,
        )
    }

    private fun labels(period: Period, spans: List<Span>): List<String?> = when (period) {
        Period.TODAY -> spans.map { null }
        Period.WEEK -> spans.map { Words.weekday(it.from) }
        Period.MONTH -> spans.map { if (it.from.dayOfMonth % 7 == 1) "${it.from.dayOfMonth}" else null }
        // A week belongs to the month its Wednesday is in
        Period.M3 -> spans.map { Words.month(it.from.plusDays(2)) }.let { names ->
            names.mapIndexed { i, name ->
                when {
                    i > 0 && name == names[i - 1] -> null
                    i == 0 && name != names[1] -> null // no room for two labels side by side
                    else -> name
                }
            }
        }
        Period.M6 -> spans.map { Words.month(it.from) }
        Period.Y1 -> spans.map { Words.month(it.from).take(1) }
    }

    /** Most used first, and what is only known as "other" last. */
    private fun apps(days: Map<LocalDate, DayFacts>, only: String?): List<Usage.App> =
        days.toSortedMap().values.flatMap { it.apps }.filter { only == null || it.pkg == only }.groupBy { it.pkg }
            .map { (pkg, list) -> Usage.App(pkg, list.last().name, list.sumOf { it.ms }) }
            .sortedWith(compareBy<Usage.App> { it.pkg == "other" }.thenByDescending { it.ms }.thenBy { it.name })

    private const val EARLY = 4 * 60

    /** Counted from 04:00, so that the middle of 23:50 and 00:10 is midnight and not noon. */
    private fun averageClock(times: List<Long>, zone: ZoneId): String? {
        val average = times.averageOf { at ->
            Instant.ofEpochMilli(at).atZone(zone).let { Math.floorMod(it.hour * 60 + it.minute - EARLY, 24 * 60).toDouble() }
        } ?: return null
        val minutes = (average.roundToInt() + EARLY) % (24 * 60)
        return "${(minutes / 60).toString().padStart(2, '0')}:${(minutes % 60).toString().padStart(2, '0')}"
    }

    /** [apps] are the owner's choices, see [Totals]. */
    fun routine(
        range: Range, date: LocalDate, today: LocalDate, routines: Map<LocalDate, Routine>, days: Map<LocalDate, DayFacts>,
        apps: Map<String, Category> = emptyMap(),
    ): RoutineStats {
        val span = span(range, date)
        val totals = HashMap<LocalDate, Totals.Ms>()
        fun measured(span: Span) = Measured(span, today, routines, days) { day -> totals.getOrPut(day) { Totals.dayMs(days[day], routines[day], apps) } }
        val here = measured(span)
        val before = measured(back(range, span, 1))
        val end = minOf(span.to, today)

        val bars = when (range) {
            Range.WEEK -> span.days().map { it.dayOfWeek.name.take(1) to Span(it, it) }
            Range.MONTH -> span.weeks().map { "${it.from.dayOfMonth}" to it }
            Range.YEAR -> span.months().map { Words.month(it.from).take(1) to it }
        }.map { (label, part) -> measured(part).let { RoutineStats.Bar(label, it.split, today in part, it.depends.rounded()) } }

        val split = here.split
        val plans = here.routines.flatMap { it.blocks }.mapNotNull { it.plan }
        return RoutineStats(
            from = span.from,
            to = span.to,
            sortedDays = here.routines.size,
            split = split,
            splitChange = if (here.dates.isEmpty() || before.dates.isEmpty()) null else before.split.let {
                Split(split.productive - it.productive, split.personal - it.personal, split.wasted - it.wasted)
            },
            bars = bars,
            focus = here.focus.rounded(), focusChangePercent = percent(here.focus, before.focus),
            phone = here.phone.rounded(), phoneChangePercent = percent(here.phone, before.phone),
            active = here.active.rounded(), activeChangePercent = percent(here.active, before.active),
            unlocks = here.unlocks.rounded(),
            unlocksChange = if (here.unlocks == null || before.unlocks == null) null else here.unlocks.rounded() - before.unlocks.rounded(),
            planned = plans.size,
            happened = plans.count { it.result != Routine.Result.MISSED },
            phoneTrend = (3 downTo 0).map { back(range, span, it) }.map { part ->
                measured(part).let { RoutineStats.Trend(part.from, part.to, it.phone.rounded(), it.sums.phone) }
            },
            streaks = streaks(span, end, today, routines, days),
            topApps = topApps(here, apps),
            depends = here.depends.rounded(),
            measuredDays = here.dates.size,
            sums = here.sums,
        )
    }

    /**
     * The days of a stretch that have any data. What time counts as is averaged over all of them, phone use and unlocks
     * over those the phone measured, active time over the sorted ones. Averages are null when there is nothing to average.
     */
    private class Measured(
        span: Span, today: LocalDate, routines: Map<LocalDate, Routine>, days: Map<LocalDate, DayFacts>, total: (LocalDate) -> Totals.Ms,
    ) {
        val dates = (routines.keys + days.keys).filter { it in span && it <= today }.sorted()
        val routines = dates.mapNotNull(routines::get)
        val facts = dates.mapNotNull(days::get)
        private val totals by lazy { dates.map(total) }
        val focus by lazy { totals.averageOf { it.productive.inMinutes() } }
        val depends by lazy { totals.averageOf { it.depends.inMinutes() } }
        val split by lazy { Split(focus.rounded(), totals.averageOf { it.personal.inMinutes() }.rounded(), totals.averageOf { it.wasted.inMinutes() }.rounded()) }
        val phone = facts.averageOf { it.screenMs.inMinutes() }
        val unlocks = facts.averageOf { it.unlocks.toDouble() }
        val active = this.routines.averageOf { it.activeMs().inMinutes() }

        /** The whole of the stretch, where the numbers above are an average day. */
        val sums by lazy {
            fun minutes(ms: Long) = ms.inMinutes().roundToInt()
            RoutineStats.Sums(
                split = Split(minutes(totals.sumOf { it.productive }), minutes(totals.sumOf { it.personal }), minutes(totals.sumOf { it.wasted })),
                depends = minutes(totals.sumOf { it.depends }),
                phone = minutes(facts.sumOf { it.screenMs }),
                active = minutes(this.routines.sumOf { it.activeMs() }),
                unlocks = facts.sumOf { it.unlocks },
            )
        }
    }

    private fun Routine.activeMs() = blocks.filter { it.kind == BlockKind.BODY && it.plan?.result != Routine.Result.MISSED }.sumOf { it.to - it.from }

    private const val FIRST_30 = "No phone in the first 30 min"

    private fun streaks(span: Span, end: LocalDate, today: LocalDate, routines: Map<LocalDate, Routine>, days: Map<LocalDate, DayFacts>): List<RoutineStats.Streak> {
        val last = (6L downTo 0L).map { end.minusDays(it) }
        fun streak(name: String, hits: Set<LocalDate>): RoutineStats.Streak {
            val latest = last.lastOrNull { it in hits }
            val run = if (latest == null) 0 else generateSequence(latest) { it.minusDays(1) }.takeWhile { it in hits }.count()
            return RoutineStats.Streak(name, run, last.map { it in hits })
        }

        val habits = LinkedHashMap<String, Pair<String, MutableSet<LocalDate>>>()
        for ((date, routine) in routines.toSortedMap()) {
            if (date > end || date > today) continue
            for (block in routine.blocks) {
                val name = block.habit?.trim()?.ifEmpty { null } ?: continue
                if (block.plan?.result == Routine.Result.MISSED) continue
                val key = name.lowercase()
                // The latest spelling is shown
                habits[key] = name to (habits[key]?.second ?: HashSet()).apply { add(date) }
            }
        }
        val quiet = days.filter { (date, facts) -> date <= end && facts.firstUnlock != null && facts.first30MinMs < 2 * MINUTE }.keys
        return habits.values.filter { (_, dates) -> dates.any { it in span || it in last } }
            .map { (name, dates) -> streak(name, dates) }
            .sortedByDescending { it.days } +
            if (last.any { it in days }) listOf(streak(FIRST_30, quiet)) else emptyList()
    }

    /** Minutes are the phone's own. What of an app that depends was wasted is what the agent said, not where the owner corrected it. */
    private fun topApps(measured: Measured, choices: Map<String, Category>): List<RoutineStats.TopApp> {
        val judged = measured.routines.flatMap { it.blocks }.filter { it.by == Routine.By.AGENT }.flatMap { it.apps }
            .groupBy { it.name }.mapValues { (_, list) -> list.sumOf { it.wasted } * MINUTE }
        val count = measured.facts.size
        return measured.facts.flatMap { it.apps }.filter { it.pkg != "other" }.groupBy { it.pkg }.map { (pkg, list) ->
            val ms = list.sumOf { it.ms }
            val name = list.last().name
            val category = Totals.category(pkg, choices)
            val wasted = when (category) {
                Category.WASTED -> ms
                Category.PRODUCTIVE, Category.PERSONAL -> 0
                null -> minOf(judged[name] ?: 0, ms)
            }
            RoutineStats.TopApp(
                name, (ms.inMinutes() / count).roundToInt(), (wasted.inMinutes() / count).roundToInt(), category,
                total = ms.inMinutes().roundToInt(), totalWasted = wasted.inMinutes().roundToInt(),
            )
        }.filter { it.minutes > 0 }.sortedByDescending { it.total }.take(4)
    }

    // Calendar

    private class Span(val from: LocalDate, val to: LocalDate) {
        operator fun contains(day: LocalDate) = day in from..to
        fun days(): List<LocalDate> = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.toList()
        /** Calendar weeks, cut off at both ends. */
        fun weeks(): List<Span> = days().groupBy(::monday).values.map { Span(it.first(), it.last()) }
        fun months(): List<Span> = generateSequence(from) { it.plusMonths(1) }.takeWhile { it <= to }.map { months(it, 1) }.toList()
    }

    private fun monday(day: LocalDate): LocalDate = day.minusDays(day.dayOfWeek.value - 1L)
    private fun months(first: LocalDate, count: Long) = Span(first, first.plusMonths(count).minusDays(1))

    private fun span(range: Range, date: LocalDate): Span = when (range) {
        Range.WEEK -> monday(date).let { Span(it, it.plusDays(6)) }
        Range.MONTH -> months(date.withDayOfMonth(1), 1)
        Range.YEAR -> months(date.withDayOfYear(1), 12)
    }

    private fun back(range: Range, span: Span, times: Int): Span = when (range) {
        Range.WEEK -> span(range, span.from.minusWeeks(times.toLong()))
        Range.MONTH -> span(range, span.from.minusMonths(times.toLong()))
        Range.YEAR -> span(range, span.from.minusYears(times.toLong()))
    }

    // Numbers

    private fun <T> Collection<T>.averageOf(value: (T) -> Double): Double? = if (isEmpty()) null else sumOf(value) / size
    private fun Long.inMinutes(): Double = this / MINUTE.toDouble()
    private fun Double?.rounded(): Int = (this ?: 0.0).roundToInt()

    /** How far [value] is over (+) or under (-) [usual]. */
    private fun percent(value: Double?, usual: Double?): Int? =
        if (value == null || usual == null || usual <= 0.0) null else ((value - usual) / usual * 100).roundToInt()
}

enum class Range { WEEK, MONTH, YEAR }

/**
 * The Statistics screen. All "a day" numbers are averages over days with data, sorted or not. [sums] and the other
 * totals are the same things added up. Minutes unless named otherwise.
 */
data class RoutineStats(
    val from: LocalDate,
    val to: LocalDate,
    val sortedDays: Int,
    val split: Split,
    /** Difference to the period before, null without data there. */
    val splitChange: Split?,
    /** One per day (WEEK), week (MONTH, labelled with the day it begins on) or month (YEAR). A daily average each. */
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
    /** What neither a choice nor the agent has decided, on average a day. */
    val depends: Int = 0,
    /** Days with any data, which the averages are over. */
    val measuredDays: Int = 0,
    val sums: Sums = Sums(),
) {
    data class Sums(val split: Split = Split(), val depends: Int = 0, val phone: Int = 0, val active: Int = 0, val unlocks: Int = 0)
    data class Bar(val label: String, val split: Split, val current: Boolean, val depends: Int = 0)
    data class Trend(val from: LocalDate, val to: LocalDate, val minutes: Int, val total: Int = 0)
    /** [days] is the length of the latest run that reaches into [last]: the seven days up to the end of the period or today, oldest first. */
    data class Streak(val name: String, val days: Int, val last: List<Boolean>)
    data class TopApp(val name: String, val minutes: Int, val wasted: Int, val category: Category? = null, val total: Int = 0, val totalWasted: Int = 0)
}
