package dev.clockit.app.alarm

import dev.clockit.app.Phone
import dev.clockit.app.ZONE
import dev.clockit.app.alarm
import dev.clockit.app.at
import dev.clockit.app.minutes
import dev.clockit.app.notify
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Decision
import dev.clockit.core.During
import dev.clockit.core.How
import dev.clockit.core.Interval
import dev.clockit.core.Next
import dev.clockit.core.Repeat
import dev.clockit.core.Rule
import dev.clockit.core.Until
import dev.clockit.core.When
import dev.clockit.core.World
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class SchedulerTest {
    private val sleep = When.Sleep(480, "06:00", "09:00")
    private fun use(from: String, to: String) = Interval(at(from), at(to))

    @Test fun `an alarm is set as an alarm clock and a reminder isn't`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"), notify("n", "08:00"), alarm("off", enabled = false))
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        assertTrue(phone.alarms.rule("a")!!.rings)
        assertEquals(at("2026-12-14T08:00"), phone.alarms.rule("n")!!.at)
        assertFalse(phone.alarms.rule("n")!!.rings)
        assertNull(phone.alarms.rule("off"))
    }

    @Test fun `it rings, is reported, and is set for the next day`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(alarm("a", title = "Up"))
        phone.until("2026-12-14T07:00")
        assertEquals(listOf("Up"), phone.ringer.ringing.map { it.title })
        assertEquals(at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
        phone.scheduler.dismiss()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(listOf("rang a", "dismissed a"), phone.reports())
        assertTrue(phone.store.dao.rings().isEmpty())
    }

    @Test fun `going off twice rings once`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        val payload = phone.alarms.rule("a")!!.payload!!
        phone.until("2026-12-14T07:00")
        phone.scheduler.dismiss()
        phone.scheduler.goOff(payload)
        assertTrue(phone.ringer.ringing.isEmpty())
    }

    @Test fun `a deleted rule doesn't ring`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"), alarm("b"))
        val payload = phone.alarms.rule("a")!!.payload!!
        phone.rules(alarm("b"), rev = 2)
        assertNull(phone.alarms.rule("a"))
        phone.device.now = at("2026-12-14T07:00")
        phone.scheduler.goOff(payload)
        assertTrue(phone.ringer.ringing.none { it.ruleId == "a" })
    }

    @Test fun `a sleep alarm is worked out again when it goes off`() = runBlocking {
        val phone = Phone("2026-12-13T23:59")
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        phone.rules(alarm("s", whenPart = sleep))
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("s")!!.at)
        // Used again until half past midnight, which nothing on the phone noticed.
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-14T00:30"))
        phone.until("2026-12-14T07:30")
        assertEquals(1, phone.sources.laptopAsked)
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(at("2026-12-14T08:30"), phone.alarms.rule("s")!!.at)
        phone.until("2026-12-14T08:30")
        assertEquals(1, phone.ringer.ringing.size)
        assertEquals(at("2026-12-14T00:30"), phone.ringer.ringing[0].asleepSince)
    }

    @Test fun `fresh laptop activity counts, and none is no reason not to ring`() = runBlocking {
        val phone = Phone("2026-12-13T23:59")
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        phone.sources.onLaptop = {
            phone.store.putLaptopUse(listOf(use("2026-12-13T23:30", "2026-12-14T00:00")))
            // What arrives with it sets the alarms again. That must not get in the way.
            phone.scheduler.rearm()
        }
        phone.rules(alarm("s", whenPart = sleep))
        phone.until("2026-12-14T07:10")
        assertEquals(at("2026-12-14T08:00"), phone.alarms.rule("s")!!.at)
        phone.sources.onLaptop = { throw java.io.IOException("no network") }
        phone.until("2026-12-14T08:00")
        assertEquals(1, phone.ringer.ringing.size)
    }

    @Test fun `a time alarm doesn't ask for laptop activity`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.until("2026-12-14T07:00")
        assertEquals(0, phone.sources.laptopAsked)
    }

    @Test fun `a change during the day doesn't make a sleep alarm ring twice`() = runBlocking {
        val phone = Phone("2026-12-13T23:59")
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        phone.rules(alarm("s", whenPart = sleep))
        phone.until("2026-12-14T07:00")
        phone.scheduler.dismiss()
        phone.rules(alarm("s", whenPart = sleep.copy(afterMin = 540, notAfter = "11:00"), version = 2), rev = 2)
        phone.until("2026-12-14T12:00")
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals("2026-12-15", phone.store.dao.armed("s")!!.date)
    }

    @Test fun `an alarm moved to the evening after it rang rings again`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.until("2026-12-14T07:00")
        phone.scheduler.dismiss()
        phone.rules(alarm("a", title = "New name", version = 2), rev = 2)
        assertEquals(at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
        phone.rules(alarm("a", "21:00", version = 3), rev = 3)
        assertEquals(at("2026-12-14T21:00"), phone.alarms.rule("a")!!.at)
    }

    // A bug must never swallow an alarm

    private open class Broken : Brain {
        override fun decide(rule: Rule, date: LocalDate, world: World, phoneLocked: Boolean): Decision = error("a bug")
    }

    @Test fun `it rings when the engine throws, and only once`() = runBlocking {
        val phone = Phone(brain = Broken())
        phone.rules(alarm("a", title = "Up", snooze = 5))
        phone.until("2026-12-14T07:00")
        assertEquals(listOf("Up"), phone.ringer.ringing.map { it.title })
        assertEquals(5, phone.ringer.ringing[0].snoozeMin)
        assertEquals(at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
        assertEquals(1, phone.ringer.started)
    }

    @Test fun `it rings when an Error is thrown and the time can't be worked out either`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.restart(object : Brain {
            override fun next(rule: Rule, world: World): Next = throw NotImplementedError()
            override fun decide(rule: Rule, date: LocalDate, world: World, phoneLocked: Boolean): Decision = throw StackOverflowError()
        })
        assertEquals("what was known stays set", at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        phone.until("2026-12-14T07:00")
        assertEquals(1, phone.ringer.ringing.size)
        assertTrue("looked at again later", phone.alarms.set.containsKey(Slot.Check))
    }

    @Test fun `it rings when deciding hangs`() = runBlocking {
        val phone = Phone(patience = 300)
        phone.rules(alarm("s", whenPart = sleep))
        phone.sources.onLaptop = { CompletableDeferred<Unit>().await() }
        phone.until("2026-12-14T09:00")
        assertEquals(1, phone.ringer.ringing.size)
    }

    @Test fun `it rings when the database is gone`() = runBlocking {
        val phone = Phone(patience = 2_000)
        phone.rules(alarm("a", title = "Up"))
        val payload = phone.alarms.rule("a")!!.payload!!
        phone.db.close()
        phone.device.now = at("2026-12-14T07:00")
        phone.scheduler.goOff(payload)
        assertEquals(listOf("Up"), phone.ringer.ringing.map { it.title })
        // And can be answered.
        phone.scheduler.snooze()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(at("2026-12-14T07:10"), phone.alarms.set[Slot.Snooze]!!.at)
    }

    @Test fun `a broken notification doesn't keep alarms from being set`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.until("2026-12-14T07:00")
        phone.scheduler.snooze()
        phone.notices.broken = true
        phone.rules(alarm("a"), alarm("b", "07:05"), rev = 2)
        assertEquals(at("2026-12-14T07:05"), phone.alarms.rule("b")!!.at)
        assertEquals("the snooze stays", at("2026-12-14T07:10"), phone.alarms.set[Slot.Snooze]!!.at)
    }

    @Test fun `a reminder is shown when the engine throws`() = runBlocking {
        val phone = Phone(brain = Broken())
        phone.rules(notify("n"))
        phone.until("2026-12-14T07:00")
        assertEquals(listOf("n"), phone.notices.shown.map { it.title })
        assertTrue(phone.ringer.ringing.isEmpty())
    }

    // Reboots

    @Test fun `a reboot sets everything again`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"), notify("n", "08:00"))
        phone.restart()
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        assertEquals(at("2026-12-14T08:00"), phone.alarms.rule("n")!!.at)
    }

    @Test fun `before the first unlock it works with what was last read`() = runBlocking {
        val phone = Phone("2026-12-13T23:59")
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        phone.rules(alarm("s", whenPart = sleep))
        phone.device.open = false
        phone.sources.phone = null
        phone.restart()
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("s")!!.at)
        phone.until("2026-12-14T07:00")
        assertEquals(1, phone.ringer.ringing.size)
        assertEquals("no network before the first unlock", 0, phone.sources.laptopAsked)
    }

    @Test fun `up to ten minutes late it rings at boot`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.device.now = at("2026-12-14T07:09")
        phone.restart()
        phone.until("2026-12-14T07:09")
        assertEquals(1, phone.ringer.ringing.size)
        assertTrue(phone.notices.missed.isEmpty())
    }

    @Test fun `later than that it was missed, and a notification says so`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(alarm("a", title = "Up"))
        phone.device.now = at("2026-12-14T07:11")
        phone.restart()
        phone.until("2026-12-14T07:11")
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(listOf("Up"), phone.notices.missed)
        assertEquals(listOf("missed a"), phone.reports())
        assertEquals(at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
    }

    @Test fun `a sleep alarm whose old time passed while the phone was off still rings at its real time`() = runBlocking {
        val phone = Phone("2026-12-13T22:45")
        phone.store.setPaired()
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-14T00:30"))
        phone.rules(alarm("s", whenPart = sleep))
        assertEquals("in use until now, as far as was known", at("2026-12-14T06:45"), phone.alarms.rule("s")!!.at)
        // Off from shortly before to half an hour after that.
        phone.device.now = at("2026-12-14T07:15")
        phone.restart()
        phone.until("2026-12-14T08:29")
        assertTrue(phone.ringer.ringing.isEmpty())
        assertTrue(phone.notices.missed.isEmpty())
        phone.until("2026-12-14T08:30")
        assertEquals(1, phone.ringer.ringing.size)
        assertEquals(listOf("rang s"), phone.reports())
    }

    @Test fun `the same for an event that moved to a later time`() = runBlocking {
        val phone = Phone()
        fun event(from: String) = CalendarEvent("1", "", at(from), at(from) + minutes(30))
        phone.store.putEvents(listOf(event("2026-12-14T08:00")))
        phone.rules(alarm("e", whenPart = When.Event(60)))
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("e")!!.at)
        phone.store.putEvents(listOf(event("2026-12-14T11:00")))
        phone.device.now = at("2026-12-14T07:30")
        phone.restart()
        phone.until("2026-12-14T10:00")
        assertEquals(1, phone.ringer.ringing.size)
        assertTrue(phone.notices.missed.isEmpty())
    }

    @Test fun `a new time zone that jumps over an alarm doesn't swallow it`() = runBlocking {
        val hourAhead = java.time.ZoneId.of("GMT+06:30")
        val phone = Phone("2026-12-14T06:30")
        phone.store.setPaired()
        phone.rules(alarm("a"), alarm("skipped", skip = "2026-12-14"))
        phone.device.zone = hourAhead
        phone.scheduler.startOver()
        assertEquals("half past seven there", listOf("a"), phone.notices.missed)
        assertEquals(listOf("missed a"), phone.reports())
        phone.scheduler.startOver()
        assertEquals("said once", 1, phone.notices.missed.size)
        // Only a short visit of the network's clock: it's half past six again.
        phone.device.zone = ZONE
        phone.scheduler.startOver()
        phone.until("2026-12-14T07:00")
        assertEquals(listOf("a"), phone.ringer.ringing.map { it.ruleId })
    }

    @Test fun `an alarm that a new time zone passed by a few minutes rings`() = runBlocking {
        val phone = Phone("2026-12-14T06:05")
        phone.rules(alarm("a"))
        phone.device.zone = java.time.ZoneId.of("GMT+06:30")
        phone.scheduler.startOver()
        phone.until("2026-12-14T06:05")
        assertEquals(1, phone.ringer.ringing.size)
        assertTrue(phone.notices.missed.isEmpty())
    }

    /** Android starts the process to deliver the alarm. The application sets all alarms while the receiver deals with this one. */
    @Test fun `a process started by the alarm itself rings exactly once`() = runBlocking {
        repeat(20) { round ->
            val phone = Phone()
            phone.store.setPaired()
            phone.rules(alarm("a"))
            val payload = phone.alarms.rule("a")!!.payload!!
            phone.newProcess()
            phone.device.now = at("2026-12-14T07:00")
            val works = listOf<suspend () -> Unit>({ phone.scheduler.startOver() }, { phone.scheduler.goOff(payload) })
            when (round % 4) {
                0 -> works.forEach { it() }
                1 -> works.reversed().forEach { it() }
                2 -> works.map { async(Dispatchers.Default) { it() } }.awaitAll()
                else -> works.reversed().map { async(Dispatchers.Default) { it() } }.awaitAll()
            }
            assertEquals("round $round", listOf("a"), phone.ringer.ringing.map { it.ruleId })
            // Setting the alarms may have made Android deliver this one again.
            phone.scheduler.goOff(payload)
            assertEquals("round $round", 1, phone.ringer.started)
            phone.scheduler.dismiss()
            phone.scheduler.goOff(payload)
            assertTrue("round $round", phone.ringer.ringing.isEmpty())
            assertEquals("round $round", listOf("rang a", "dismissed a"), phone.reports())
            assertEquals("round $round", at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
            phone.db.close()
        }
    }

    // Snoozing and ringing

    @Test fun `a snooze survives a reboot`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(alarm("a", title = "Up"))
        phone.until("2026-12-14T07:00")
        phone.scheduler.snooze()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(at("2026-12-14T07:10"), phone.alarms.set[Slot.Snooze]!!.at)
        assertEquals(1, phone.notices.snoozed.size)
        phone.device.now += minutes(3)
        phone.restart()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(at("2026-12-14T07:10"), phone.alarms.set[Slot.Snooze]!!.at)
        phone.until("2026-12-14T07:10")
        assertEquals(listOf("Up"), phone.ringer.ringing.map { it.title })
        phone.scheduler.dismiss()
        assertEquals(listOf("rang a", "snoozed a", "dismissed a"), phone.reports())
        assertNull(phone.alarms.set[Slot.Snooze])
    }

    @Test fun `a second snooze doesn't put off the first`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a", snooze = 10), alarm("b", "07:05", snooze = 60))
        phone.until("2026-12-14T07:00")
        phone.scheduler.snooze()
        phone.until("2026-12-14T07:05")
        assertEquals(listOf("b"), phone.ringer.ringing.map { it.ruleId })
        phone.scheduler.snooze()
        assertEquals(at("2026-12-14T07:10"), phone.alarms.set[Slot.Snooze]!!.at)
        phone.until("2026-12-14T07:10")
        assertEquals(listOf("a"), phone.ringer.ringing.map { it.ruleId })
        phone.scheduler.dismiss()
        phone.until("2026-12-14T08:05")
        assertEquals(listOf("b"), phone.ringer.ringing.map { it.ruleId })
    }

    @Test fun `a snooze that can't be written down still rings again`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a", title = "Up"))
        phone.until("2026-12-14T07:00")
        // As on a phone whose storage is full.
        phone.db.openHelper.writableDatabase.execSQL("PRAGMA query_only = 1")
        phone.scheduler.snooze()
        assertTrue(phone.ringer.ringing.isEmpty())
        phone.until("2026-12-14T07:10")
        assertEquals(listOf("Up"), phone.ringer.ringing.map { it.title })
    }

    @Test fun `a snooze can be taken back`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a"))
        phone.until("2026-12-14T07:00")
        phone.scheduler.snooze()
        phone.scheduler.dismissSnoozed()
        assertNull(phone.alarms.set[Slot.Snooze])
        phone.until("2026-12-14T07:30")
        assertTrue(phone.ringer.ringing.isEmpty())
    }

    @Test fun `switching a rule off ends its snooze, and so does deleting it`() = runBlocking {
        for (after in listOf(listOf(alarm("a", enabled = false, version = 2)), emptyList())) {
            val phone = Phone()
            phone.rules(alarm("a"))
            phone.until("2026-12-14T07:00")
            phone.scheduler.snooze()
            phone.rules(*after.toTypedArray(), rev = 2)
            assertNull(phone.alarms.set[Slot.Snooze])
            assertTrue(phone.notices.snoozed.isEmpty())
            phone.until("2026-12-14T08:00")
            assertTrue(phone.ringer.ringing.isEmpty())
            phone.db.close()
        }
    }

    @Test fun `switching a rule off ends its repetitions, unless it's a one-time rule`() = runBlocking {
        for (repeat in listOf(Repeat.Daily, Repeat.Once("2026-12-14"))) {
            val phone = Phone()
            val rule = notify("n", how = How.Notify(null, 5, Until.DISMISSED)).copy(repeat = repeat)
            phone.rules(rule)
            phone.until("2026-12-14T07:00")
            phone.rules(rule.copy(enabled = false, version = 2), rev = 2)
            phone.until("2026-12-14T07:05")
            assertEquals(if (repeat == Repeat.Daily) 1 else 2, phone.notices.shown.size)
            phone.db.close()
        }
    }

    @Test fun `a one-time alarm that turned itself off can still be snoozed`() = runBlocking {
        val phone = Phone()
        val once = Repeat.Once("2026-12-14")
        phone.rules(alarm("a", repeat = once))
        phone.until("2026-12-14T07:00")
        assertEquals("finished", phone.store.dao.armed("a")!!.note)
        phone.scheduler.snooze()
        phone.rules(alarm("a", repeat = once, enabled = false, version = 2), rev = 2)
        phone.until("2026-12-14T07:10")
        assertEquals(1, phone.ringer.ringing.size)
    }

    @Test fun `it goes on ringing after the process died, but not forever`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a", stop = 10))
        phone.until("2026-12-14T07:00")
        phone.device.now += minutes(4)
        phone.restart()
        assertEquals(1, phone.ringer.ringing.size)
        phone.device.now += minutes(7)
        phone.restart()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(listOf("a"), phone.notices.missed)
    }

    @Test fun `nobody answers`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(alarm("a"))
        phone.until("2026-12-14T07:00")
        phone.scheduler.nobodyAnswered()
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(listOf("rang a", "missed a"), phone.reports())
        assertEquals(listOf("a"), phone.notices.missed)
    }

    @Test fun `two alarms in the same minute ring as one`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(alarm("a", title = "Gym", snooze = 5), alarm("b", title = "Bus", snooze = 10, stop = 20))
        phone.until("2026-12-14T07:00")
        val shown = PhoneRinger.shown(phone.ringer.ringing)!!
        assertEquals(setOf("Gym", "Bus"), shown.titles.toSet())
        assertEquals(5, shown.snoozeMin)
        assertEquals(20, shown.stopAfterMin)
        phone.scheduler.snooze()
        phone.until("2026-12-14T07:05")
        assertEquals(2, phone.ringer.ringing.size)
        phone.scheduler.dismiss()
        assertEquals(setOf("dismissed a", "dismissed b"), phone.reports().takeLast(2).toSet())
    }

    // The two wake alarms

    @Test fun `one wake alarm a morning`() = runBlocking {
        val phone = Phone("2026-12-13T23:59")
        phone.store.setPaired()
        phone.sources.phone = listOf(use("2026-12-13T20:00", "2026-12-13T23:00"))
        phone.store.putEvents(listOf(CalendarEvent("1", "Standup", at("2026-12-14T09:00"), at("2026-12-14T09:15"))))
        phone.rules(alarm("s", whenPart = sleep), alarm("e", whenPart = When.Event(60)))
        assertEquals(at("2026-12-14T08:00"), phone.alarms.rule("e")!!.at)
        phone.until("2026-12-14T07:00")
        assertEquals(listOf("s"), phone.ringer.ringing.map { it.ruleId })
        phone.scheduler.dismiss()
        phone.until("2026-12-14T08:59")
        assertTrue(phone.ringer.ringing.isEmpty())
        assertEquals(listOf("rang s", "dismissed s"), phone.reports())
        assertNull(phone.store.dao.armed("e")!!.at)
    }

    // Reminders

    private val nagging = How.Notify("Phone away", 10, Until.PHONE_LOCKED)

    @Test fun `a repeating reminder comes back until the phone is locked`() = runBlocking {
        val phone = Phone()
        phone.device.locked = false
        phone.sources.phone = listOf(use("2026-12-14T06:00", "2026-12-14T12:00"))
        phone.rules(notify("n", how = nagging))
        phone.until("2026-12-14T07:20")
        assertEquals(3, phone.notices.shown.size)
        // Swiping it away isn't locking the phone.
        phone.scheduler.notificationDismissed(phone.notices.shown.last())
        // Locked for a moment and in use again: that was it.
        phone.sources.phone = listOf(use("2026-12-14T06:00", "2026-12-14T07:22"), use("2026-12-14T07:25", "2026-12-14T12:00"))
        phone.until("2026-12-14T08:00")
        assertEquals(3, phone.notices.shown.size)
        assertEquals(listOf("n"), phone.notices.cleared)
        assertTrue(phone.store.dao.nags().isEmpty())
    }

    @Test fun `nothing is shown when the phone is locked already`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        phone.rules(notify("n", how = nagging))
        phone.until("2026-12-14T08:00")
        assertTrue(phone.notices.shown.isEmpty())
        assertEquals(listOf("suppressed n phone_locked"), phone.reports())
    }

    @Test fun `dismissing ends a reminder that waits for it, also after a reboot`() = runBlocking {
        val phone = Phone()
        phone.rules(notify("n", how = How.Notify(null, 5, Until.DISMISSED)))
        phone.until("2026-12-14T07:05")
        assertEquals(2, phone.notices.shown.size)
        phone.restart()
        phone.until("2026-12-14T07:10")
        assertEquals(1, phone.notices.shown.size)
        phone.scheduler.notificationDismissed(phone.notices.shown.last())
        phone.until("2026-12-14T08:00")
        assertEquals(1, phone.notices.shown.size)
    }

    @Test fun `a reminder stops after 24 times`() = runBlocking {
        val phone = Phone()
        phone.rules(notify("n", how = How.Notify(null, 1, Until.DISMISSED)))
        phone.until("2026-12-14T09:00")
        assertEquals(24, phone.notices.shown.size)
    }

    @Test fun `quiet time silences reminders but not alarms`() = runBlocking {
        val phone = Phone()
        phone.store.setPaired()
        val quiet = Rule("q", 1, title = "Quiet", `when` = When.Window("06:30", "07:30"), how = How.Mute)
        phone.rules(quiet, alarm("a"), notify("n"), notify("later", "08:00"))
        assertNull("a window needs no alarm of its own", phone.alarms.rule("q"))
        phone.until("2026-12-14T08:00")
        assertEquals(1, phone.ringer.ringing.size)
        assertEquals(listOf("later"), phone.notices.shown.map { it.title })
        assertTrue("suppressed n muted" in phone.reports())
        assertEquals("the next one, not this morning's", at("2026-12-15T06:30"), phone.store.dao.armed("q")!!.at)
    }

    @Test fun `phone use is counted without watching the screen`() = runBlocking {
        val phone = Phone("2026-12-14T09:00")
        val every = When.Interval(60, During.PHONE)
        phone.rules(notify("i", whenPart = every))
        assertEquals("needs_use", phone.store.dao.armed("i")!!.note)
        assertTrue(phone.alarms.set.containsKey(Slot.Check))
        phone.sources.phone = listOf(use("2026-12-14T09:10", "2026-12-14T10:30"))
        phone.device.locked = false
        phone.until("2026-12-14T10:30")
        assertEquals(1, phone.notices.shown.size)
        assertTrue(phone.alarms.set.values.none { it.at <= phone.device.now })
    }

    // One-time rules, skipping, permissions

    @Test fun `a one-time alarm that arrives after its time is announced once`() = runBlocking {
        val phone = Phone("2026-12-14T08:20")
        phone.store.setPaired()
        val late = alarm("a", "08:00", title = "Call", repeat = Repeat.Once("2026-12-14"))
        phone.rules(late)
        assertEquals(listOf("Call"), phone.notices.late)
        assertEquals(listOf("missed a too_late"), phone.reports())
        phone.rules(late.copy(version = 2, enabled = false), rev = 2)
        phone.restart()
        assertTrue(phone.notices.late.isEmpty())
        assertEquals(1, phone.reports().size)
    }

    @Test fun `a skipped day is passed over and then forgotten`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a", skip = "2026-12-14"))
        assertEquals(at("2026-12-15T07:00"), phone.alarms.rule("a")!!.at)
        assertTrue(phone.store.dao.ops().isEmpty())
        phone.device.now = at("2026-12-15T00:01")
        phone.scheduler.rearm()
        phone.scheduler.rearm()
        assertEquals(1, phone.store.dao.ops().size)
        assertNull(phone.store.rules()[0].skipDate)
    }

    @Test fun `without exact alarms it still gets set, and the server hears why it may be late`() = runBlocking {
        val phone = Phone()
        phone.alarms.exact = false
        phone.rules(alarm("a"))
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        assertEquals("no_exact_alarms", phone.scheduler.armedMessage().rules[0].next.note)
    }

    @Test fun `what the server hears is what is set`() = runBlocking {
        val phone = Phone()
        phone.rules(alarm("a", version = 7), rev = 42)
        val armed = phone.scheduler.armedMessage()
        assertEquals(42L, armed.rev)
        assertEquals(7, armed.rules[0].version)
        assertEquals(Next(at("2026-12-14T07:00"), LocalDate.of(2026, 12, 14), null), armed.rules[0].next)
    }

    @Test fun `chores keep their time`() {
        val settings = dev.clockit.core.Settings(calendarCheck = "22:00", weeklyReport = true)
        val times = Chores.times(at("2026-12-14T23:59"), ZONE, settings)
        assertEquals(at("2026-12-15T23:59"), times[Chores.SUMMARY])
        assertEquals(at("2026-12-15T04:05"), times[Chores.DAY_END])
        assertEquals(at("2026-12-15T22:00"), times[Chores.CALENDAR])
        assertEquals(at("2026-12-20T19:00"), times[Chores.WEEKLY])
        assertNull(Chores.times(at("2026-12-14T23:59"), ZONE, settings.copy(calendarCheck = null))[Chores.CALENDAR])
    }
}
