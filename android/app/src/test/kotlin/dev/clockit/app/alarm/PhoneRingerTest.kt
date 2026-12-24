package dev.clockit.app.alarm

import dev.clockit.app.at
import dev.clockit.app.context
import dev.clockit.app.data.Ring
import dev.clockit.app.notice.Notifications
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Android 17 plays nothing that begins while the app has no foreground service. */
@RunWith(RobolectricTestRunner::class)
class PhoneRingerTest {
    private val heard = ArrayList<String>()
    private val noise = object : Noise {
        override fun shake() { heard += "shake" }
        override fun play() { heard += "play" }
        override fun stop() { heard += "stop" }
    }
    private val ring = Ring("a", "2026-12-14", "Up", 10, 10, false, at("2026-12-14T07:00"))

    private fun TestScope.ringer() = PhoneRinger(context(), backgroundScope, Notifications(context()), noise, { at("2026-12-14T07:00") }, {})

    @Test fun `the sound waits for the service, the vibration doesn't`() = runTest {
        val ringer = ringer()
        ringer.ring(listOf(ring))
        assertEquals(listOf("shake"), heard)
        ringer.serviceStarted()
        assertEquals("play", heard.last())
        advanceTimeBy(5_000)
        assertEquals(1, heard.count { it == "play" })
        ringer.quiet()
        assertEquals("stop", heard.last())
    }

    @Test fun `it doesn't wait forever, and begins again when the service comes late`() = runTest {
        val ringer = ringer()
        ringer.ring(listOf(ring))
        advanceTimeBy(2_000)
        assertEquals(listOf("shake", "play"), heard)
        ringer.serviceStarted()
        assertEquals(listOf("shake", "play", "stop", "shake", "play"), heard)
    }

    @Test fun `an answer before the service came keeps it quiet`() = runTest {
        val ringer = ringer()
        ringer.ring(listOf(ring))
        ringer.quiet()
        ringer.serviceStarted()
        advanceTimeBy(5_000)
        assertEquals(listOf("shake", "stop"), heard)
    }

    @Test fun `with the service there already, a second alarm sounds at once`() = runTest {
        val ringer = ringer()
        ringer.ring(listOf(ring))
        ringer.serviceStarted()
        ringer.ring(listOf(ring, ring.copy(ruleId = "b")))
        assertEquals("play", heard.last())
        ringer.quiet()
        ringer.serviceEnded()
        heard.clear()
        ringer.ring(listOf(ring))
        assertEquals("shake", heard.last())
    }
}
