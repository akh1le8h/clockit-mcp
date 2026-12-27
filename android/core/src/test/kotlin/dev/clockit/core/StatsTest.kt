package dev.clockit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StatsTest {
    /** The Sunday of the design. */
    private val today = day("2026-12-13")

    private fun facts(minutes: Int, unlocks: Int = 40, first: Long? = null, last: Long? = null, first30: Long = 0, vararg apps: Pair<String, Int>) = DayFacts(
        screenMs = minutes * MINUTE, unlocks = unlocks, firstUnlock = first, lastLock = last, first30MinMs = first30,
        hoursMs = List(24) { if (it == 21) minutes * MINUTE else 0 },
        apps = apps.map { (name, ms) -> DayFacts.AppDay(name.lowercase(), name, ms * MINUTE, hoursMs = List(24) { h -> if (h == 21) ms * MINUTE else 0 }) },
    )

    private fun days(from: String, to: String, facts: (LocalDate) -> DayFacts) =
        generateSequence(day(from)) { it.plusDays(1) }.takeWhile { it <= day(to) }.associateWith(facts)

    private fun usage(period: Period, days: Map<LocalDate, DayFacts>, pkg: String? = null, today: LocalDate = this.today) = Stats.usage(period, today, days, pkg, KOLKATA)

    @Test fun today() {
        val days = days("2026-11-15", "2026-12-12") { facts(307) } + (today to facts(252, 38, apps = arrayOf("WhatsApp" to 43, "YouTube" to 123)))
        val usage = usage(Period.TODAY, days)
        assertEquals("4h 12m", Words.short(usage.headlineMs))
        assertEquals("18% under average", -18, usage.changePercent)
        assertEquals(38, usage.unlocksPerDay)
        assertEquals(listOf("YouTube", "WhatsApp"), usage.apps.map { it.name })
        assertEquals(listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18", 23 to "23"), usage.bars.mapIndexedNotNull { i, bar -> bar.label?.let { i to it } })
        assertEquals(24, usage.bars.size)
        assertEquals(252 * MINUTE, usage.bars[21].ms)
        assertNull(usage.averageFirstUnlock)
    }

    @Test fun oneApp() {
        val days = days("2026-11-15", "2026-12-12") { facts(307, apps = arrayOf("YouTube" to 57)) } + (today to facts(252, apps = arrayOf("YouTube" to 123, "Chrome" to 26)))
        val usage = usage(Period.TODAY, days, "youtube")
        assertEquals("2h 03m", Words.short(usage.headlineMs))
        assertEquals("116% over average", 116, usage.changePercent)
        assertEquals(listOf("YouTube"), usage.apps.map { it.name })
        assertEquals(123 * MINUTE, usage.bars[21].ms)
        assertEquals("days without it count as nothing", 0L, usage(Period.WEEK, days, "chrome").bars[0].ms)
        assertEquals((26.0 / 7 * MINUTE).toLong(), usage(Period.WEEK, days, "chrome").headlineMs)
    }

    @Test fun notEnoughToCompare() {
        assertNull(usage(Period.TODAY, mapOf(today to facts(252))).changePercent)
        assertNull(usage(Period.TODAY, days("2026-12-11", "2026-12-13") { facts(252) }).changePercent)
        assertEquals(0, usage(Period.TODAY, days("2026-12-10", "2026-12-13") { facts(252) }).changePercent)
        assertNull("no division by zero", usage(Period.TODAY, days("2026-12-01", "2026-12-13") { facts(0) }).changePercent)
        for (period in Period.entries) {
            val empty = usage(period, emptyMap())
            assertEquals(0L, empty.headlineMs)
            assertNull(empty.changePercent)
            assertNull(empty.averageLastLock)
            assertTrue(empty.bars.isNotEmpty() && empty.bars.all { it.ms == 0L })
        }
    }

    @Test fun week() {
        val days = days("2026-11-30", "2026-12-06") { facts(309) } + days("2026-12-07", "2026-12-13") { facts(291 + it.dayOfMonth % 2, 41) }
        val usage = usage(Period.WEEK, days)
        assertEquals(day("2026-12-07") to day("2026-12-13"), usage.from to usage.to)
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), usage.bars.map { it.label })
        assertEquals(listOf(6), usage.bars.indices.filter { usage.bars[it].current })
        assertEquals("4h 52m", Words.short(usage.headlineMs))
        assertEquals(-6, usage.changePercent)
        assertEquals(41, usage.unlocksPerDay)
        val wednesday = usage(Period.WEEK, days, today = day("2026-12-09"))
        assertEquals("only days that have been", 3, wednesday.bars.count { it.ms > 0 })
        assertEquals(7, wednesday.bars.size)
    }

    @Test fun month() {
        val days = days("2026-11-01", "2026-11-30") { facts(307) } + days("2026-12-01", "2026-12-13") { facts(298, 43) }
        val usage = usage(Period.MONTH, days)
        assertEquals(31, usage.bars.size)
        assertEquals(listOf("1", "8", "15", "22", "29"), usage.bars.mapNotNull { it.label })
        assertEquals("4h 58m", Words.short(usage.headlineMs))
        assertEquals("64h 34m", Words.short(usage.totalMs))
        assertEquals(-3, usage.changePercent)
        assertEquals(28, usage(Period.MONTH, days, today = day("2027-02-10")).bars.size)
    }

    @Test fun threeMonths() {
        val days = days("2026-06-15", "2026-12-13") { if (it < day("2026-09-14")) facts(322) else facts(306, 45) }
        val usage = usage(Period.M3, days)
        assertEquals(day("2026-09-14") to day("2026-12-13"), usage.from to usage.to)
        assertEquals(13, usage.bars.size)
        assertEquals(listOf(0 to "Sep", 3 to "Oct", 7 to "Nov", 11 to "Dec"), usage.bars.mapIndexedNotNull { i, bar -> bar.label?.let { i to it } })
        assertEquals("464h", Words.short(usage.totalMs))
        assertEquals("a bar is a daily average", 306 * MINUTE, usage.bars[4].ms)
        assertEquals(-5, usage.changePercent)
    }

    @Test fun labelsNeverSitSideBySide() {
        for (offset in 0L..400) {
            val at = usage(Period.M3, emptyMap(), today = today.plusDays(offset)).bars.indices.filter { i -> usage(Period.M3, emptyMap(), today = today.plusDays(offset)).bars[i].label != null }
            assertTrue("$offset: $at", at.size in 3..4 && at.zipWithNext().all { (a, b) -> b - a >= 2 })
        }
    }

    @Test fun halfAYearAndAYear() {
        val days = days("2025-12-14", "2026-12-13") { facts(if (it.monthValue == 12) 300 else 330) }
        val half = usage(Period.M6, days)
        assertEquals(listOf("Jul", "Aug", "Sep", "Oct", "Nov", "Dec"), half.bars.map { it.label })
        assertEquals("a month that has just begun isn't small", 300 * MINUTE, half.bars[5].ms)
        assertEquals(listOf(5), half.bars.indices.filter { half.bars[it].current })
        assertEquals(day("2026-07-01") to day("2026-12-31"), half.from to half.to)
        val year = usage(Period.Y1, days)
        assertEquals("JFMAMJJASOND", year.bars.joinToString("") { it.label!! })
        assertEquals(12, year.bars.size)
        assertNull("only 365 days are kept", year.changePercent)
        assertEquals("FMAMJJASONDJ", usage(Period.Y1, days, today = day("2027-01-05")).bars.joinToString("") { it.label!! })
    }

    @Test fun averagesAroundMidnight() {
        val locks = listOf("2026-12-01T23:50", "2026-12-03T00:10", "2026-12-03T23:58", "2026-12-05T00:06")
        val days = locks.withIndex().associate { (i, lock) -> day("2026-12-01").plusDays(i.toLong()) to facts(100, first = at("2026-12-0${i + 1}T07:${20 + i * 10}"), last = at(lock)) }
        val usage = usage(Period.MONTH, days + (today to facts(100)))
        assertEquals("00:01", usage.averageLastLock)
        assertEquals("07:35", usage.averageFirstUnlock)
    }

    @Test fun otherComesLast() {
        val days = mapOf(today to facts(100, apps = arrayOf("other" to 50, "Maps" to 20, "Chrome" to 30)))
        assertEquals(listOf("Chrome", "Maps", "other"), usage(Period.WEEK, days).apps.map { it.name })
    }

    // Statistics

    private fun block(
        date: LocalDate, from: Int, minutes: Int, kind: BlockKind = BlockKind.WORK, habit: String? = null, plan: Routine.Result? = null,
        apps: List<Routine.App> = emptyList(),
    ) = startOf(date, KOLKATA).let { start ->
        Routine.Block("b$from", start + from * HOUR, start + from * HOUR + minutes * MINUTE, "Block", kind = kind, habit = habit, plan = plan?.let { Routine.Plan("Plan", it) }, apps = apps)
    }

    /** [split] is what the agent judged, in a block of its own. The server's totals are nonsense on purpose. */
    private fun routine(split: Split, vararg blocks: Routine.Block) =
        Routine(0, listOf(Routine.Block("split", 0, 24 * HOUR, "Judged", split = split)) + blocks, Split(777, 777, 777))
    private fun routines(from: String, to: String, routine: (LocalDate) -> Routine) =
        generateSequence(day(from)) { it.plusDays(1) }.takeWhile { it <= day(to) }.associateWith(routine)

    @Test fun statisticsOfAWeek() {
        val routines = routines("2026-11-30", "2026-12-06") { routine(Split(223, 184, 136), block(it, 18, 105, BlockKind.BODY)) } +
            routines("2026-12-07", "2026-12-13") { routine(Split(250, 192, 112), block(it, 18, 105, BlockKind.BODY)) }
        val days = days("2026-11-30", "2026-12-06") { facts(252, 71) } + days("2026-12-07", "2026-12-13") { facts(232, 62) }
        val stats = Stats.routine(Range.WEEK, day("2026-12-10"), today, routines, days)
        assertEquals(day("2026-12-07") to today, stats.from to stats.to)
        assertEquals(7, stats.sortedDays)
        assertEquals(Split(250, 192, 112), stats.split)
        assertEquals(Split(27, 8, -24), stats.splitChange)
        assertEquals("MTWTFSS", stats.bars.joinToString("") { it.label })
        assertEquals(listOf(6), stats.bars.indices.filter { stats.bars[it].current })
        assertEquals(listOf(250, 12, 232, -8, 105, 0, 62, -9), listOf(stats.focus, stats.focusChangePercent, stats.phone, stats.phoneChangePercent, stats.active, stats.activeChangePercent, stats.unlocks, stats.unlocksChange))
        assertEquals(listOf("2026-11-16", "2026-11-23", "2026-11-30", "2026-12-07"), stats.phoneTrend.map { it.from.toString() })
        assertEquals(listOf(0, 0, 252, 232), stats.phoneTrend.map { it.minutes })
        assertEquals("seven days of each", listOf(0, 0, 252 * 7, 232 * 7), stats.phoneTrend.map { it.total })
        assertEquals(232 * 7 to 62 * 7, stats.sums.phone to stats.sums.unlocks)
    }

    @Test fun sortedOrNotEveryDayWithDataCounts() {
        val routines = mapOf(day("2026-12-07") to routine(Split(300, 0, 0)), day("2026-12-09") to routine(Split(100, 0, 0)))
        val days = days("2026-12-07", "2026-12-10") { facts(if (it.dayOfMonth == 7) 100 else 200, apps = arrayOf("YouTube" to 40, "Docs" to 20, "Chrome" to 10)) }
        val apps = mapOf("youtube" to Category.WASTED, "docs" to Category.PRODUCTIVE)
        val stats = Stats.routine(Range.WEEK, today, today, routines, days, apps)
        assertEquals(2, stats.sortedDays)
        assertEquals(4, stats.measuredDays)
        assertEquals(Split(120, 0, 40), stats.split)
        assertEquals(120, stats.focus)
        assertEquals(10, stats.depends)
        assertEquals(175, stats.phone)
        assertEquals("added up over the four days", RoutineStats.Sums(Split(480, 0, 160), 40, 700, 0, stats.sums.unlocks), stats.sums)
        assertEquals(listOf(320, 20, 120, 20, 0, 0, 0), stats.bars.map { it.split.productive })
        assertEquals(listOf(10, 10, 10, 10, 0, 0, 0), stats.bars.map { it.depends })
        assertNull(stats.splitChange)
        assertNull(stats.focusChangePercent)
        assertNull(stats.unlocksChange)
        val chosen = Stats.routine(Range.WEEK, today, today, routines, days, apps + ("docs" to Category.PERSONAL))
        assertEquals("a new choice counts for days gone by", Split(100, 20, 40), chosen.split)
        val none = Stats.routine(Range.WEEK, today, today, emptyMap(), emptyMap())
        assertEquals(0 to 0, none.sortedDays to none.measuredDays)
        assertEquals(Split(), none.split)
        assertEquals(emptyList<RoutineStats.Streak>(), none.streaks)
    }

    @Test fun aDayThePhoneDidNotMeasure() {
        val routines = mapOf(day("2026-12-07") to routine(Split(300, 0, 0), block(day("2026-12-07"), 8, 60, BlockKind.BODY)))
        val days = mapOf(day("2026-12-08") to facts(200, 40))
        val stats = Stats.routine(Range.WEEK, today, today, routines, days)
        assertEquals(2, stats.measuredDays)
        assertEquals(150, stats.focus)
        assertEquals("unknown isn't none", 200 to 40, stats.phone to stats.unlocks)
        assertEquals("only sorted days can say", 60, stats.active)
        assertEquals("tomorrow doesn't count", 1, Stats.routine(Range.WEEK, today, day("2026-12-07"), routines, days).measuredDays)
    }

    @Test fun secondsAddUpBeforeRounding() {
        val days = days("2026-12-07", "2026-12-13") { DayFacts(screenMs = 40 * SECOND, apps = listOf(DayFacts.AppDay("a", "A", 80 * SECOND))) }
        val stats = Stats.routine(Range.YEAR, today, today, emptyMap(), days, mapOf("a" to Category.WASTED))
        assertEquals("80 seconds a day is a minute, not two", 1, stats.split.wasted)
        assertEquals("40 seconds is one too", 1, stats.phone)
    }

    @Test fun plans() {
        val done = Routine.Result.DONE
        val routines = mapOf(today to routine(Split(), block(today, 8, 60, plan = done), block(today, 10, 60, plan = Routine.Result.MOVED), block(today, 12, 60, plan = Routine.Result.MISSED), block(today, 14, 60)))
        val stats = Stats.routine(Range.WEEK, today, today, routines, emptyMap())
        assertEquals(3 to 2, stats.planned to stats.happened)
        val gym = mapOf(today to routine(Split(), block(today, 8, 60, BlockKind.BODY, plan = Routine.Result.MISSED), block(today, 10, 30, BlockKind.BODY)))
        assertEquals("a missed gym isn't active time", 30, Stats.routine(Range.WEEK, today, today, gym, emptyMap()).active)
    }

    @Test fun streaksFromTheDesign() {
        // Gym Monday to Friday, after a longer run the week before; the built-in one on Wednesday, Saturday and Sunday
        val routines = routines("2026-12-07", "2026-12-13") { routine(Split(), block(it, 18, 60, habit = if (it.dayOfWeek.value <= 5) (if (it.dayOfMonth == 11) "Gym" else "gym ") else null)) }
        val days = days("2026-12-07", "2026-12-13") { facts(100, first = 1, first30 = if (it.dayOfWeek.value in listOf(3, 6, 7)) 2 * MINUTE - 1 else 2 * MINUTE) }
        val (gym, quiet) = Stats.routine(Range.WEEK, today, today, routines, days).streaks
        assertEquals("Gym", gym.name)
        assertEquals(5, gym.days)
        assertEquals(listOf(true, true, true, true, true, false, false), gym.last)
        assertEquals("No phone in the first 30 min", quiet.name)
        assertEquals(2, quiet.days)
        assertEquals(listOf(false, false, true, false, false, true, true), quiet.last)
    }

    @Test fun streaksGoBackBeyondThePeriod() {
        val routines = routines("2026-11-20", "2026-12-08") { routine(Split(), block(it, 18, 60, habit = "Gym")) }
        val stats = Stats.routine(Range.WEEK, today, day("2026-12-09"), routines, emptyMap())
        assertEquals("today isn't sorted yet", 19, stats.streaks.single().days)
        assertEquals(6, stats.streaks.single().last.count { it })
        assertEquals("too long ago", emptyList<RoutineStats.Streak>(), Stats.routine(Range.WEEK, day("2026-12-20"), day("2026-12-20"), routines, emptyMap()).streaks)
        val missed = routines + (day("2026-12-06") to routine(Split(), block(day("2026-12-06"), 18, 60, habit = "Gym", plan = Routine.Result.MISSED)))
        assertEquals(2, Stats.routine(Range.WEEK, today, day("2026-12-09"), missed, emptyMap()).streaks.single().days)
    }

    @Test fun topApps() {
        val monday = day("2026-12-07")
        val routines = mapOf(
            monday to routine(Split(), block(monday, 8, 60, apps = listOf(Routine.App("YouTube", 40, 40), Routine.App("Chrome", 10, 90), Routine.App("Docs", 5, 5)))),
            today to routine(Split(), block(today, 8, 60, apps = listOf(Routine.App("Maps", 30, 20))), block(today, 10, 60, apps = listOf(Routine.App("Maps", 30, 7))).copy(by = Routine.By.USER)),
        )
        val days = mapOf(
            monday to facts(200, apps = arrayOf("YouTube" to 100, "Chrome" to 20, "other" to 300, "Docs" to 40)),
            today to facts(200, apps = arrayOf("YouTube" to 80, "Maps" to 60, "C" to 2)),
        )
        fun top(vararg choices: Pair<String, Category>) = Stats.routine(Range.WEEK, today, today, routines, days, mapOf(*choices)).topApps
        // Two days measured, so a total is twice the average
        fun app(name: String, minutes: Int, wasted: Int, totalWasted: Int, category: Category? = null) =
            RoutineStats.TopApp(name, minutes, wasted, category, total = 2 * minutes, totalWasted = totalWasted)
        assertEquals(listOf(app("YouTube", 90, 20, 40), app("Maps", 30, 10, 20), app("Docs", 20, 3, 5), app("Chrome", 10, 10, 20)), top())
        assertEquals(
            listOf(
                app("YouTube", 90, 90, 180, Category.WASTED), app("Maps", 30, 0, 0, Category.PERSONAL),
                app("Docs", 20, 0, 0, Category.PRODUCTIVE), app("Chrome", 10, 10, 20),
            ),
            top("youtube" to Category.WASTED, "maps" to Category.PERSONAL, "docs" to Category.PRODUCTIVE),
        )
        val unsorted = Stats.routine(Range.WEEK, today, today, emptyMap(), days, mapOf("youtube" to Category.WASTED)).topApps
        assertEquals("no agent needed", app("YouTube", 90, 90, 180, Category.WASTED), unsorted[0])
    }

    @Test fun monthAndYear() {
        val routines = routines("2026-11-01", "2026-12-13") { routine(Split(if (it.monthValue == 12) 120 else 60)) }
        val month = Stats.routine(Range.MONTH, day("2026-12-05"), today, routines, emptyMap())
        assertEquals(day("2026-12-01") to day("2026-12-31"), month.from to month.to)
        assertEquals(listOf("1", "7", "14", "21", "28"), month.bars.map { it.label })
        assertEquals(listOf(false, true, false, false, false), month.bars.map { it.current })
        assertEquals(listOf(120, 120, 0, 0, 0), month.bars.map { it.split.productive })
        assertEquals(100, month.focusChangePercent)
        assertEquals(listOf("2026-09-01", "2026-10-01", "2026-11-01", "2026-12-01"), month.phoneTrend.map { it.from.toString() })
        val year = Stats.routine(Range.YEAR, day("2026-03-05"), today, routines, emptyMap())
        assertEquals("JFMAMJJASOND", year.bars.joinToString("") { it.label })
        assertEquals(listOf(60, 120), year.bars.takeLast(2).map { it.split.productive })
        assertEquals(listOf(2023, 2024, 2025, 2026), year.phoneTrend.map { it.from.year })
        val past = Stats.routine(Range.MONTH, day("2026-11-05"), today, routines, emptyMap())
        assertTrue(past.bars.none { it.current })
    }
}
