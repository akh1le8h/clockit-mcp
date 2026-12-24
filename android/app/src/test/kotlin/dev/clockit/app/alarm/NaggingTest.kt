package dev.clockit.app.alarm

import dev.clockit.app.alarm.Nagging.Step
import dev.clockit.app.data.Nag
import dev.clockit.core.Interval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NaggingTest {
    private val nag = Nag("n", "2026-12-14", "Phone away", null, 10, Nagging.PHONE_LOCKED, 1, 1_000, 601_000)
    private fun step(nag: Nag = this.nag, locked: Boolean = false, phone: List<Interval>? = listOf(Interval(0, 601_000)), muted: Boolean = false) =
        Nagging.step(nag, 601_000, locked, phone, muted)

    @Test fun `until the phone is locked`() {
        assertEquals(Step.SHOW, step())
        assertEquals(Step.END, step(locked = true))
        assertEquals("locked in between", Step.END, step(phone = listOf(Interval(0, 300_000), Interval(400_000, 601_000))))
        assertEquals("locked before it was shown", Step.SHOW, step(phone = listOf(Interval(0, 900), Interval(950, 601_000))))
        assertEquals("without usage access only now counts", Step.SHOW, step(phone = null))
    }

    @Test fun `until it's dismissed`() {
        val nag = nag.copy(until = Nagging.DISMISSED)
        assertEquals(Step.SHOW, step(nag, locked = true, phone = emptyList()))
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
