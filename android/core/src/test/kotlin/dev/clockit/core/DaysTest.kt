package dev.clockit.core

import dev.clockit.core.UsageEvent.Type.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class DaysTest {
    private val date = day("2026-12-13")

    /** "13T21:00 UNLOCK", "13T21:00:30 APP_FRONT youtube": days of December 2026. */
    private fun events(vararg lines: String, month: String = "2026-12", zone: ZoneId = KOLKATA) = lines.map {
        val (time, type, pkg) = "$it ".split(' ')
        UsageEvent(at("$month-$time", zone), UsageEvent.Type.valueOf(type), pkg.ifEmpty { null })
    }

    private fun uses(vararg uses: String) = uses.map { val (from, to) = it.split(' '); use("2026-12-$from", "2026-12-$to") }
    private fun activity(now: String, vararg lines: String) = Days.activity(events(*lines), at("2026-12-$now"))
    private fun facts(now: String, vararg lines: String) =
        Days.facts(date, KOLKATA, events(*lines), at("2026-12-$now"), setOf("launcher", "clockit")) { it.replaceFirstChar(Char::uppercase) }
    private fun DayFacts.minutes() = apps.associate { it.pkg to it.ms / MINUTE }

    // Activity

    @Test fun unlockToLock() {
        assertEquals("until the screen goes off", uses("13T21:00 13T23:11"), activity("14T07:00", "13T20:59 SCREEN_ON", "13T21:00 UNLOCK", "13T23:11 SCREEN_OFF", "13T23:12 LOCK"))
        assertEquals("the screen lights up without an unlock", uses("13T21:00 13T23:12"),
            activity("14T07:00", "13T21:00 UNLOCK", "13T23:12 LOCK", "14T03:00 SCREEN_ON", "14T03:01 SCREEN_OFF"))
        assertEquals("nothing", uses(), activity("14T07:00"))
        assertEquals("events come in any order", uses("13T21:00 13T23:12"), activity("14T07:00", "13T23:12 LOCK", "13T21:00 UNLOCK"))
    }

    @Test fun stillUnlocked() {
        assertEquals(uses("13T21:00 13T23:20"), activity("13T23:20", "13T21:00 UNLOCK"))
        assertEquals("what comes after now isn't known", uses("13T21:00 13T23:20"), activity("13T23:20", "13T21:00 UNLOCK", "13T23:30 LOCK"))
        assertEquals("screen off, no lock yet", uses("13T21:00 13T23:10"), activity("13T23:20", "13T21:00 UNLOCK", "13T23:10 SCREEN_OFF"))
        assertEquals("on again before it locked", uses("13T21:00 13T23:10", "13T23:11 13T23:20"),
            activity("13T23:20", "13T21:00 UNLOCK", "13T23:10 SCREEN_OFF", "13T23:11 SCREEN_ON", "13T23:11 APP_FRONT chrome"))
        assertEquals("unlocked since before the first event", uses("13T20:00 13T21:00"), activity("13T23:20", "13T20:00 APP_FRONT chrome", "13T21:00 LOCK"))
    }

    @Test fun lostLockEvent() {
        assertEquals(uses("13T21:00 13T23:00", "14T07:00 14T07:10"),
            activity("14T07:30", "13T21:00 UNLOCK", "13T23:00 SCREEN_OFF", "14T03:00 SCREEN_ON", "14T03:01 SCREEN_OFF", "14T07:00 UNLOCK", "14T07:10 LOCK"))
        assertEquals("an app that comes to the front in the dark", uses("13T21:00 13T23:00", "14T07:00 14T07:10"),
            activity("14T07:30", "13T21:00 UNLOCK", "13T23:00 SCREEN_OFF", "13T23:01 APP_FRONT music", "14T07:00 UNLOCK", "14T07:10 LOCK"))
        assertEquals("a second unlock in the middle", uses("13T21:00 13T23:00"), activity("14T07:30", "13T21:00 UNLOCK", "13T21:30 UNLOCK", "13T23:00 LOCK"))
    }

    @Test fun rebootInTheMiddle() {
        assertEquals(uses("13T21:00 13T22:00", "13T22:05 13T23:00"),
            activity("14T07:00", "13T21:00 UNLOCK", "13T22:00 SHUTDOWN", "13T22:02 STARTUP", "13T22:05 UNLOCK", "13T23:00 LOCK"))
        assertEquals("battery died", uses("13T21:00 13T21:40", "13T22:05 13T23:00"),
            activity("14T07:00", "13T21:00 UNLOCK", "13T21:40 APP_FRONT chrome", "13T22:02 STARTUP", "13T22:05 UNLOCK", "13T23:00 LOCK"))
        assertEquals("off before the shutdown", uses("13T21:00 13T21:40"),
            activity("14T07:00", "13T21:00 UNLOCK", "13T21:40 SCREEN_OFF", "13T22:02 SHUTDOWN", "13T22:03 STARTUP"))
    }

    @Test fun lockedInBetween() {
        val lines = events("13T21:00 UNLOCK", "13T21:30 SCREEN_OFF", "13T21:30:03 SCREEN_ON", "13T21:30:03 APP_FRONT chrome", "13T22:00 SCREEN_OFF", "13T22:01 LOCK", "13T22:10 UNLOCK")
        fun locked(since: String, now: String) = Days.lockedSince(at("2026-12-$since"), lines, at("2026-12-$now"))
        assertEquals("only dark for a moment", false, locked("13T21:20", "13T21:50"))
        assertEquals(true, locked("13T21:20", "13T22:20"))
        assertEquals(false, locked("13T22:15", "13T22:20"))
    }

    // Without a lock screen

    @Test fun noLockScreen() {
        val lines = arrayOf(
            "13T21:00 SCREEN_ON", "13T21:00 APP_FRONT launcher", "13T21:02 APP_FRONT youtube", "13T23:12 SCREEN_OFF",
            "14T03:00 SCREEN_ON", "14T03:01 SCREEN_OFF", // a notification
            "14T07:30 SCREEN_ON", "14T07:30:20 APP_FRONT chrome",
        )
        assertEquals(uses("13T21:00 13T23:12", "14T07:30 14T07:40"), activity("14T07:40", *lines))
        assertEquals("sleep start", at("2026-12-13T23:12"), Engine.sleepStart(at("2026-12-14T07:00"), activity("14T07:00", *lines), emptyList()))
        assertEquals("only notifications", uses(), activity("14T07:40", "13T21:00 SCREEN_ON", "13T21:01 SCREEN_OFF", "14T03:00 SCREEN_ON", "14T03:01 SCREEN_OFF"))
        assertEquals("the app is reported a moment before the screen", uses("13T21:00:01 13T21:10"),
            activity("14T07:40", "13T20:00 SCREEN_OFF", "13T21:00 APP_FRONT chrome", "13T21:00:01 SCREEN_ON", "13T21:10 SCREEN_OFF"))
        assertEquals("or long before", uses(), activity("14T07:40", "13T20:00 SCREEN_OFF", "13T20:30 APP_FRONT music", "13T21:00 SCREEN_ON", "13T21:10 SCREEN_OFF"))
    }

    @Test fun noLockScreenCountsUses() {
        val facts = facts("14T12:00", "13T07:00 SCREEN_ON", "13T07:00 APP_FRONT chrome", "13T07:10 SCREEN_OFF", "13T07:11 SCREEN_ON", "13T07:11 APP_FRONT chrome", "13T07:20 SCREEN_OFF",
            "13T12:00 SCREEN_ON", "13T12:01 SCREEN_OFF", "13T23:00 SCREEN_ON", "13T23:00 APP_FRONT chrome", "13T23:30 SCREEN_OFF")
        assertEquals(3, facts.unlocks)
        assertEquals(at("2026-12-13T07:00"), facts.firstUnlock)
        assertEquals(at("2026-12-13T23:30"), facts.lastLock)
        assertEquals(19 * MINUTE, facts.first30MinMs)
        assertNull("in use now", facts("13T07:05", "13T07:00 SCREEN_ON", "13T07:00 APP_FRONT chrome").lastLock)
    }

    @Test fun rebootWithoutALockScreen() {
        assertEquals(uses("13T21:00 13T22:00", "13T22:03 13T22:30", "13T23:00 13T23:05"),
            activity("14T07:00", "13T21:00 SCREEN_ON", "13T21:00 APP_FRONT chrome", "13T22:00 SHUTDOWN", "13T22:02 STARTUP", "13T22:03 APP_FRONT launcher", "13T22:30 SCREEN_OFF",
                "13T23:00 SCREEN_ON", "13T23:00 APP_FRONT chrome", "13T23:05 SCREEN_OFF"))
        assertEquals("with one, an app in front after a restart is no use", uses("13T21:00 13T22:00"),
            activity("14T07:00", "13T21:00 UNLOCK", "13T22:00 LOCK", "14T02:00 SHUTDOWN", "14T02:01 STARTUP", "14T02:02 APP_FRONT home", "14T02:03 SCREEN_OFF"))
    }

    @Test fun lockScreenTurnedOff() {
        // Unlocked at 20:00 for the last time, then the lock screen was turned off
        val lines = arrayOf(
            "13T19:00 UNLOCK", "13T19:10 LOCK", "13T20:00 UNLOCK", "13T20:01 APP_FRONT settings", "13T20:30 SCREEN_OFF",
            "13T22:00 SCREEN_ON", "13T22:00 APP_FRONT youtube", "13T23:00 SCREEN_OFF", "13T23:10 SCREEN_ON", "13T23:10 APP_FRONT youtube", "13T23:12 SCREEN_OFF",
            "14T03:00 SCREEN_ON", "14T03:01 SCREEN_OFF", "14T07:00 SCREEN_ON", "14T07:00 APP_FRONT chrome",
        )
        assertEquals(uses("13T19:00 13T19:10", "13T20:00 13T20:30", "13T22:00 13T23:00", "13T23:10 13T23:12", "14T07:00 14T07:30"), activity("14T07:30", *lines))
        assertEquals("the night isn't one long use", at("2026-12-13T23:12"), Engine.sleepStart(at("2026-12-14T06:00"), activity("14T06:00", *lines), emptyList()))
        assertEquals(4, facts("14T07:30", *lines).unlocks)
        val reboot = arrayOf("13T20:00 UNLOCK", "13T20:30 SCREEN_OFF", "13T23:00 SHUTDOWN", "13T23:01 STARTUP", "13T23:02 APP_FRONT chrome", "13T23:12 SCREEN_OFF")
        assertEquals("and restarted", uses("13T20:00 13T20:30", "13T23:02 13T23:12"), activity("14T07:00", *reboot))
    }

    @Test fun lockScreenTurnedOn() {
        assertEquals(uses("13T19:00 13T19:10", "13T20:00 13T20:30", "13T23:00 13T23:12"),
            activity("14T07:00", "13T19:00 SCREEN_ON", "13T19:00 APP_FRONT chrome", "13T19:10 SCREEN_OFF", "13T20:00 SCREEN_ON", "13T20:00 APP_FRONT settings", "13T20:30 LOCK", "13T20:30 SCREEN_OFF",
                "13T21:00 SCREEN_ON", "13T21:00 APP_FRONT camera", "13T21:05 SCREEN_OFF", "13T23:00 SCREEN_ON", "13T23:00 UNLOCK", "13T23:12 LOCK"))
    }

    @Test fun aLockScreenThatWaits() {
        val lines = arrayOf("13T21:00 UNLOCK", "13T22:00 SCREEN_OFF", "13T22:30 SCREEN_ON", "13T22:30 APP_FRONT chrome", "13T22:40 SCREEN_OFF", "13T23:10 LOCK")
        assertEquals("dark isn't use", uses("13T21:00 13T22:00", "13T22:30 13T22:40"), activity("14T07:00", *lines))
        assertEquals("but it was unlocked only once", 1, facts("14T07:00", *lines).unlocks)
        assertEquals("and locked at the end", at("2026-12-13T23:10"), facts("14T07:00", *lines).lastLock)
        val notified = arrayOf("13T21:00 UNLOCK", "13T23:00 SCREEN_OFF", "13T23:10 SCREEN_ON", "13T23:11 SCREEN_OFF", "13T23:30 LOCK")
        assertEquals("a notification lights the screen", uses("13T21:00 13T23:00"), activity("14T07:00", *notified))
        assertEquals("not locked yet", uses("13T21:00 13T23:00"), activity("13T23:20", *notified))
        assertEquals("locked before the first unlock, whatever was in front", uses("14T07:00 14T07:10"),
            activity("14T08:00", "14T06:30 SCREEN_ON", "14T06:30 APP_FRONT clockit", "14T06:40 SCREEN_OFF", "14T07:00 UNLOCK", "14T07:10 LOCK"))
    }

    // Apps

    @Test fun appsSwitchWithoutBack() {
        val facts = facts("13T12:00", "13T10:00 UNLOCK", "13T10:00 APP_FRONT youtube", "13T10:20 APP_FRONT whatsapp", "13T10:25 APP_BACK youtube", "13T10:30 APP_FRONT launcher", "13T10:40 LOCK")
        assertEquals(mapOf("youtube" to 20L, "whatsapp" to 10L), facts.minutes())
        assertEquals(30 * MINUTE, facts.screenMs)
        assertEquals("Youtube", facts.apps[0].name)
        assertEquals(at("2026-12-13T10:20"), facts.apps[0].lastUsed)
    }

    @Test fun movingInsideAnAppIsOneOpen() {
        val facts = facts("13T12:00", "13T10:00 APP_FRONT youtube", "13T10:05 APP_BACK youtube", "13T10:05 APP_FRONT youtube", "13T10:10 APP_FRONT youtube",
            "13T10:20 APP_FRONT launcher", "13T10:21 APP_FRONT youtube", "13T10:30 SCREEN_OFF", "13T10:31 SCREEN_ON", "13T10:31 APP_FRONT youtube", "13T10:40 SCREEN_OFF")
        assertEquals(3, facts.apps.single().opens)
        assertEquals(38 * MINUTE, facts.apps.single().ms)
    }

    @Test fun screenOffWithoutALock() {
        val facts = facts("13T23:00", "13T10:00 UNLOCK", "13T10:00 APP_FRONT youtube", "13T10:20 SCREEN_OFF", "13T18:00 SCREEN_ON", "13T18:01 SCREEN_OFF")
        assertEquals(mapOf("youtube" to 20L), facts.minutes())
        assertEquals("an app that comes to the front in the dark", mapOf("youtube" to 20L, "music" to 2L),
            facts("13T23:00", "13T10:00 APP_FRONT youtube", "13T10:20 SCREEN_OFF", "13T10:21 APP_FRONT music", "13T18:00 SCREEN_ON", "13T18:02 SCREEN_OFF").minutes())
    }

    @Test fun rebootEndsAnApp() {
        assertEquals(mapOf("youtube" to 20L, "chrome" to 5L), facts("13T23:00", "13T10:00 APP_FRONT youtube", "13T10:20 SHUTDOWN", "13T10:22 STARTUP", "13T11:00 APP_FRONT chrome", "13T11:05 LOCK").minutes())
        assertEquals("battery died, last sign of life at 10:20", mapOf("youtube" to 20L), facts("13T23:00", "13T10:00 APP_FRONT youtube", "13T10:20 SCREEN_ON", "13T12:00 STARTUP").minutes())
    }

    @Test fun overAnHour() {
        val facts = facts("13T12:00", "13T09:50 APP_FRONT youtube", "13T11:10 LOCK")
        assertEquals(listOf(10L, 60L, 10L), facts.hoursMs.subList(9, 12).map { it / MINUTE })
        assertEquals(facts.hoursMs, facts.apps[0].hoursMs)
        assertEquals(24, facts.hoursMs.size)
    }

    @Test fun overMidnight() {
        val lines = arrayOf("13T23:30 UNLOCK", "13T23:30 APP_FRONT youtube", "14T00:41 LOCK")
        val sunday = facts("14T12:00", *lines)
        assertEquals(30 * MINUTE, sunday.screenMs)
        assertEquals(at("2026-12-14T00:00"), sunday.apps[0].lastUsed)
        assertEquals(at("2026-12-14T00:00"), sunday.sessions.single().to)
        assertEquals("the phone was put down after midnight", at("2026-12-14T00:41"), sunday.lastLock)
        val monday = Days.facts(day("2026-12-14"), KOLKATA, events(*lines), at("2026-12-14T12:00"), emptySet()) { it }
        assertEquals(41 * MINUTE, monday.screenMs)
        assertEquals(41 * MINUTE, monday.hoursMs[0])
        assertEquals(0, monday.unlocks)
        assertNull(monday.firstUnlock)
        assertNull(monday.lastLock)
        assertEquals(0, monday.apps[0].opens)
    }

    @Test fun unlocksFrom4To4() {
        val facts = facts("14T12:00", "13T03:58 UNLOCK", "13T03:59 LOCK", "13T04:00 UNLOCK", "13T04:01 LOCK", "13T07:14 UNLOCK", "13T07:20 LOCK", "14T03:59 UNLOCK", "14T04:00 LOCK", "14T07:00 UNLOCK", "14T07:01 LOCK")
        assertEquals(3, facts.unlocks)
        assertEquals("the first after the night", at("2026-12-13T03:58"), facts.firstUnlock)
        assertEquals(at("2026-12-13T07:20"), facts.lastLock)
    }

    @Test fun lastLockIsOpenWhileUnlocked() {
        val lines = arrayOf("13T07:14 UNLOCK", "13T07:20 LOCK", "13T23:00 UNLOCK")
        assertNull(facts("13T23:20", *lines).lastLock)
        assertEquals(at("2026-12-13T07:20"), facts("13T23:20", *lines.dropLast(1).toTypedArray()).lastLock)
        assertNull("still up after 04:00", facts("14T04:30", *lines).lastLock)
        assertEquals("the day is over, though the phone isn't locked", at("2026-12-13T07:20"), facts("14T12:00", *lines).lastLock)
    }

    // Nights

    private fun factsOf(of: String, now: String, vararg lines: String) =
        Days.facts(day("2026-12-$of"), KOLKATA, events(*lines), at("2026-12-$now"), emptySet()) { it }

    @Test fun aNightThatRunsPast4() {
        val lines = arrayOf(
            "13T09:00 UNLOCK", "13T09:30 LOCK", "13T23:00 UNLOCK", "14T03:55 LOCK", "14T04:16 UNLOCK", "14T05:00 LOCK", "14T11:00 UNLOCK", "14T11:05 LOCK",
        )
        assertNull("still up, so not down", factsOf("13", "14T04:30", *lines).lastLock)
        assertNull("and not up", factsOf("14", "14T04:30", *lines).firstUnlock)
        assertEquals("down so far", at("2026-12-14T05:00"), factsOf("13", "14T05:30", *lines).lastLock)
        assertEquals(false, factsOf("13", "14T05:30", *lines).final)
        assertEquals("asleep for 3 hours", true, factsOf("13", "14T08:00", *lines).final)
        assertNull(factsOf("14", "14T08:00", *lines).firstUnlock)
        assertEquals(at("2026-12-14T05:00"), factsOf("13", "14T12:00", *lines).lastLock)
        assertEquals(at("2026-12-14T11:00"), factsOf("14", "14T12:00", *lines).firstUnlock)
        assertEquals("unlocks still go from 04:00", 2, factsOf("14", "14T12:00", *lines).unlocks)
    }

    @Test fun aLaterBreakCanBeTheNight() {
        val lines = arrayOf("13T21:00 UNLOCK", "13T22:00 LOCK", "14T02:00 UNLOCK", "14T03:00 LOCK", "14T10:00 UNLOCK", "14T10:01 LOCK")
        assertEquals("not over yet", false, factsOf("13", "14T04:05", *lines).final)
        assertEquals(at("2026-12-14T03:00"), factsOf("13", "14T10:30", *lines).lastLock)
        assertEquals(true, factsOf("13", "14T10:30", *lines).final)
        assertEquals(at("2026-12-14T10:00"), factsOf("14", "14T10:30", *lines).firstUnlock)
    }

    @Test fun noNightNoGettingUp() {
        val lines = arrayOf(
            "13T08:00 UNLOCK", "13T23:00 LOCK", "13T23:30 UNLOCK", "14T02:00 LOCK", "14T02:30 UNLOCK", "14T05:00 LOCK",
            "14T06:00 UNLOCK", "14T09:00 LOCK", "14T09:30 UNLOCK", "14T11:00 LOCK",
        )
        assertNull(factsOf("14", "14T13:00", *lines).firstUnlock)
        assertEquals(0, factsOf("14", "14T13:00", *lines).first30MinMs)
    }

    @Test fun finalAt4() {
        assertEquals(false, facts("14T03:59").final)
        assertEquals(true, facts("14T04:00").final)
    }

    @Test fun firstHalfHour() {
        fun first(vararg lines: String) = facts("13T12:00", "13T07:00 UNLOCK", *lines).first30MinMs / MINUTE
        assertEquals(10, first("13T07:05 APP_FRONT chrome", "13T07:10 LOCK", "13T07:25 UNLOCK", "13T07:25 APP_FRONT chrome", "13T07:40 LOCK"))
        assertEquals("the alarm itself doesn't count", 0, first("13T07:00 APP_FRONT clockit", "13T07:05 LOCK"))
        assertEquals(0, facts("13T12:00").first30MinMs)
    }

    @Test fun smallAppsAreOther() {
        val facts = facts("13T12:00", "13T10:00 APP_FRONT youtube", "13T10:20 APP_FRONT maps", "13T10:20:40 APP_FRONT camera", "13T10:21:10 APP_FRONT chrome", "13T10:22:10 LOCK")
        assertEquals(listOf("youtube", "chrome", "other"), facts.apps.map { it.pkg })
        val other = facts.apps.last()
        assertEquals("Other", other.name)
        assertEquals(70 * SECOND, other.ms)
        assertEquals(2, other.opens)
        assertEquals("exactly a minute is an app", MINUTE, facts.apps[1].ms)
        assertEquals(listOf("youtube" to 20 * MINUTE, "other" to 70 * SECOND, "chrome" to MINUTE), facts.sessions.single().apps.map { it.pkg to it.ms })
    }

    @Test fun sessionsJoinUnderFiveMinutes() {
        val facts = facts("13T12:00", "13T10:00 APP_FRONT youtube", "13T10:10 LOCK", "13T10:14:59 APP_FRONT chrome", "13T10:20 LOCK", "13T10:25 APP_FRONT chrome", "13T10:30 LOCK")
        assertEquals(listOf(use("2026-12-13T10:00", "2026-12-13T10:20"), use("2026-12-13T10:25", "2026-12-13T10:30")), facts.sessions.map { Interval(it.from, it.to) })
        assertEquals(listOf("youtube", "chrome"), facts.sessions[0].apps.map { it.pkg })
    }

    @Test fun anAppInFrontRightNow() {
        val facts = facts("13T10:07", "13T10:00 UNLOCK", "13T10:00 APP_FRONT youtube")
        assertEquals(7 * MINUTE, facts.screenMs)
        assertEquals(at("2026-12-13T10:07"), facts.apps[0].lastUsed)
        assertEquals(false, facts.final)
    }

    @Test fun nothingAtAll() {
        assertEquals(DayFacts(final = true), facts("14T12:00"))
    }

    @Test fun daysOf23And25Hours() {
        fun day(date: String, month: String, from: String, to: String): DayFacts =
            Days.facts(day(date), BERLIN, events("$from APP_FRONT video", "$to LOCK", month = month, zone = BERLIN), at("$date" + "T23:59", BERLIN), emptySet()) { it }
        val spring = day("2027-03-28", "2027-03", "28T01:00", "28T04:00")
        assertEquals(2 * HOUR, spring.screenMs)
        assertEquals(listOf(HOUR, 0L, HOUR), spring.hoursMs.subList(1, 4))
        val autumn = day("2026-10-25", "2026-10", "25T01:00", "25T04:00")
        assertEquals(4 * HOUR, autumn.screenMs)
        assertEquals("02:00 to 03:00 happens twice", listOf(HOUR, 2 * HOUR, HOUR), autumn.hoursMs.subList(1, 4))
        // Half an hour back at 02:00
        val zone = ZoneId.of("Australia/Lord_Howe")
        val lines = events("05T01:00 APP_FRONT video", "05T03:00 LOCK", month = "2026-04", zone = zone)
        assertEquals(listOf(90 * MINUTE, HOUR), Days.facts(day("2026-04-05"), zone, lines, at("2026-04-05T12:00", zone), emptySet()) { it }.hoursMs.subList(1, 3))
    }
}
