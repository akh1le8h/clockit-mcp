package dev.clockit.ui

import dev.clockit.core.BlockKind
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.During
import dev.clockit.core.How
import dev.clockit.core.Interval
import dev.clockit.core.Repeat
import dev.clockit.core.Routine
import dev.clockit.core.Rule
import dev.clockit.core.RuleStatus
import dev.clockit.core.Split
import dev.clockit.core.Until
import dev.clockit.core.When
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The data shown in the design, on Sunday 13 December 2026. */
object Design {
    val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    val today: LocalDate = LocalDate.of(2026, 12, 13)

    fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    fun at(day: LocalDate, time: String): Long = at("${day}T$time")

    private fun row(id: String, title: String, w: When, how: How, repeat: Repeat, next: String?, enabled: Boolean = true) = RuleRow(
        Rule(id, 1, RuleStatus.ACTIVE, title, enabled, w, how, repeat), next?.let(::at), next?.let { LocalDate.parse(it.take(10)) },
        if (enabled) null else "off",
    )

    val event = row("event", "Wake before first event", When.Event(60), How.Alarm(), Repeat.Daily, "2026-12-15T06:30")
    val waiting = RuleRow(
        Rule(
            "waiting", status = RuleStatus.WAITING, title = "Wake me an hour before my first event, but never before 6",
            prompt = "Wake me an hour before my first event, but never before 6",
        ),
        note = "waiting",
    )
    val rules = listOf(
        row("sleep", "Wake after 8h of sleep", When.Sleep(480, "06:00", "09:00"), How.Alarm(), Repeat.Daily, "2026-12-14T07:12"),
        event,
        row("bank", "Call the bank", When.Time("08:00"), How.Notify(), Repeat.Once("2026-12-14"), "2026-12-14T08:00"),
        row("stretch", "Remind me to stretch", When.Interval(120, During.LAPTOP), How.Notify(), Repeat.Daily, null),
        row("phone", "Put the phone down", When.Time("00:30"), How.Notify(null, 10, Until.PHONE_LOCKED), Repeat.Weekdays, "2026-12-14T00:30"),
        row("mute", "Mute reminders", When.Window("23:00", "07:00"), How.Mute, Repeat.Daily, "2026-12-14T23:00"),
        row("gym", "Wake up for gym", When.Time("06:30"), How.Alarm(), Repeat.Weekdays, null, enabled = false),
    )

    // Screen time

    /** What the owner said apps are. Chrome, Instagram, Spotify and Figma depend. */
    val choices = mapOf("com.example.youtube" to Category.WASTED, "com.example.whatsapp" to Category.PERSONAL)

    private fun pkg(name: String) = "com.example." + name.lowercase()

    private fun spread(px: Map<Int, Int>, minutes: Double): List<Long> {
        val sum = px.values.sum()
        return List(24) { ((px[it] ?: 0) * minutes / sum * MIN).toLong() }
    }

    /** First unlock and last lock of the last seven days. */
    private val ends = mapOf(
        13 to ("07:14" to null), 12 to ("08:02" to "2026-12-13T00:41"), 11 to ("07:30" to "2026-12-11T23:55"), 10 to ("06:58" to "2026-12-10T23:20"),
        9 to ("07:22" to "2026-12-09T23:48"), 8 to ("07:05" to "2026-12-08T23:31"), 7 to ("07:11" to "2026-12-07T23:40"),
    )

    private fun facts(
        day: LocalDate, minutes: Double, unlocks: Int, apps: List<DayFacts.AppDay> = emptyList(), hours: List<Long> = List(24) { 0L },
        up: String = "07:24", down: String? = "23:52",
    ): DayFacts {
        val recent = if (day > today.minusDays(7)) ends[day.dayOfMonth] else null
        return DayFacts(
            final = day != today, screenMs = (minutes * MIN).toLong(), hoursMs = hours, unlocks = unlocks,
            firstUnlock = at(day, recent?.first ?: up),
            lastLock = if (recent != null) recent.second?.let(::at) else down?.let { if (it < "04:00") at(day.plusDays(1), it) else at(day, it) },
            apps = apps,
        )
    }

    private val lastWeek = listOf(310, 274, 365, 291, 345, 203, 252)
    private val hours = listOf(16, 45, 29, 12, 19, 37, 51, 25, 14, 21, 33, 41, 58, 72, 49, 62, 25)
    private val youTube = listOf(52, 45, 71, 48, 35, 26, 123)
    private val chrome = listOf(42, 38, 45, 40, 36, 18, 26)

    private fun app(name: String, minutes: Double, opens: Int = 5, last: String? = null, px: Map<Int, Int> = emptyMap()) =
        DayFacts.AppDay(pkg(name), name, (minutes * MIN).toLong(), opens, last?.let(::at), spread(px, minutes))

    private val usual = listOf(app("WhatsApp", 40.0), app("Instagram", 30.0), app("Figma", 20.0), app("Spotify", 12.0))

    /** Screen time today, with the weeks before that the averages come from. */
    fun daysForToday(): Map<LocalDate, DayFacts> = (0L..28L).associate { back ->
        val day = today.minusDays(back)
        val i = 6 - back.toInt()
        day to when {
            back == 0L -> facts(
                day, 252.0, 38,
                listOf(
                    app("YouTube", 123.0, 9, "2026-12-13T21:58", mapOf(7 to 15, 13 to 54, 19 to 23, 20 to 72, 21 to 42)),
                    app("WhatsApp", 43.0), app("Instagram", 35.0),
                    app("Chrome", 26.0, 11, "2026-12-13T22:04", mapOf(7 to 29, 9 to 72, 16 to 50, 22 to 36)),
                    app("Spotify", 14.0), app("Figma", 11.0),
                ),
                spread(hours.withIndex().associate { it.index + 7 to it.value }, 252.0),
            )
            i >= 0 -> facts(day, 307.0, 40, listOf(app("YouTube", youTube[i].toDouble()), app("Chrome", chrome[i].toDouble())) + usual)
            else -> facts(day, 307.0, 40, listOf(app("YouTube", 60.0), app("Chrome", 34.6)) + usual)
        }
    }

    private fun apps(minutes: List<Int>, days: Int) =
        listOf("YouTube", "Chrome", "WhatsApp", "Instagram", "Figma").zip(minutes) { name, sum -> app(name, sum.toDouble() / days) }

    fun daysForWeek(): Map<LocalDate, DayFacts> = (0L..13L).associate { back ->
        val day = today.minusDays(back)
        day to if (back < 7) facts(day, lastWeek[6 - back.toInt()].toDouble(), listOf(42, 41, 42, 41, 42, 41, 38)[6 - back.toInt()], apps(listOf(400, 245, 192, 150, 108), 7))
        else facts(day, 310.0, 44)
    }

    fun daysForMonth(): Map<LocalDate, DayFacts> {
        val minutes = listOf(329, 284, 310, 352, 297, 262) + lastWeek
        val now = (1..13).associate { today.withDayOfMonth(it) to facts(today.withDayOfMonth(it), minutes[it - 1].toDouble(), 43, apps(listOf(742, 468, 371, 288, 205), 13)) }
        return now.mapValues { (day, facts) -> facts.copy(firstUnlock = at(day, "07:24"), lastLock = at(day, "23:52")) } +
            (1..30).associate { LocalDate.of(2026, 11, it) to facts(LocalDate.of(2026, 11, it), 307.0, 43) }
    }

    fun daysFor3Months(): Map<LocalDate, DayFacts> {
        val start = LocalDate.of(2026, 9, 14)
        val px = listOf(110, 109, 113, 107, 106, 108, 104, 102, 105, 103, 101, 96, 100)
        return (0L until 91L).associate { n ->
            val day = start.plusDays(n)
            day to long(day, px[(n / 7).toInt()] * 27_840.0 / 7 / px.sum(), 45, apps(listOf(5330, 3360, 2660, 2070, 1475), 91), "07:31", "23:58")
        } + (1L..91L).associate { start.minusDays(it) to facts(start.minusDays(it), 322.0, 47) }
    }

    fun daysFor6Months(): Map<LocalDate, DayFacts> =
        months(LocalDate.of(2026, 7, 1), listOf(113, 111, 109, 105, 100, 98), 321.0, 48, listOf(11220, 7080, 5610, 4370, 3110), "07:36", "00:04") +
            (1L..181L).associate { LocalDate.of(2026, 7, 1).minusDays(it) to facts(LocalDate.of(2026, 7, 1).minusDays(it), 334.4, 50) }

    fun daysForYear(): Map<LocalDate, DayFacts> = months(
        LocalDate.of(2026, 1, 1), listOf(113, 111, 109, 106, 103, 108, 107, 105, 103, 99, 94, 93), 334.0, 51, listOf(23280, 14700, 11640, 9060, 6480), "07:40", "00:09",
    )

    private fun months(from: LocalDate, px: List<Int>, average: Double, unlocks: Int, sums: List<Int>, up: String, down: String): Map<LocalDate, DayFacts> {
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= today }.toList()
        fun height(day: LocalDate) = px[ChronoUnit.MONTHS.between(from, day.withDayOfMonth(1)).toInt()]
        val scale = average * days.size / days.sumOf(::height)
        return days.associateWith { long(it, height(it) * scale, unlocks, apps(sums, days.size), up, down) }
    }

    private fun long(day: LocalDate, minutes: Double, unlocks: Int, apps: List<DayFacts.AppDay>, up: String, down: String): DayFacts =
        facts(day, minutes, unlocks, apps).copy(firstUnlock = at(day, up), lastLock = if (down < "04:00") at(day.plusDays(1), down) else at(day, down))

    // Routine

    private fun block(
        day: LocalDate, from: String, to: String, title: String, detail: String?, kind: BlockKind, productive: Int = 0, personal: Int = 0, wasted: Int = 0,
        plan: Routine.Result? = null,
    ) = Routine.Block("b_$from", at(day, from), at(day, to), title, detail, kind, Split(productive, personal, wasted), plan = plan?.let { Routine.Plan(title, it) })

    val routineToday = Routine(
        at("2026-12-13T22:07"),
        with(today) {
            listOf(
                block(this, "06:31", "06:55", "Morning on phone", "WhatsApp 11m · YouTube 9m · Chrome 4m", BlockKind.PHONE, 0, 15, 9),
                block(this, "07:00", "08:05", "Gym", "Calendar 07:00–08:00, done as planned. Phone 3 min (music).", BlockKind.BODY, 0, 65, 0, Routine.Result.DONE),
                block(this, "08:20", "08:45", "Breakfast", null, BlockKind.MEAL, 0, 25),
                block(this, "10:00", "13:00", "Deep work and design review", "Laptop active 2h 41m. Phone 12 min, 4 unlocks.", BlockKind.WORK, 180),
                block(this, "13:00", "13:45", "Lunch", "You told your agent at 13:50. YouTube 32m while eating.", BlockKind.MEAL, 0, 45),
                block(this, "15:05", "16:40", "Study session", "Calendar 15:00–16:00, ran 40 min over. Phone 6 min.", BlockKind.WORK, 95),
                block(this, "16:40", "18:20", "Not logged", "Phone and laptop were both idle.", BlockKind.UNLOGGED),
                block(this, "18:30", "19:30", "Evening run", "Phone idle the whole time.", BlockKind.BODY, 0, 60),
                block(this, "19:40", "22:07", "Evening on phone", "YouTube 1h 22m · Instagram 35m · WhatsApp 20m", BlockKind.PHONE, 0, 30, 117),
            )
        },
        Split(275, 240, 126),
    )

    val routineYesterday = Routine(
        at("2026-12-13T07:00"),
        with(today.minusDays(1)) {
            listOf(
                block(this, "07:08", "07:32", "Morning on phone", "WhatsApp 11m · YouTube 9m · Chrome 4m", BlockKind.PHONE, 0, 15, 9),
                block(this, "08:00", "09:05", "Groceries and errands", "Calendar 08:00–09:00, weekly. Phone 9 min (maps and payments).", BlockKind.ERRAND, 0, 65),
                block(this, "09:15", "09:40", "Breakfast", null, BlockKind.MEAL, 0, 25),
                block(this, "10:30", "14:10", "Side project: alarm app", "Laptop active 3h 22m. Phone 14 min, 6 unlocks.", BlockKind.WORK, 220),
                block(this, "14:10", "14:55", "Lunch", "You told your agent at 14:55. YouTube 28m while eating.", BlockKind.MEAL, 0, 45),
                block(this, "15:30", "17:00", "Study session", "Calendar 15:30–17:00, done on time. Phone 4 min.", BlockKind.WORK, 90),
                block(
                    this, "18:00", "19:00", "Evening run, skipped", "Calendar 18:00–19:00, but you were on your phone 18:00 to 18:40.",
                    BlockKind.BODY, 0, 0, 40, Routine.Result.MISSED,
                ),
                block(this, "19:10", "22:15", "Evening on phone", "YouTube 1h 50m · Instagram 48m · WhatsApp 27m", BlockKind.PHONE, 0, 27, 158),
            )
        },
        Split(310, 177, 207),
    )

    fun routines() = mapOf(today to routineToday, today.minusDays(1) to routineYesterday)

    /** A day nobody has sorted: phone sessions, laptop use and events. */
    fun rawDay(day: LocalDate) = RoutineDay(
        day, null,
        DayFacts(
            screenMs = 120 * MIN,
            apps = listOf(app("YouTube", 70.0), app("WhatsApp", 30.0), app("Chrome", 20.0)),
            sessions = listOf(
                session(day, "06:31", "06:55", "WhatsApp" to 11, "YouTube" to 9, "Chrome" to 4),
                session(day, "13:05", "13:40", "YouTube" to 32),
                session(day, "19:40", "21:10", "YouTube" to 62, "WhatsApp" to 20),
            ),
        ),
        laptop = listOf(Interval(at(day, "10:02"), at(day, "12:51"))),
        events = listOf(CalendarEvent("g", "Gym", at(day, "07:00"), at(day, "08:00"), calendar = "Personal")),
    )

    private fun session(day: LocalDate, from: String, to: String, vararg apps: Pair<String, Int>) =
        DayFacts.Session(at(day, from), at(day, to), apps.map { DayFacts.SessionApp(pkg(it.first), it.second * MIN) })

    // Statistics, 7 to 13 December and the four weeks before

    private val productive = listOf(48, 46, 47, 34, 47, 59, 52)
    private val personal = listOf(36, 34, 33, 38, 35, 34, 46)
    private val wasted = listOf(15, 12, 18, 22, 18, 39, 24)

    private fun List<Int>.scaled(day: Int, average: Int) = (this[day] * average * 7.0 / sum()).toInt() + if (day == 0) average * 7 - sumOf { (it * average * 7.0 / sum()).toInt() } else 0

    /** The choices that lead to the totals in the design. The agent has judged YouTube and Instagram. */
    val statisticsChoices = mapOf("com.example.whatsapp" to Category.PERSONAL, "com.example.chrome" to Category.PRODUCTIVE)

    fun statistics(): Pair<Map<LocalDate, DayFacts>, Map<LocalDate, Routine>> {
        val facts = mutableMapOf<LocalDate, DayFacts>()
        val routines = mutableMapOf<LocalDate, Routine>()
        for (back in 0..27) {
            val day = today.minusDays(back.toLong())
            val i = 6 - back % 7
            val week = back / 7
            val quiet = if (week == 0) i in listOf(2, 5, 6) else false
            facts[day] = facts(
                day, listOf(232, 253, 265, 280)[week].toDouble(), if (week == 0) 62 else 71,
                listOf(app("YouTube", 94.0), app("WhatsApp", 48.0), app("Instagram", 37.0), app("Chrome", 21.0)),
            ).copy(
                first30MinMs = if (quiet) 0 else 10 * MIN,
                sessions = listOf(session(day, "19:00", "22:00", "YouTube" to 94, "WhatsApp" to 48, "Instagram" to 37, "Chrome" to 21)),
            )
            val totals = if (week == 0) Split(productive.scaled(i, 250), personal.scaled(i, 192), wasted.scaled(i, 112)) else Split(223, 184, 136)
            // 17 planned events in the week, 14 of them happened
            val plans = if (week > 0) 0 else if (i < 3) 3 else 2
            routines[day] = Routine(
                at(day, "23:59"),
                listOf(
                    Routine.Block("body", at(day, "07:00"), at(day, "08:45"), "Gym", kind = BlockKind.BODY, split = Split(personal = 105), habit = if (week == 0 && i < 5) "Gym" else null),
                    Routine.Block(
                        // What the gym and the chosen apps (WhatsApp, Chrome) don't already make up
                        "phone", at(day, "13:00"), at(day, "23:59"), "Afternoon and evening", kind = BlockKind.PHONE,
                        split = Split(totals.productive - 21, totals.personal - 105 - 48, totals.wasted),
                        apps = listOf(Routine.App("YouTube", 94, 78), Routine.App("Instagram", 37, 34)),
                    ),
                ) + (0 until plans).map {
                    Routine.Block("p$it", at(day, "1$it:00"), at(day, "1$it:30"), "Event", plan = Routine.Plan("Event", if (i < 3 && it == 0) Routine.Result.MISSED else Routine.Result.DONE))
                },
                totals,
            )
        }
        return facts to routines
    }
}
