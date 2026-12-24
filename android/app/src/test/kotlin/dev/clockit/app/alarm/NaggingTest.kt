package dev.clockit.app.alarm

import dev.clockit.app.alarm.Nagging.Step
import dev.clockit.app.data.Nag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NaggingTest {
    private val nag = Nag("n", "2026-12-14", "Phone away", null, 10, Nagging.PHONE_LOCKED, 1, 1_000, 601_000)
    private fun step(nag: Nag = this.nag, locked: Boolean = false, muted: Boolean = false) = Nagging.step(nag, locked, muted)

    @Test fun `until the phone is locked`() {
        assertEquals(Step.SHOW, step())
        assertEquals(Step.END, step(locked = true))
    }

    @Test fun `until it's dismissed`() {
        assertEquals(Step.SHOW, step(nag.copy(until = Nagging.DISMISSED), locked = true))
    }

    @Test fun `quiet time passes over it`() {
        assertEquals(Step.PASS, step(muted = true))
        assertEquals("locking still ends it", Step.END, step(muted = true, locked = true))
    }

    @Test fun `24 times at most`() {
        assertEquals(1_201_000L, Nagging.after(nag, 601_000).nextAt)
        val last = Nagging.after(nag.copy(count = 23), 601_000)
        assertEquals(24, last.count)
        assertNull(last.nextAt)
        assertEquals(Step.END, step(last))
    }
}
