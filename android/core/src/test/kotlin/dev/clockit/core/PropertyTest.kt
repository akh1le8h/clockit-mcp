package dev.clockit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

/** Random lives. The seed is fixed, so a failure can be repeated. */
class PropertyTest {
    private val zones = listOf("Asia/Kolkata", "Europe/Berlin", "America/New_York", "Australia/Lord_Howe", "Asia/Beirut", "Pacific/Apia", "UTC").map(ZoneId::of)
    private fun Random.zone() = zones[nextInt(zones.size)]
    /** Often close to a change of the clocks. */
    private fun Random.now(zone: ZoneId): Long {
        val any = at("2026-01-01T00:00") + nextLong(2 * 365 * 24 * HOUR)
        val change = zone.rules.nextTransition(java.time.Instant.ofEpochMilli(any))?.instant?.toEpochMilli()
        return if (change != null && nextBoolean()) change + nextLong(-30 * HOUR, 30 * HOUR) else any
    }
    private fun Random.clock() = LocalTime.of(nextInt(24), nextInt(60)).toString()
    private fun Random.uses(now: Long, hours: Long = 40): List<Interval> = List(nextInt(12)) {
        val from = now - nextLong(hours * HOUR)
        Interval(from, from + if (nextInt(3) > 0) nextLong(20 * MINUTE) else nextLong(5 * HOUR))
    }
    private fun Random.sleep(): When.Sleep {
        val a = nextInt(0, 1439)
        val b = nextInt(a + 1, 1440)
        fun text(minutes: Int) = LocalTime.of(minutes / 60, minutes % 60).toString()
        return When.Sleep(nextInt(60, 961), text(a), text(b))
    }
    private fun Random.repeat(around: LocalDate): Repeat = when (nextInt(6)) {
        0 -> Repeat.Once(around.plusDays(nextLong(-1, 4)).toString())
        1 -> Repeat.Weekdays
        2 -> Repeat.Days(Weekday.entries.shuffled(this).take(nextInt(1, 8)).sorted())
        3 -> Repeat.Monthly(if (nextBoolean()) null else nextInt(1, 32))
        else -> Repeat.Daily
    }
    private fun Random.rule(around: LocalDate, id: String): Rule {
        val whenPart = when (nextInt(5)) {
            0 -> When.Time(clock())
            1 -> sleep()
            2 -> When.Event(nextInt(721), if (nextBoolean()) clock() else null)
            3 -> {
                val (from, to) = listOf(clock(), clock()).sorted()
                When.Interval(nextInt(5, 1441), During.entries.random(this), from.takeIf { from < to && nextBoolean() }, null).let { if (it.from == null) it else it.copy(to = to) }
            }
            else -> When.Window(clock(), clock())
        }
        val how = if (whenPart is When.Window) How.Mute else if (nextBoolean()) How.Alarm() else How.Notify()
        return rule(whenPart, how, repeat(around), id, skip = if (nextInt(4) == 0) around.plusDays(nextLong(3)).toString() else null, enabled = nextInt(10) > 0)
    }

    @Test fun nextIsAlwaysAfterNowAndInsideItsBounds() {
        val random = Random(1)
        repeat(20_000) { round ->
            val zone = random.zone()
            val now = random.now(zone)
            val today = localDate(now, zone)
            val rules = List(3) { random.rule(today, "r$it") }
            val events = List(random.nextInt(6)) { CalendarEvent("$it", "E", now + random.nextLong(-20 * HOUR, 80 * HOUR), 0, random.nextInt(5) == 0, random.nextInt(5) == 0) }
            val world = World(
                now, zone, rules, if (random.nextInt(8) == 0) null else random.uses(now), random.uses(now),
                if (random.nextInt(8) == 0) null else events,
                if (random.nextBoolean()) mapOf("r0" to setOf(today)) else emptyMap(),
                if (random.nextBoolean()) mapOf("r1" to now - random.nextLong(5 * HOUR)) else emptyMap(),
            )
            for (rule in rules) {
                val next = Engine.next(rule, world)
                val message = "round $round, $zone, now ${local(now, zone)}, $rule -> ${local(next.at, zone)} $next"
                val at = next.at
                if (at == null) continue
                val date = next.date!!
                assertTrue(message, at > now)
                assertTrue(message, Engine.applies(rule.repeat, date))
                assertTrue(message, rule.skipDate != date.toString())
                if (rule.`when` !is When.Interval && rule.`when` !is When.Window) assertTrue(message, date !in world.done[rule.id].orEmpty())
                when (val it = rule.`when`) {
                    is When.Time -> assertEquals(message, instantOf(date, LocalTime.parse(it.at), zone), at)
                    is When.Sleep -> assertTrue(message, at in instantOf(date, LocalTime.parse(it.notBefore), zone)..instantOf(date, LocalTime.parse(it.notAfter), zone))
                    is When.Event -> assertTrue(message, events.any { e -> localDate(e.start, zone) == date && at <= e.start && !e.allDay && !e.declined })
                    is When.Interval -> if (it.from != null) assertTrue(message, at in instantOf(date, LocalTime.parse(it.from), zone)..instantOf(date, LocalTime.parse(it.to), zone))
                    is When.Window -> assertEquals(message, instantOf(date, LocalTime.parse(it.from), zone), at)
                    else -> error(message)
                }
                // When the system alarm goes off and nothing has changed, the rule either fires or has a reason not to
                if (rule.`when` !is When.Interval) {
                    val then = Engine.decide(rule, date, world.copy(now = at), phoneLocked = false)
                    if (rule.how is How.Alarm && rule.`when` is When.Time) assertEquals(message, Decision.Fire(date), then)
                    assertTrue("$message, then $then", then !is Decision.Later || then.at > at)
                }
            }
        }
    }

    @Test fun laterActivityNeverMakesTheSleepAlarmEarlier() {
        val random = Random(2)
        repeat(20_000) { round ->
            val zone = random.zone()
            val now = random.now(zone)
            val phone = random.uses(now, hours = 14)
            val rule = rule(random.sleep())
            val before = Engine.next(rule, World(now, zone, listOf(rule), phone))
            val later = now + random.nextLong(6 * HOUR)
            // What happened up to now stays, anything may come after it
            val since = List(random.nextInt(5)) { now + random.nextLong(later - now + 1) }.map { Interval(it, it + random.nextLong(40 * MINUTE)) }
            val split = since.partition { random.nextBoolean() }
            val known = Engine.merge(now, phone)
            val message = "round $round, $zone, ${local(now, zone)} to ${local(later, zone)}, $rule, $phone then $since"
            val a = Engine.sleepStart(now, phone, emptyList())
            val b = Engine.sleepStart(later, known + split.first, split.second)
            if (a != null) assertTrue(message, b != null && b >= a)
            val after = Engine.next(rule, World(later, zone, listOf(rule), known + split.first, split.second))
            if (a != null && before.date == after.date) assertTrue(message, after.at!! >= before.at!!)
        }
    }

    /** The same for what Android reports: whatever the phone does next, what was read before was never too late. */
    @Test fun nothingThePhoneDoesMakesTheSleepAlarmEarlier() {
        val random = Random(8)
        repeat(5_000) { round ->
            var at = at("2026-12-13T12:00")
            val events = ArrayList<UsageEvent>()
            fun event(type: UsageEvent.Type, wait: Long, pkg: String? = null) { at += wait; events += UsageEvent(at, type, pkg) }
            repeat(random.nextInt(1, 12)) {
                event(UsageEvent.Type.SCREEN_ON, 1 + random.nextLong(if (random.nextBoolean()) 20 * MINUTE else 5 * HOUR))
                event(UsageEvent.Type.UNLOCK, random.nextLong(5 * SECOND))
                event(UsageEvent.Type.APP_FRONT, random.nextLong(SECOND), "chrome")
                event(UsageEvent.Type.SCREEN_OFF, random.nextLong(40 * MINUTE))
                // The lock takes up to half an hour, and the screen may come on before
                var left = random.nextLong(30 * MINUTE)
                while (random.nextInt(3) == 0 && left > 2) {
                    val dark = random.nextLong(1, left)
                    event(UsageEvent.Type.SCREEN_ON, dark)
                    val used = random.nextBoolean()
                    if (used) event(UsageEvent.Type.APP_FRONT, 1, "chrome")
                    event(UsageEvent.Type.SCREEN_OFF, 1 + random.nextLong(if (used) 20 * MINUTE else 20 * SECOND))
                    left = if (used) random.nextLong(30 * MINUTE) else (left - dark - 20 * SECOND).coerceAtLeast(1)
                }
                event(UsageEvent.Type.LOCK, left)
            }
            var before: Long? = null
            var now = events.first().at
            while (now < at + HOUR) {
                val known = events.filter { it.at <= now }
                val activity = Days.activity(known, now)
                val start = Engine.sleepStart(now, activity, emptyList())
                val message = "round $round at ${local(now)}: ${events.map { "${local(it.at)} ${it.type}" }}"
                if (before != null) assertTrue("$message, ${local(start)} after ${local(before)}", start != null && start >= before)
                // No longer than the time it was unlocked, and never in the dark
                val dark = known.lastOrNull { it.type == UsageEvent.Type.SCREEN_OFF || it.type == UsageEvent.Type.SCREEN_ON }?.type == UsageEvent.Type.SCREEN_OFF
                if (dark && activity.isNotEmpty()) assertTrue(message, activity.last().to <= known.last { it.type == UsageEvent.Type.SCREEN_OFF }.at)
                before = start
                now += 1 + random.nextLong(20 * MINUTE)
            }
        }
    }

    @Test fun aNightWithoutAServiceWatchingRingsAtTheRightTime() {
        // Arm once in the evening, use the phone afterwards, and only look again when the alarm goes off
        val random = Random(3)
        repeat(5_000) { round ->
            val zone = random.zone()
            val rule = rule(When.Sleep(random.nextInt(300, 600), "05:00", "11:00"))
            val date = localDate(random.now(zone), zone)
            val evening = instantOf(date.minusDays(1), LocalTime.of(21, 0), zone)
            val uses = List(random.nextInt(1, 7)) { evening + random.nextLong(9 * HOUR) }.map { Interval(it, it + random.nextLong(50 * MINUTE)) }
            fun seen(now: Long) = Engine.merge(now, uses)
            var now = evening
            var next = Engine.next(rule, World(now, zone, listOf(rule), seen(now)))
            if (next.date != date) next = Next(instantOf(date, LocalTime.of(5, 0), zone), date)
            val hops = ArrayList<Long>()
            while (true) {
                now = maxOf(now + 1, next.at!!)
                hops += now
                assertTrue("round $round never ends", hops.size < 50)
                val decision = Engine.decide(rule, date, World(now, zone, listOf(rule), seen(now)), true)
                if (decision is Decision.Later) { next = Next(decision.at, decision.date); continue }
                break
            }
            val earliest = instantOf(date, LocalTime.of(5, 0), zone)
            val latest = instantOf(date, LocalTime.of(11, 0), zone)
            val start = Engine.sleepStart(now, seen(now), emptyList())
            val right = if (start == null) latest else (start + (rule.`when` as When.Sleep).afterMin * MINUTE).coerceIn(earliest, latest)
            assertTrue("round $round: ${local(now, zone)} instead of ${local(right, zone)}", now in earliest..latest && right - now <= MINUTE)
        }
    }

    @Test fun mergedActivityIsOrderedAndLosesNothing() {
        val random = Random(4)
        repeat(5_000) {
            val now = random.now(KOLKATA)
            val phone = random.uses(now)
            val laptop = random.uses(now)
            val merged = Engine.merge(now, phone, laptop)
            for ((a, b) in merged.zipWithNext()) assertTrue(a.to < b.from)
            for (use in phone + laptop) assertTrue(merged.any { it.from <= use.from && it.to >= minOf(use.to, now) })
            assertEquals(merged, Engine.merge(now, merged))
        }
    }

    @Test fun screenTimeAddsUp() {
        val random = Random(5)
        val packages = listOf("a", "b", "c", "launcher", null)
        repeat(3_000) { round ->
            val zone = random.zone()
            val day = localDate(random.now(zone), zone)
            val start = startOf(day, zone) - 10 * HOUR
            var at = start
            val events = List(random.nextInt(80)) {
                at += if (random.nextInt(4) == 0) random.nextLong(3 * HOUR) else random.nextLong(3 * MINUTE)
                val type = UsageEvent.Type.entries.random(random)
                UsageEvent(at, type, if (type.name.startsWith("APP")) packages.random(random) else null)
            }
            val now = at + random.nextLong(HOUR)
            val message = "round $round, $zone, $day, ${events.map { "${local(it.at, zone)} ${it.type} ${it.pkg}" }}"
            val facts = Days.facts(day, zone, events, now, setOf("launcher")) { it.uppercase() }
            val length = startOf(day.plusDays(1), zone) - startOf(day, zone)
            assertTrue(message, facts.screenMs in 0..length)
            assertEquals(message, facts.screenMs, facts.hoursMs.sum())
            assertEquals(message, facts.screenMs, facts.apps.sumOf { it.ms })
            assertEquals(message, facts.screenMs, facts.sessions.sumOf { s -> s.apps.sumOf { it.ms } })
            for (app in facts.apps) assertEquals(message, app.ms, app.hoursMs.sum())
            assertTrue(message, facts.apps.all { it.pkg == "other" || it.ms >= MINUTE })
            assertTrue(message, facts.apps.none { it.pkg == "launcher" })
            for ((a, b) in facts.sessions.zipWithNext()) assertTrue(message, b.from - a.to >= 5 * MINUTE)
            for (hour in facts.hoursMs) assertTrue(message, hour <= 2 * HOUR)
            assertTrue(message, facts.first30MinMs <= 30 * MINUTE)
            val activity = Days.activity(events, now)
            assertTrue(message, activity.all { it.from <= it.to && it.to <= now })
            for ((a, b) in activity.zipWithNext()) assertTrue(message, a.to <= b.from)
        }
    }

    @Test fun rulesSurviveTheWire() {
        val random = Random(6)
        repeat(3_000) {
            val rule = random.rule(day("2026-12-14"), "r").copy(version = random.nextInt(99), prompt = if (random.nextBoolean()) "\"ü\n" else null, updatedAt = random.nextLong(1L shl 45))
            assertEquals(rule, Wire.ruleFromJson(Wire.ruleToJson(rule)))
            assertEquals(rule, Wire.json.decodeFromString(Rule.serializer(), Wire.json.encodeToString(Rule.serializer(), rule)))
            assertTrue(Words.explanation(rule).endsWith("."))
        }
    }

    @Test fun brokenMessagesNeverThrow() {
        val random = Random(7)
        val good = """{"type":"rules","rev":42,"rules":[{"id":"r_1","version":4,"status":"active","title":"Wake","enabled":true,"when":{"type":"sleep","after_min":480,"not_before":"06:00","not_after":"09:00"},"how":{"type":"alarm","snooze_min":10,"stop_after_min":10},"repeat":{"type":"monthly","day":"last"},"skip_date":null,"prompt":null,"created_at":1797000000000,"updated_at":1797000000000}]}"""
        repeat(20_000) {
            val chars = StringBuilder(good)
            repeat(random.nextInt(1, 6)) {
                if (chars.isEmpty()) return@repeat
                val i = random.nextInt(chars.length)
                when (random.nextInt(3)) {
                    0 -> chars.deleteCharAt(i)
                    1 -> chars.setCharAt(i, "{}[]\",:0-9e.nulltrue\u0000x".random(random))
                    else -> chars.setLength(maxOf(1, i))
                }
            }
            val message = Wire.decode(chars.toString())
            if (message is ToPhone.Rules) for (rule in message.rules) {
                val world = World(at("2026-12-14T05:00"), KOLKATA, message.rules, emptyList())
                Engine.next(rule, world)
                Words.explanation(rule)
                Words.subtitle(rule)
                Validate.rule(rule)
                assertEquals(rule, Wire.ruleFromJson(Wire.ruleToJson(rule)))
            }
        }
    }
}
