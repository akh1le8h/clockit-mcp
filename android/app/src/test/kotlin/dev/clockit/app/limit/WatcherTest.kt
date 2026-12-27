package dev.clockit.app.limit

import dev.clockit.app.ZONE
import dev.clockit.app.at
import dev.clockit.app.minutes
import dev.clockit.core.Cover
import dev.clockit.core.Limits
import dev.clockit.core.UsageEvent
import dev.clockit.core.UsageEvent.Type
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatcherTest {
    private var now = at("2026-12-14T10:00")
    private val events = ArrayList<UsageEvent>()
    private val asked = ArrayList<Long>()
    private val watcher = Watcher(
        { from, to -> asked += from; events.filter { it.at >= from && it.at < to } },
        { now }, { ZONE }, { setOf("home", "dialer") }, { setOf("dialer") },
    )

    private fun front(time: String, pkg: String) { events += UsageEvent(at("2026-12-14T$time"), Type.APP_FRONT, pkg) }
    private fun look(limits: Limits, time: String, call: Call = Call.NONE): Cover? {
        now = at("2026-12-14T$time")
        return watcher.look(limits, 0, call)
    }

    @Test fun `time adds up from 4, and only what is new is read again`() {
        val limits = Limits(apps = mapOf("video" to 30))
        front("09:00", "video")
        assertNull(look(limits, "09:29"))
        assertEquals(Cover.App("video", 30), look(limits, "09:30"))
        front("09:31", "home")
        assertNull(look(limits, "09:32"))
        front("09:40", "video")
        assertEquals("still used up", Cover.App("video", 30), look(limits, "09:40"))
        assertEquals("read from just before the last look", now - 10_000 - minutes(8), asked.last())
    }

    @Test fun `a new day starts from nothing at 4`() {
        val limits = Limits(day = 30)
        events += UsageEvent(at("2026-12-14T03:00"), Type.APP_FRONT, "video")
        assertNull("only a minute of it counts", look(limits, "04:01"))
        assertEquals(Cover.Day(30), look(limits, "04:30"))
    }

    @Test fun `answering a call doesn't open what was covered`() {
        val limits = Limits(day = 30)
        front("09:00", "video")
        assertEquals(Cover.Day(30), look(limits, "09:45"))
        assertNull(look(limits, "09:45", Call.RINGING))
        assertEquals("answered from the pop-up", Cover.Day(30), look(limits, "09:45", Call.ON))
        front("09:46", "other")
        assertEquals("opened later in the call", Cover.Day(30), look(limits, "09:46", Call.ON))
    }

    @Test fun `a call screen of the covered app gets through`() {
        val limits = Limits(day = 30)
        front("09:00", "chat")
        assertEquals(Cover.Day(30), look(limits, "09:45"))
        assertNull(look(limits, "09:46", Call.RINGING))
        front("09:46", "chat")
        assertNull(look(limits, "09:46", Call.ON))
        assertNull("and for as long as it lasts", look(limits, "09:59", Call.ON))
    }

    @Test fun `calls get through`() {
        val limits = Limits(day = 30)
        front("09:00", "video")
        assertEquals(Cover.Day(30), look(limits, "09:45"))
        assertNull("ringing", look(limits, "09:45", Call.RINGING))
        front("09:46", "chat")
        assertNull("answered in the chat app", look(limits, "09:46", Call.ON))
        front("09:47", "video")
        assertEquals("another app during the call", Cover.Day(30), look(limits, "09:47", Call.ON))
        front("09:48", "chat")
        assertNull(look(limits, "09:48", Call.ON))
        assertEquals("the call is over", Cover.Day(30), look(limits, "09:49"))
        front("09:50", "dialer")
        assertNull(look(limits, "09:50"))
    }
}
