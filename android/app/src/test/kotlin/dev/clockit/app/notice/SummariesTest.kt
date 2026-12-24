package dev.clockit.app.notice

import dev.clockit.app.Phone
import dev.clockit.app.context
import dev.clockit.app.data.Account
import dev.clockit.app.data.DayRecord
import dev.clockit.app.data.RoutineRecord
import dev.clockit.app.history
import dev.clockit.app.net.Sync
import dev.clockit.app.prefs
import dev.clockit.core.DayFacts
import dev.clockit.core.Routine
import dev.clockit.core.Split
import dev.clockit.core.Usage
import dev.clockit.core.Wire
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class SummariesTest {
    private val phone = Phone("2026-12-14T23:59")
    private val history = history()
    private val prefs = prefs()
    private val summaries = Summaries(context(), history, phone.store, prefs, phone.device, Notifications(context()))
    private val today = LocalDate.of(2026, 12, 14)

    @Test fun `no totals before the agent has sorted the day`() = runBlocking {
        assertEquals("Your agent hasn't sorted this day yet.", summaries.dailyText(today))
        val facts = DayFacts(screenMs = 15_120_000, unlocks = 38)
        history.dao().putDay(DayRecord("2026-12-14", Wire.json.encodeToString(DayFacts.serializer(), facts), false))
        assertEquals("4h 12m on your phone, 38 unlocks. Your agent hasn't sorted this day yet.", summaries.dailyText(today))
        val routine = Routine(1, emptyList(), Split(275, 240, 126))
        history.dao().putRoutine(RoutineRecord("2026-12-14", Sync.JSON.encodeToString(Routine.serializer(), routine)))
        assertEquals("Productive 4h 35m · Personal 4h 00m · Wasted 2h 06m", summaries.dailyText(today))
    }

    @Test fun `the week in words`() {
        fun usage(change: Int?) = Usage(
            today, today, 15_120_000, 0, change, 0,
            listOf(Usage.App("a", "YouTube", 3), Usage.App("other", "Other", 2), Usage.App("b", "Chrome", 1)), emptyList(), null, null,
        )
        assertEquals("4h 12m a day, 8% less than last week. Most used: YouTube, Chrome.", summaries.weeklyText(usage(-8)))
        assertEquals("4h 12m a day, 8% more than last week. Most used: YouTube, Chrome.", summaries.weeklyText(usage(8)))
        assertEquals("4h 12m a day. Most used: YouTube, Chrome.", summaries.weeklyText(usage(null)))
    }

    @Test fun `a day without the server is mentioned once`() = runBlocking {
        prefs.pair(Account("https://a.example", "ckd_1"))
        prefs.synced(phone.device.now)
        phone.device.now += 23 * 3_600_000L
        summaries.checkContact(prefs.link.first())
        assertFalse(prefs.warned())
        phone.device.now += 2 * 3_600_000L
        summaries.checkContact(prefs.link.first())
        assertTrue(prefs.warned())
        prefs.synced(phone.device.now)
        assertFalse(prefs.warned())
    }
}
