package dev.clockit.core

import dev.clockit.core.UsageEvent.Type.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitsTest {
    private val free = setOf("dialer")
    private val used = mapOf("youtube" to 30 * MINUTE, "chrome" to 25 * MINUTE, "dialer" to 90 * MINUTE)

    private fun cover(limits: Limits, front: String?, freeUntil: Long = 0) = Limiting.cover(limits, front, used, free, freeUntil, now = 1000)

    @Test fun `an app is covered once its own time is up`() {
        val limits = Limits(apps = mapOf("youtube" to 30, "chrome" to 30))
        assertEquals(Cover.App("youtube", 30), cover(limits, "youtube"))
        assertNull("five minutes left", cover(limits, "chrome"))
        assertNull("not in front", cover(limits, "maps"))
        assertNull(cover(limits, null))
    }

    @Test fun `the day's limit covers whatever is in front, but not calls`() {
        val limits = Limits(day = 55)
        assertEquals(Cover.Day(55), cover(limits, "maps"))
        assertEquals("the home screen too", Cover.Day(55), cover(limits, null))
        assertEquals(Cover.Day(55), cover(limits, "dev.clockit.app"))
        assertNull(cover(limits, "dialer"))
        assertNull("time on calls doesn't count", cover(Limits(day = 56), "maps"))
    }

    @Test fun `getting back in rests the day's limit, not an app's`() {
        val limits = Limits(day = 30, apps = mapOf("youtube" to 15))
        assertEquals(Cover.Day(30), cover(limits, "youtube"))
        assertEquals(Cover.App("youtube", 15), cover(limits, "youtube", freeUntil = 2000))
        assertNull(cover(limits, "maps", freeUntil = 2000))
        assertEquals("and it is over", Cover.Day(30), cover(limits, "maps", freeUntil = 1000))
    }

    @Test fun `a limit day begins at 4`() {
        assertEquals(at("2026-12-13T04:00"), Limiting.dayStart(at("2026-12-13T04:00"), KOLKATA))
        assertEquals(at("2026-12-13T04:00"), Limiting.dayStart(at("2026-12-14T03:59"), KOLKATA))
        assertEquals(at("2026-12-14T04:00"), Limiting.dayStart(at("2026-12-14T23:00"), KOLKATA))
    }

    @Test fun `the wait and the sentence`() {
        assertFalse(Limiting.waiting(null, 100))
        assertTrue(Limiting.waiting(100, 100 + Limiting.WAIT + Limiting.OFFER - 1))
        assertFalse(Limiting.waiting(100, 100 + Limiting.WAIT + Limiting.OFFER))
        assertFalse("the clock was turned back", Limiting.waiting(100, 99))
        assertTrue(Limiting.matches("i set this LIMIT , and so on ", "I set this limit, and so on."))
        assertFalse(Limiting.matches("I set this limit", "I set this limit, and so on."))
        assertFalse(Limiting.matches("Iset this limit and so on", "I set this limit, and so on."))
    }

    @Test fun `what is in front and for how long`() {
        fun event(time: String, type: UsageEvent.Type, pkg: String? = null) = UsageEvent(at("2026-12-13T$time"), type, pkg)
        val events = listOf(
            event("03:50", APP_FRONT, "youtube"), event("04:10", APP_FRONT, "launcher"), event("05:00", APP_FRONT, "youtube"),
            event("05:05", SCREEN_OFF), event("06:00", SCREEN_ON), event("06:00", APP_FRONT, "chrome"),
        )
        fun running(now: String, list: List<UsageEvent> = events) = Days.running(list, at("2026-12-13T04:00"), at("2026-12-13T$now"), setOf("launcher"))
        val running = running("06:07")
        assertEquals("chrome", running.front)
        assertEquals(mapOf("youtube" to 15 * MINUTE, "chrome" to 7 * MINUTE), running.ms)
        assertEquals("an app that doesn't count is still in front", "launcher", running("04:30").front)
        assertNull("the screen is off", running("05:30").front)
        assertNull("it went away", running("06:07", events + event("06:05", APP_BACK, "chrome")).front)
    }
}
