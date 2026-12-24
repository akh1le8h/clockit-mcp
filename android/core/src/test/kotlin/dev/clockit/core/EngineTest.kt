package dev.clockit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class EngineTest {
    private val sleep = When.Sleep(480, "06:00", "09:00")
    private val notify = How.Notify()
    private val evening = listOf(use("2026-12-13T21:00", "2026-12-13T23:12"))

    private fun next(rule: Rule, world: World, zone: ZoneId = KOLKATA) = Engine.next(rule, world).let { "${local(it.at, zone)} ${it.date} ${it.note}" }
    private fun decide(rule: Rule, date: String, world: World, locked: Boolean = true) = Engine.decide(rule, day(date), world, locked)
    private fun fire(date: String) = Decision.Fire(day(date))
    private fun silent(date: String, reason: String) = Decision.Silent(day(date), reason)
    private fun later(at: String, date: String) = Decision.Later(at(at), day(date))

    // Dates

    private fun dates(repeat: Repeat, from: String, count: Int) = Engine.dates(repeat, day(from)).take(count).map { it.toString() }.toList()

    @Test fun datesOfEachRepeat() {
        assertEquals(listOf("2026-12-14"), dates(Repeat.Once("2026-12-14"), "2026-12-14", 5))
        assertEquals(emptyList<String>(), dates(Repeat.Once("2026-12-14"), "2026-12-15", 5))
        assertEquals(listOf("2026-12-31", "2027-01-01"), dates(Repeat.Daily, "2026-12-31", 2))
        assertEquals(listOf("2026-12-11", "2026-12-14"), dates(Repeat.Weekdays, "2026-12-11", 2))
        assertEquals(listOf("2026-12-13", "2026-12-16", "2026-12-20"), dates(Repeat.Days(listOf(Weekday.WED, Weekday.SUN)), "2026-12-13", 3))
        assertEquals(emptyList<String>(), dates(Repeat.Days(emptyList()), "2026-12-13", 3))
    }

    @Test fun shortMonths() {
        assertEquals(listOf("2027-01-30", "2027-02-28", "2027-03-30"), dates(Repeat.Monthly(30), "2027-01-02", 3))
        assertEquals(listOf("2027-04-30", "2027-05-31"), dates(Repeat.Monthly(31), "2027-04-01", 2))
        assertEquals(listOf("2028-02-29", "2028-03-31"), dates(Repeat.Monthly(null), "2028-02-01", 2))
        assertEquals(listOf("2028-02-29", "2028-03-29"), dates(Repeat.Monthly(29), "2028-02-01", 2))
        assertEquals("on the day itself", listOf("2027-02-28"), dates(Repeat.Monthly(31), "2027-02-28", 1))
        assertEquals("past this month's", listOf("2027-02-14"), dates(Repeat.Monthly(14), "2027-01-15", 1))
    }

    // Clock times

    @Test fun strictlyAfterNow() {
        val rule = rule(When.Time("06:30"))
        assertEquals("2026-12-14T06:30 2026-12-14 null", next(rule, world("2026-12-14T06:29", rule)))
        assertEquals("2026-12-15T06:30 2026-12-15 null", next(rule, world("2026-12-14T06:30", rule)))
    }

    @Test fun midnight() {
        val rule = rule(When.Time("00:00"), repeat = Repeat.Days(listOf(Weekday.MON)))
        assertEquals("2026-12-14T00:00 2026-12-14 null", next(rule, world("2026-12-13T23:59", rule)))
        assertEquals("2026-12-21T00:00 2026-12-21 null", next(rule, world("2026-12-14T00:00", rule)))
    }

    @Test fun doneDatesDontComeBack() {
        val rule = rule(When.Time("06:30"))
        val done = mapOf("r" to setOf(day("2026-12-14"), day("2026-12-15")))
        assertEquals("2026-12-16T06:30 2026-12-16 null", next(rule, world("2026-12-14T05:00", rule, done = done)))
    }

    @Test fun once() {
        val rule = rule(When.Time("08:00"), repeat = Repeat.Once("2026-12-14"))
        assertEquals("2026-12-14T08:00 2026-12-14 null", next(rule, world("2026-12-13T08:00", rule)))
        assertEquals("null null finished", next(rule, world("2026-12-14T08:00", rule)))
        assertEquals("null null finished", next(rule.copy(skipDate = "2026-12-14"), world("2026-12-13T08:00", rule)))
        assertEquals("null null finished", next(rule, world("2026-12-14T07:00", rule, done = mapOf("r" to setOf(day("2026-12-14"))))))
    }

    @Test fun springForward() {
        val rule = rule(When.Time("02:30"))
        // 02:00 to 03:00 doesn't exist on 28 March 2027
        assertEquals("2027-03-28T03:00 2027-03-28 null", next(rule, world("2027-03-28T01:59", rule, zone = BERLIN), BERLIN))
        assertEquals("2027-03-29T02:30 2027-03-29 null", next(rule, world("2027-03-28T03:00", rule, zone = BERLIN), BERLIN))
    }

    @Test fun fallBackFiresOnce() {
        val rule = rule(When.Time("02:30"))
        val first = Engine.next(rule, world("2026-10-25T00:00", rule, zone = BERLIN))
        assertEquals("2026-10-25T00:30:00Z", java.time.Instant.ofEpochMilli(first.at!!).toString())
        // Between the two 02:30s, the second doesn't count
        val between = World(first.at + 30 * MINUTE, BERLIN, listOf(rule), emptyList())
        assertEquals("2026-10-26T02:30 2026-10-26 null", next(rule, between, BERLIN))
    }

    @Test fun midnightThatDoesNotExist() {
        // Beirut goes from 00:00 to 01:00
        val zone = ZoneId.of("Asia/Beirut")
        val rule = rule(When.Time("00:15"))
        assertEquals("2026-03-29T01:00 2026-03-29 null", next(rule, world("2026-03-28T20:00", rule, zone = zone), zone))
    }

    @Test fun flyingEastAndWest() {
        val rule = rule(When.Time("06:30"))
        val now = at("2026-12-14T05:00")
        val before = Engine.next(rule, World(now, KOLKATA, listOf(rule), null)).at!!
        val after = Engine.next(rule, World(now, BERLIN, listOf(rule), null)).at!!
        assertEquals(before + 4 * HOUR + 30 * MINUTE, after)
        // Rang in Kolkata, then landed in Berlin, where it is 06:30 again later: it stays done
        val landed = World(at("2026-12-14T07:00"), BERLIN, listOf(rule), null, done = mapOf("r" to setOf(day("2026-12-14"))))
        assertEquals("2026-12-15T06:30 2026-12-15 null", next(rule, landed, BERLIN))
        // The alarm set in the old zone goes off too early for the new one
        assertEquals(Decision.Later(after, day("2026-12-14")), Engine.decide(rule, day("2026-12-14"), World(before, BERLIN, listOf(rule), null), true))
    }

    @Test fun theTimeOnADateWhetherPastOrToCome() {
        fun time(rule: Rule, world: World, zone: ZoneId = KOLKATA) = local(Engine.time(rule, day("2026-12-14"), world), zone)
        val clock = rule(When.Time("06:30"))
        assertEquals("2026-12-14T06:30", time(clock, world("2026-12-14T12:00", clock)))
        assertEquals("2026-12-14T06:30", time(clock, world("2026-12-14T12:00", clock, zone = BERLIN), BERLIN))
        assertEquals("2026-12-14T07:12", time(rule(sleep), world("2026-12-14T08:00", phone = evening)))
        val event = rule(When.Event(60))
        assertEquals("2026-12-14T08:00", time(event, world("2026-12-14T08:30", events = listOf(event("2026-12-14T09:00")))))
        assertNull(time(event, world("2026-12-14T08:30", events = emptyList())))
        assertNull(time(event, world("2026-12-14T08:30")))
        assertNull(time(rule(When.Interval(60), notify), world("2026-12-14T08:30")))
        assertNull(time(clock.copy(status = RuleStatus.WAITING), world("2026-12-14T08:30")))
    }

    @Test fun notes() {
        val world = world("2026-12-14T05:00")
        assertEquals("null null waiting", next(rule(null, null).copy(status = RuleStatus.WAITING), world))
        assertEquals("null null off", next(rule(When.Time("06:30"), enabled = false), world))
        assertEquals("null null unsupported", next(rule(null, null), world))
        assertEquals("null null unsupported", next(rule(When.Time("25:00")), world))
        assertEquals("null null unsupported", next(rule(When.Time("06:30"), How.Mute), world))
        assertEquals("null null unsupported", next(rule(When.Window("06:30", "07:00"), How.Alarm()), world))
        assertEquals("null null unsupported", next(rule(When.Sleep(480, "09:00", "06:00")), world))
        assertEquals("null null no_calendar", next(rule(When.Event(60)), world))
        assertEquals("null null no_usage_access", next(rule(When.Interval(60, During.PHONE), notify), world("2026-12-14T05:00", phone = null)))
        assertEquals("null null needs_use", next(rule(When.Interval(60, During.LAPTOP), notify), world))
    }

    // Sleep start

    @Test fun asleepAfterAnHour() {
        assertNull(Engine.asleepSince(at("2026-12-14T00:11"), evening, emptyList()))
        assertEquals(at("2026-12-13T23:12"), Engine.asleepSince(at("2026-12-14T00:12"), evening, emptyList()))
        assertNull(Engine.asleepSince(at("2026-12-14T00:12"), emptyList(), emptyList()))
    }

    @Test fun mergeOrdersClipsAndJoins() {
        val now = at("2026-12-14T06:00")
        val merged = Engine.merge(
            now,
            listOf(use("2026-12-14T05:00", "2026-12-14T09:00"), use("2026-12-14T01:00", "2026-12-14T02:00"), use("2026-12-14T07:00", "2026-12-14T08:00")),
            listOf(use("2026-12-14T02:00", "2026-12-14T02:10"), use("2026-12-14T01:10", "2026-12-14T01:20"), Interval(now, now - 5)),
        )
        assertEquals(listOf(use("2026-12-14T01:00", "2026-12-14T02:10"), use("2026-12-14T05:00", "2026-12-14T06:00")), merged)
    }

    @Test fun exactLimitsToTheMillisecond() {
        val now = at("2026-12-14T07:00")
        val end = evening[0].to
        fun start(vararg uses: Interval) = Engine.sleepStart(now, evening + uses, emptyList())
        val hour = 60 * MINUTE
        val quarter = 15 * MINUTE
        assertEquals("59:59.999 after", end + hour - 1 + 5, start(Interval(end + hour - 1, end + hour + 4)))
        assertEquals("60:00 after", end, start(Interval(end + hour, end + hour + 5)))
        assertEquals("14:59.999 long", end, start(Interval(end + hour, end + hour + quarter - 1)))
        assertEquals("15:00 long", end + hour + quarter, start(Interval(end + hour, end + hour + quarter)))
        val first = Interval(end + hour, end + hour + 10 * MINUTE)
        val at = end + 3 * hour
        assertEquals("15:00 in total", end, start(first, Interval(at, at + 5 * MINUTE)))
        assertEquals("15:00.001 in total", at + 5 * MINUTE + 1, start(first, Interval(at, at + 5 * MINUTE + 1)))
    }

    @Test fun lookBackEndsAt36Hours() {
        val now = at("2026-12-14T06:00")
        assertNull(Engine.sleepStart(now, listOf(Interval(now - 40 * HOUR, now - 36 * HOUR)), emptyList()))
        assertEquals(now - 36 * HOUR + 1, Engine.sleepStart(now, listOf(Interval(now - 40 * HOUR, now - 36 * HOUR + 1)), emptyList()))
    }

    // Sleep rules

    @Test fun sleepDatesFollowNotAfter() {
        val rule = rule(sleep)
        assertEquals("rang at 07:12", "2026-12-15T06:00 2026-12-15 null", next(rule, world("2026-12-14T07:13", rule, phone = evening, done = mapOf("r" to setOf(day("2026-12-14"))))))
        assertEquals("after not_after", "2026-12-15T06:00 2026-12-15 null", next(rule, world("2026-12-14T09:00", rule, phone = evening)))
        assertEquals("only on weekdays", "2026-12-14T06:00 2026-12-14 null", next(rule.copy(repeat = Repeat.Weekdays), world("2026-12-12T03:00", rule, phone = listOf(use("2026-12-11T20:00", "2026-12-11T23:00")))))
        assertEquals("skipped", "2026-12-15T06:00 2026-12-15 null", next(rule.copy(skipDate = "2026-12-14"), world("2026-12-14T02:00", rule, phone = evening)))
        assertEquals("once, over", "null null finished", next(rule.copy(repeat = Repeat.Once("2026-12-14")), world("2026-12-14T09:00", rule, phone = evening)))
    }

    @Test fun overdueSleepAlarmComesAtOnceAndNotTomorrow() {
        val rule = rule(sleep)
        val next = Engine.next(rule, world("2026-12-14T07:30", rule, phone = evening))
        assertEquals(day("2026-12-14"), next.date)
        assertEquals(at("2026-12-14T07:30") + SECOND, next.at)
        // Never past the bound
        val last = World(at("2026-12-14T09:00") - 300, KOLKATA, listOf(rule), evening)
        assertEquals(at("2026-12-14T09:00"), Engine.next(rule, last).at)
    }

    @Test fun withoutUsageAccessItRingsAtTheLatestTime() {
        val rule = rule(sleep)
        val laptop = evening
        assertEquals("2026-12-14T09:00 2026-12-14 no_usage_access", next(rule, world("2026-12-14T02:00", rule, phone = null, laptop = laptop)))
        assertEquals(fire("2026-12-14"), decide(rule, "2026-12-14", world("2026-12-14T09:00", rule, phone = null, laptop = laptop)))
    }

    @Test fun rearmsWhenActivityCameLater() {
        val rule = rule(sleep)
        val later = evening + use("2026-12-14T00:00", "2026-12-14T00:20")
        assertEquals(fire("2026-12-14"), decide(rule, "2026-12-14", world("2026-12-14T07:12", rule, phone = evening)))
        assertEquals(later("2026-12-14T08:20", "2026-12-14"), decide(rule, "2026-12-14", world("2026-12-14T07:12", rule, phone = later)))
        assertEquals("a laptop that reported late", later("2026-12-14T08:00", "2026-12-14"),
            decide(rule, "2026-12-14", world("2026-12-14T07:12", rule, phone = evening, laptop = listOf(use("2026-12-13T23:00", "2026-12-14T00:00")))))
        assertEquals("up at 03:10 for two minutes", fire("2026-12-14"),
            decide(rule, "2026-12-14", world("2026-12-14T07:12", rule, phone = evening + use("2026-12-14T03:10", "2026-12-14T03:12"))))
    }

    @Test fun aMinuteAwayStillRings() {
        val rule = rule(sleep)
        fun at(shift: Long) = World(at("2026-12-14T07:12") - shift, KOLKATA, listOf(rule), evening)
        assertEquals(fire("2026-12-14"), Engine.decide(rule, day("2026-12-14"), at(MINUTE), true))
        assertEquals(later("2026-12-14T07:12", "2026-12-14"), Engine.decide(rule, day("2026-12-14"), at(MINUTE + 1), true))
        assertEquals("rings late rather than not at all", fire("2026-12-14"), Engine.decide(rule, day("2026-12-14"), at(-HOUR), true))
    }

    @Test fun alreadyUp() {
        val rule = rule(sleep)
        fun decide(vararg phone: Interval) = decide(rule, "2026-12-14", world("2026-12-14T09:00", rule, phone = phone.toList()))
        val bed = use("2026-12-13T21:00", "2026-12-13T23:12")
        val up = silent("2026-12-14", "already_up")
        val rings = fire("2026-12-14")
        assertEquals("slept, then an hour on the phone", up, decide(bed, use("2026-12-14T07:00", "2026-12-14T08:30")))
        assertEquals("in use right now", up, decide(bed, use("2026-12-14T08:00", "2026-12-14T10:00")))
        assertEquals("last use 60 minutes ago", rings, decide(bed, use("2026-12-14T07:00", "2026-12-14T08:00")))
        assertEquals("last use 59 minutes ago", up, decide(bed, use("2026-12-14T07:00", "2026-12-14T08:01")))
        assertEquals("up all night", rings, decide(use("2026-12-13T21:00", "2026-12-14T03:00"), use("2026-12-14T05:59", "2026-12-14T08:30")))
        assertEquals("a gap of exactly 3 hours", up, decide(use("2026-12-13T21:00", "2026-12-14T03:00"), use("2026-12-14T06:00", "2026-12-14T08:30")))
        assertEquals("a gap that began before 18:00", rings,
            decide(use("2026-12-13T14:00", "2026-12-13T18:00"), use("2026-12-13T21:30", "2026-12-14T04:00"), use("2026-12-14T05:00", "2026-12-14T08:30")))
        assertEquals("a gap that began at 18:01", up,
            decide(use("2026-12-13T14:00", "2026-12-13T18:01"), use("2026-12-13T21:30", "2026-12-14T04:00"), use("2026-12-14T05:00", "2026-12-14T08:30")))
        assertEquals("nothing known", rings, decide())
    }

    @Test fun alreadyUpNeedsTheClamp() {
        // Slept until 01:00 + 8 h = 09:00 on the dot: that is the real answer, not the limit
        val rule = rule(sleep)
        val phone = listOf(use("2026-12-13T21:00", "2026-12-14T01:00"), use("2026-12-14T08:40", "2026-12-14T08:45"))
        assertEquals(fire("2026-12-14"), decide(rule, "2026-12-14", world("2026-12-14T09:00", rule, phone = phone)))
    }

    @Test fun sleepOnTheNightTheClocksChange() {
        val rule = rule(sleep)
        val phone = listOf(use("2027-03-27T20:00", "2027-03-27T23:00", BERLIN))
        // Eight hours of sleep end at 08:00, because an hour is missing
        assertEquals("2027-03-28T08:00 2027-03-28 null", next(rule, world("2027-03-28T01:00", rule, phone = phone, zone = BERLIN), BERLIN))
        val autumn = listOf(use("2026-10-24T20:00", "2026-10-24T23:30", BERLIN))
        assertEquals("2026-10-25T06:30 2026-10-25 null", next(rule, world("2026-10-25T01:00", rule, phone = autumn, zone = BERLIN), BERLIN))
    }

    // Decide, in general

    @Test fun decideLooksAtTheRuleAgain() {
        val rule = rule(When.Time("06:30"))
        val world = world("2026-12-14T06:30", rule)
        assertEquals(fire("2026-12-14"), decide(rule, "2026-12-14", world))
        assertEquals(silent("2026-12-14", "off"), decide(rule.copy(enabled = false), "2026-12-14", world))
        assertEquals(silent("2026-12-14", "off"), decide(rule.copy(repeat = Repeat.Days(listOf(Weekday.TUE))), "2026-12-14", world))
        assertEquals(silent("2026-12-14", "skipped"), decide(rule.copy(skipDate = "2026-12-14"), "2026-12-14", world))
        assertEquals(silent("2026-12-14", "done"), decide(rule, "2026-12-14", world.copy(done = mapOf("r" to setOf(day("2026-12-14"))))))
        assertEquals(later("2026-12-14T07:00", "2026-12-14"), decide(rule.copy(`when` = When.Time("07:00")), "2026-12-14", world))
        assertEquals(silent("2026-12-14", "off"), decide(rule.copy(`when` = When.Unknown(kotlinx.serialization.json.JsonNull)), "2026-12-14", world))
    }

    @Test fun phoneLocked() {
        val rule = rule(When.Time("00:30"), How.Notify(againEveryMin = 10, until = Until.PHONE_LOCKED))
        val world = world("2026-12-14T00:30", rule)
        assertEquals(silent("2026-12-14", "phone_locked"), decide(rule, "2026-12-14", world, locked = true))
        assertEquals(fire("2026-12-14"), decide(rule, "2026-12-14", world, locked = false))
        val dismissed = rule.copy(how = How.Notify(againEveryMin = 10, until = Until.DISMISSED))
        assertEquals(fire("2026-12-14"), decide(dismissed, "2026-12-14", world, locked = true))
    }

    // Quiet

    private val quiet = rule(When.Window("23:00", "07:00"), How.Mute, Repeat.Weekdays, id = "quiet")

    @Test fun quietAcrossMidnight() {
        fun muted(now: String, rule: Rule = quiet) = Engine.mutedBy(world(now, rule)) != null
        assertEquals(false, muted("2026-12-14T22:59"))
        assertEquals(true, muted("2026-12-14T23:00"))
        assertEquals(true, muted("2026-12-15T06:59"))
        assertEquals(false, muted("2026-12-15T07:00"))
        assertEquals("Friday's reaches into Saturday", true, muted("2026-12-19T03:00"))
        assertEquals("Sunday's doesn't exist", false, muted("2026-12-14T03:00"))
        assertEquals("skipped is by the day it starts", false, muted("2026-12-15T03:00", quiet.copy(skipDate = "2026-12-14")))
        assertEquals(true, muted("2026-12-15T03:00", quiet.copy(skipDate = "2026-12-15")))
        assertEquals(false, muted("2026-12-15T03:00", quiet.copy(enabled = false)))
        assertEquals("from and to the same is a whole day", true, muted("2026-12-15T07:30", quiet.copy(`when` = When.Window("08:00", "08:00"))))
    }

    @Test fun quietIsForNotificationsOnly() {
        val note = rule(When.Time("23:30"), notify)
        val alarm = rule(When.Time("23:30"))
        val world = world("2026-12-14T23:30", note, quiet)
        assertEquals(silent("2026-12-14", "muted"), decide(note, "2026-12-14", world))
        assertEquals(fire("2026-12-14"), decide(alarm, "2026-12-14", world))
    }

    @Test fun oneTimeWindow() {
        val rule = quiet.copy(repeat = Repeat.Once("2026-12-14"))
        assertEquals("2026-12-14T23:00 2026-12-14 null", next(rule, world("2026-12-14T20:00", rule)))
        assertEquals("in force, not finished", "null 2026-12-14 null", next(rule, world("2026-12-15T03:00", rule)))
        assertEquals("null null finished", next(rule, world("2026-12-15T07:00", rule)))
    }

    // Events

    private val wake = rule(When.Event(60), id = "event")

    @Test fun eventsThatCount() {
        val events = listOf(
            event("2026-12-13T09:00"), event("2026-12-14T00:00", allDay = true), event("2026-12-14T06:00", declined = true),
            event("2026-12-14T11:00"), event("2026-12-14T09:00"),
        )
        assertEquals("2026-12-14T08:00 2026-12-14 null", next(wake, world("2026-12-13T22:00", wake, events = events)))
        assertEquals("only the first of the day", "null null no_events", next(wake, world("2026-12-14T09:30", wake, events = events)))
        assertEquals("null null no_events", next(wake.copy(repeat = Repeat.Days(listOf(Weekday.TUE))), world("2026-12-13T22:00", wake, events = events)))
        assertEquals("null null no_events", next(wake.copy(skipDate = "2026-12-14"), world("2026-12-13T22:00", wake, events = events)))
    }

    @Test fun oneTimeEventRule() {
        val rule = wake.copy(repeat = Repeat.Once("2026-12-14"))
        assertEquals("null null no_events", next(rule, world("2026-12-13T22:00", rule, events = emptyList())))
        assertEquals("the day isn't over", "null null no_events", next(rule, world("2026-12-14T10:00", rule, events = emptyList())))
        assertEquals("null null finished", next(rule, world("2026-12-14T10:00", rule, events = listOf(event("2026-12-14T09:00")))))
        assertEquals("null null finished", next(rule, world("2026-12-15T10:00", rule, events = emptyList())))
    }

    @Test fun eventMovedForwardOvernightStillRings() {
        val events = listOf(event("2026-12-14T08:00"))
        val now = at("2026-12-14T07:30")
        assertEquals(now + SECOND, Engine.next(wake, world("2026-12-14T07:30", wake, events = events)).at)
        // A rule made a moment ago has missed nothing
        val fresh = wake.copy(updatedAt = now)
        assertEquals("null null no_events", next(fresh, world("2026-12-14T07:30", fresh, events = events)))
    }

    @Test fun eventIsLookedUpAgain() {
        fun decide(vararg events: CalendarEvent) = decide(wake, "2026-12-14", world("2026-12-14T08:00", wake, events = events.toList()))
        assertEquals(fire("2026-12-14"), decide(event("2026-12-14T09:00")))
        assertEquals("moved back", later("2026-12-14T10:00", "2026-12-14"), decide(event("2026-12-14T11:00")))
        assertEquals("cancelled", silent("2026-12-14", "no_events"), decide(event("2026-12-15T11:00")))
        assertEquals("permission taken away", fire("2026-12-14"), decide(wake, "2026-12-14", world("2026-12-14T08:00", wake)))
    }

    @Test fun eventBeforeMidnightBelongsToTheNextDay() {
        val events = listOf(event("2026-12-14T00:30"))
        val world = world("2026-12-13T23:30", wake, events = events)
        assertEquals(fire("2026-12-14"), decide(wake, "2026-12-14", world))
        assertEquals("null null no_events", next(wake, world.copy(done = mapOf("event" to setOf(day("2026-12-14"))))))
    }

    @Test fun theEarlierOfTheTwoWakes() {
        val sleeper = rule(sleep, id = "sleep")
        val events = listOf(event("2026-12-14T08:00")) // 07:00
        fun decide(phone: List<Interval>, other: Rule = sleeper, done: Map<String, Set<java.time.LocalDate>> = emptyMap(), rule: Rule = wake) =
            decide(rule, "2026-12-14", world("2026-12-14T07:00", rule, other, phone = phone, events = events, done = done))
        val to2300 = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        val beaten = silent("2026-12-14", "sleep_rule_earlier")
        assertEquals("sleep alarm at 07:12", fire("2026-12-14"), decide(evening))
        assertEquals("both at 07:00", beaten, decide(to2300))
        assertEquals("sleep start moved after both were set", fire("2026-12-14"), decide(to2300 + use("2026-12-13T23:30", "2026-12-13T23:40")))
        assertEquals("rang already or was silent", fire("2026-12-14"), decide(to2300, done = mapOf("sleep" to setOf(day("2026-12-14")))))
        assertEquals("skipped", fire("2026-12-14"), decide(to2300, sleeper.copy(skipDate = "2026-12-14")))
        assertEquals("off", fire("2026-12-14"), decide(to2300, sleeper.copy(enabled = false)))
        assertEquals("not on Mondays", fire("2026-12-14"), decide(to2300, sleeper.copy(repeat = Repeat.Once("2026-12-15"))))
        assertEquals("a sleep notification wakes nobody", fire("2026-12-14"), decide(to2300, sleeper.copy(how = notify)))
        assertEquals("an event notification doesn't compete", fire("2026-12-14"), decide(to2300, rule = wake.copy(how = notify)))
    }

    @Test fun aSleepAlarmThatCanNoLongerRingBeatsNothing() {
        val sleeper = rule(sleep, id = "sleep")
        val afternoon = world("2026-12-14T14:00", wake, sleeper, phone = evening, events = listOf(event("2026-12-14T15:00")))
        assertEquals(fire("2026-12-14"), decide(wake, "2026-12-14", afternoon))
        // At its limit, but silent because the owner is up
        val up = evening + use("2026-12-14T07:00", "2026-12-14T09:00")
        assertEquals(fire("2026-12-14"), decide(wake, "2026-12-14", world("2026-12-14T09:00", wake, sleeper, phone = up, events = listOf(event("2026-12-14T10:00")))))
    }

    @Test fun oneOfTwoWakeAlarmsAlwaysRings() {
        // Whatever the order in which the two go off, at least one rings and never both, unless in the same minute
        val sleeper = rule(sleep, id = "sleep")
        for (start in 360..600 step 10) {
            val events = listOf(CalendarEvent("e", "E", at("2026-12-14T00:00") + (start + 60) * MINUTE, 0))
            val done = HashMap<String, Set<java.time.LocalDate>>()
            val rang = ArrayList<Pair<String, Long>>()
            var now = at("2026-12-14T03:00")
            val rules = listOf(wake, sleeper)
            repeat(10) {
                val world = World(now, KOLKATA, rules, evening, events = events, done = done)
                val (rule, next) = rules.map { it to Engine.next(it, world) }.filter { it.second.date == day("2026-12-14") }.minByOrNull { it.second.at!! } ?: return@repeat
                now = next.at!!
                val then = world.copy(now = now)
                val decision = Engine.decide(rule, next.date!!, then, true)
                if (decision is Decision.Fire) {
                    rang += rule.id to now
                    for (id in Engine.settles(rule, decision.date, then)) done[id] = setOf(decision.date)
                }
                if (decision !is Decision.Later) done[rule.id] = setOf(day("2026-12-14"))
            }
            assertEquals("event alarm at minute $start: $rang", 1, rang.size)
            assertEquals(minOf(at("2026-12-14T07:12"), at("2026-12-14T00:00") + start * MINUTE), rang[0].second)
        }
    }

    @Test fun settles() {
        val sleeper = rule(sleep, id = "sleep")
        val plain = rule(When.Time("07:00"), id = "plain")
        val world = world("2026-12-14T07:00", wake, sleeper, plain, sleeper.copy(id = "off", enabled = false))
        assertEquals(setOf("sleep"), Engine.settles(wake, day("2026-12-14"), world))
        assertEquals(setOf("event"), Engine.settles(sleeper, day("2026-12-14"), world))
        assertEquals(emptySet<String>(), Engine.settles(plain, day("2026-12-14"), world))
        assertEquals(emptySet<String>(), Engine.settles(wake.copy(how = notify), day("2026-12-14"), world))
    }

    // Intervals by the clock

    @Test fun ticks() {
        val water = rule(When.Interval(90, from = "09:00", to = "18:00"), notify, Repeat.Weekdays)
        assertEquals("not at the start", "2026-12-14T10:30 2026-12-14 null", next(water, world("2026-12-14T08:00", water)))
        assertEquals("2026-12-14T10:30 2026-12-14 null", next(water, world("2026-12-11T18:00", water)))
        val all = rule(When.Interval(700), notify)
        assertEquals("starts again at midnight", "2026-12-15T11:40 2026-12-15 null", next(all, world("2026-12-14T23:20", all)))
        val never = rule(When.Interval(600, from = "09:00", to = "18:00"), notify)
        assertEquals("null null unsupported", next(never, world("2026-12-14T08:00", never)))
        val once = water.copy(repeat = Repeat.Once("2026-12-14"))
        assertEquals("2026-12-14T18:00 2026-12-14 null", next(once, world("2026-12-14T16:30", once)))
        assertEquals("null null finished", next(once, world("2026-12-14T18:00", once)))
        assertEquals("null null finished", next(once.copy(skipDate = "2026-12-14"), world("2026-12-14T10:00", once)))
    }

    @Test fun ticksIgnoreDone() {
        val water = rule(When.Interval(90, from = "09:00", to = "18:00"), notify)
        val world = world("2026-12-14T10:30", water, done = mapOf("r" to setOf(day("2026-12-14"))))
        assertEquals("2026-12-14T12:00 2026-12-14 null", next(water, world))
        assertEquals(fire("2026-12-14"), decide(water, "2026-12-14", world))
    }

    @Test fun decideTicks() {
        val water = rule(When.Interval(90, from = "09:00", to = "18:00"), notify)
        assertEquals(later("2026-12-14T12:00", "2026-12-14"), decide(water, "2026-12-14", world("2026-12-14T11:00", water)))
        assertEquals("a little late", fire("2026-12-14"), decide(water, "2026-12-14", world("2026-12-14T10:35", water)))
        assertEquals("the last", fire("2026-12-14"), decide(water, "2026-12-14", world("2026-12-14T18:01", water)))
        assertEquals(later("2026-12-15T10:30", "2026-12-15"), decide(water.copy(skipDate = "2026-12-14"), "2026-12-14", world("2026-12-14T10:30", water)))
    }

    @Test fun ticksAreRealMinutesWhenTheClocksChange() {
        val rule = rule(When.Interval(120), notify)
        assertEquals("2027-03-28T03:00 2027-03-28 null", next(rule, world("2027-03-28T00:30", rule, zone = BERLIN), BERLIN))
        assertEquals("2027-03-28T05:00 2027-03-28 null", next(rule, world("2027-03-28T03:00", rule, zone = BERLIN), BERLIN))
    }

    // Intervals on a device

    private val stretch = rule(When.Interval(60, During.PHONE), notify)

    @Test fun countsUse() {
        fun next(vararg phone: Interval, from: String? = null) =
            next(stretch, world("2026-12-14T10:40", stretch, phone = phone.toList(), countFrom = from?.let { mapOf("r" to at(it)) } ?: emptyMap()))
        val open = use("2026-12-14T10:30", "2026-12-14T11:00")
        assertEquals("2026-12-14T11:30 2026-12-14 null", next(open))
        assertEquals("a break of 14 minutes", "2026-12-14T11:14 2026-12-14 null", next(use("2026-12-14T10:00", "2026-12-14T10:16"), open))
        assertEquals("a break of 15 minutes", "2026-12-14T11:30 2026-12-14 null", next(use("2026-12-14T10:00", "2026-12-14T10:15"), open))
        assertEquals("fired at 10:35", "2026-12-14T11:35 2026-12-14 null", next(open, from = "2026-12-14T10:35"))
        assertEquals("switched on before", "2026-12-14T11:30 2026-12-14 null", next(open, from = "2026-12-14T09:00"))
    }

    @Test fun decideUse() {
        fun decide(now: String, vararg phone: Interval) = decide(stretch, "2026-12-14", world(now, stretch, phone = phone.toList()), locked = false)
        assertEquals(fire("2026-12-14"), decide("2026-12-14T11:00", use("2026-12-14T10:00", "2026-12-14T11:00")))
        assertEquals("a pause in between", later("2026-12-14T11:05", "2026-12-14"),
            decide("2026-12-14T11:00", use("2026-12-14T10:00", "2026-12-14T10:30"), use("2026-12-14T10:35", "2026-12-14T11:00")))
        assertEquals("put down", silent("2026-12-14", "needs_use"), decide("2026-12-14T11:00", use("2026-12-14T10:00", "2026-12-14T10:50")))
        assertEquals("overdue comes at once", at("2026-12-14T12:00") + SECOND,
            Engine.next(stretch, world("2026-12-14T12:00", stretch, phone = listOf(use("2026-12-14T10:00", "2026-12-14T12:00")))).at)
    }

    @Test fun useAcrossMidnightAndOutsideTheTimes() {
        val late = listOf(use("2026-12-13T23:30", "2026-12-14T00:10"))
        assertEquals("2026-12-14T00:30 2026-12-14 null", next(stretch, world("2026-12-14T00:10", stretch, phone = late)))
        assertEquals("counts across midnight before it", "2026-12-14T00:30 2026-12-14 null",
            next(stretch, world("2026-12-13T23:40", stretch, phone = listOf(use("2026-12-13T23:30", "2026-12-13T23:40")))))
        val office = stretch.copy(`when` = When.Interval(60, During.PHONE, "09:00", "18:00"))
        val morning = listOf(use("2026-12-14T08:00", "2026-12-14T09:20"))
        assertEquals("before 09:00 nothing counts", "2026-12-14T10:00 2026-12-14 null", next(office, world("2026-12-14T09:20", office, phone = morning)))
        assertEquals("already asked before 09:00", "2026-12-14T10:00 2026-12-14 null", next(office, world("2026-12-14T08:30", office, phone = morning)))
        val evening = listOf(use("2026-12-14T17:30", "2026-12-14T17:40"))
        assertEquals("not enough time left", "null null needs_use", next(office, world("2026-12-14T17:40", office, phone = evening)))
        val end = listOf(use("2026-12-14T17:00", "2026-12-14T18:00"))
        assertEquals("on the last minute", fire("2026-12-14"), decide(office, "2026-12-14", world("2026-12-14T18:00", office, phone = end), locked = false))
        assertEquals("a skipped day", "null null needs_use", next(stretch.copy(skipDate = "2026-12-14"), world("2026-12-14T09:20", stretch, phone = morning)))
    }

    @Test fun laptopArrivesLate() {
        val rule = stretch.copy(`when` = When.Interval(60, During.LAPTOP))
        val beats = listOf(use("2026-12-14T10:00", "2026-12-14T10:55"))
        assertEquals("4 minutes old", "2026-12-14T11:04 2026-12-14 null", next(rule, world("2026-12-14T10:59", rule, laptop = beats)))
        assertEquals("not there yet", later("2026-12-14T11:06", "2026-12-14"),
            decide(rule, "2026-12-14", world("2026-12-14T11:01", rule, laptop = beats)))
        assertEquals("closed", "null null needs_use", next(rule, world("2026-12-14T11:02", rule, laptop = beats)))
        assertEquals("the phone doesn't matter", "null null needs_use", next(rule, world("2026-12-14T11:02", rule, phone = listOf(use("2026-12-14T09:00", "2026-12-14T11:02")))))
    }

    @Test fun mutedAndMissingEverythingNeverThrows() {
        val world = World(0, KOLKATA, emptyList(), null)
        for (whenPart in listOf(When.Time("06:30"), sleep, When.Event(5), When.Interval(5), When.Interval(5, During.PHONE), When.Window("01:00", "02:00"))) {
            for (repeat in listOf(Repeat.Daily, Repeat.Weekdays, Repeat.Monthly(31), Repeat.Once("1969-01-01"), Repeat.Once("nonsense"))) {
                val rule = rule(whenPart, if (whenPart is When.Window) How.Mute else notify, repeat)
                assertNotNull(Engine.next(rule, world))
                assertNotNull(Engine.decide(rule, day("1970-01-01"), world, true))
            }
        }
        assertTrue(Engine.mutedBy(world) == null)
    }
}
