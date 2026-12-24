package dev.clockit.app.notice

import dev.clockit.app.Phone
import dev.clockit.app.context
import dev.clockit.app.data.Account
import dev.clockit.app.data.AppChoices
import dev.clockit.app.data.DayRecord
import dev.clockit.app.data.RoutineRecord
import dev.clockit.app.history
import dev.clockit.app.net.Sync
import dev.clockit.app.prefs
import dev.clockit.core.BlockKind
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Routine
import dev.clockit.core.Split
import dev.clockit.core.Usage
import dev.clockit.core.Wire
import kotlinx.coroutines.flow.first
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
class SummariesTest {
    private val phone = Phone("2026-12-14T23:59")
    private val history = history()
    private val prefs = prefs()
    private val choices = AppChoices(history, phone.store) { it }
    private val summaries = Summaries(context(), history, phone.store, choices, prefs, phone.device, Notifications(context()))
    private val today = LocalDate.of(2026, 12, 14)

    @Test fun `the day by the owner's choices, without an agent`() = runBlocking {
        assertNull("nothing to say", summaries.dailyText(today))
        fun app(pkg: String, minutes: Int) = DayFacts.AppDay(pkg, pkg, minutes * 60_000L)
        val facts = DayFacts(screenMs = 15_120_000, unlocks = 38, apps = listOf(app("video", 126), app("chat", 90), app("browser", 36)))
        history.dao().putDay(DayRecord("2026-12-14", Wire.json.encodeToString(DayFacts.serializer(), facts), false))
        assertEquals("Say in ClockIt what your apps count as, and you'll see your totals here.\n4h 12m on your phone, 38 unlocks.", summaries.dailyText(today))
        choices.set("video", "Video", Category.WASTED)
        choices.set("chat", "Chat", Category.PERSONAL)
        assertEquals("Productive 0m · Personal 1h 30m · Wasted 2h 06m · Depends 36m\n4h 12m on your phone, 38 unlocks.", summaries.dailyText(today))
    }

    @Test fun `a day that was only sorted`() = runBlocking {
        val block = Routine.Block("b", 0, 65 * 60_000L, "Gym", kind = BlockKind.BODY, split = Split(personal = 65))
        // The totals that came with it don't count.
        val routine = Routine(1, listOf(block), Split(275, 240, 126))
        history.dao().putRoutine(RoutineRecord("2026-12-14", Sync.JSON.encodeToString(Routine.serializer(), routine)))
        assertEquals("Productive 0m · Personal 1h 05m · Wasted 0m", summaries.dailyText(today))
    }

    @Test fun `the week in words`() {
        fun usage(change: Int?) = Usage(
            today, today, 15_120_000, 0, change, 0,
            listOf(Usage.App("a", "YouTube", 3), Usage.App("other", "Other", 2), Usage.App("b", "Chrome", 1)), emptyList(), null, null,
        )
        assertEquals("4h 12m a day, 8% less than last week. Most used: YouTube, Chrome.", summaries.weeklyText(usage(-8), Split()))
        assertEquals("4h 12m a day, 8% more than last week. Most used: YouTube, Chrome.", summaries.weeklyText(usage(8), Split()))
        assertEquals(
            "4h 12m a day. An average day: productive 0m, personal 1h 30m, wasted 2h 06m. Most used: YouTube, Chrome.",
            summaries.weeklyText(usage(null), Split(0, 90, 126)),
        )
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
