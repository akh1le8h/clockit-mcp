package dev.clockit.app.data

import dev.clockit.app.Phone
import dev.clockit.app.alarm
import dev.clockit.app.at
import dev.clockit.app.prefs
import dev.clockit.app.seal
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.Interval
import dev.clockit.core.Routine
import dev.clockit.core.Settings
import dev.clockit.core.Split
import dev.clockit.ui.Accent
import dev.clockit.ui.Look
import dev.clockit.ui.Theme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val phone = Phone()
    private val store = phone.store

    private suspend fun enable(id: String, on: Boolean) = store.queueOp("rule.enable", buildJsonObject { put("id", id); put("enabled", on) })

    @Test fun `rules come back as they were`() = runBlocking {
        val rules = listOf(alarm("b", title = "Zwölf Uhr ⏰"), alarm("a", skip = "2026-12-14", version = 9))
        assertEquals(setOf("a", "b"), store.replaceRules(5, rules))
        assertEquals(rules, store.rules())
        assertEquals(5L, store.rev())
        assertEquals("only what changed", setOf("b"), store.replaceRules(6, listOf(alarm("b", version = 2), rules[1])))
    }

    @Test fun `the owner's changes lie on top until the server has them`() = runBlocking {
        store.replaceRules(1, listOf(alarm("a"), alarm("b")))
        val op = enable("a", false)
        assertFalse(store.rules()[0].enabled)
        // A list from before the change doesn't undo it.
        store.replaceRules(2, listOf(alarm("a", version = 2), alarm("b")))
        assertFalse(store.rules()[0].enabled)
        // The server's list with the change comes first, then the acknowledgement.
        store.replaceRules(3, listOf(alarm("a", enabled = false, version = 3), alarm("b")))
        store.acknowledged(op)
        assertTrue(store.dao.outbox().isEmpty())
        assertFalse(store.rules()[0].enabled)
        assertFalse(store.rulesFlow.first()[0].enabled)
    }

    @Test fun `a refused change is taken back`() = runBlocking {
        store.replaceRules(1, listOf(alarm("a")))
        val op = store.queueOp("rule.delete", buildJsonObject { put("id", "a") })
        assertTrue(store.rules().isEmpty())
        store.acknowledged(op)
        assertEquals(1, store.rules().size)
        assertTrue(store.dao.outbox().isEmpty())
        store.acknowledged("o_unknown")
    }

    /** Turned off here, but the answer got lost. Meanwhile the agent turned it on again, at the owner's wish. */
    @Test fun `a change that is sent twice doesn't undo what the agent did in between`() = runBlocking {
        store.replaceRules(1, listOf(alarm("a")))
        val op = enable("a", false)
        store.replaceRules(3, listOf(alarm("a", version = 3)))
        store.acknowledged(op)
        assertTrue(store.rules()[0].enabled)
        phone.scheduler.rearm()
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
    }

    @Test fun `an older list doesn't replace a newer one, except after pairing`() = runBlocking {
        store.replaceRules(8, listOf(alarm("a"), alarm("b")))
        assertTrue(store.replaceRules(7, listOf(alarm("a"))).isEmpty())
        assertEquals(2, store.rules().size)
        assertEquals(8L, store.rev())
        store.setPaired()
        store.replaceRules(1, listOf(alarm("c")))
        assertEquals(listOf("c"), store.rules().map { it.id })
    }

    @Test fun `settings merge field by field`() = runBlocking {
        assertEquals(Settings(), store.settings())
        val op = store.queueOp("settings.set", buildJsonObject { put("calendar_check", JsonNull) })
        store.putSettings(Settings(weeklyReport = true))
        assertEquals(Settings(calendarCheck = null, weeklyReport = true), store.settings())
        store.putSettings(Settings(calendarCheck = null, weeklyReport = true))
        store.acknowledged(op)
        assertEquals(Settings(calendarCheck = null, weeklyReport = true), store.settingsFlow.first())
    }

    @Test fun `reports only for a server`() = runBlocking {
        store.queueFired("a", 1, "2026-12-14", "rang")
        store.queueDay("2026-12-13")
        assertTrue(store.dao.outbox().isEmpty())
        store.setPaired()
        store.queueFired("a", 1, "2026-12-14", "rang")
        store.queueDay("2026-12-13")
        store.queueDay("2026-12-13")
        assertEquals(listOf("fired", "day"), store.dao.outbox().map { it.kind })
    }

    @Test fun `unpairing keeps the rules or not, and nothing else`() = runBlocking {
        for (keep in listOf(true, false)) {
            store.setPaired()
            store.replaceRules(3, listOf(alarm("a"), alarm("b")))
            enable("b", false)
            store.putLaptopUse(listOf(Interval(1, 2)))
            store.putSettings(Settings(dailySummary = false))
            store.forgetServer(keep)
            assertEquals(if (keep) listOf(true, false) else emptyList(), store.rules().map { it.enabled })
            assertTrue(store.dao.outbox().isEmpty())
            assertTrue(store.laptopUse().isEmpty())
            assertEquals("so that a new server sends its list, even an empty one", -1L, store.rev())
            assertEquals(Settings(), store.settings())
            assertFalse(store.paired())
        }
    }

    @Test fun `titles of events stay out of the storage that is open before the first unlock`() = runBlocking {
        assertNull(store.events())
        store.putEvents(listOf(CalendarEvent("1", "Doctor", 1, 2)))
        assertEquals(listOf(""), store.events()!!.map { it.title })
        store.putEvents(null)
        assertNull(store.events())
        assertNull(store.phoneUse())
        store.putPhoneUse(emptyList())
        assertEquals(emptyList<Interval>(), store.phoneUse())
    }

    @Test fun `the device key is stored encrypted`() = runBlocking {
        val sealed = seal().seal("ckd_secret")
        assertFalse(sealed.contains("ckd"))
        assertNotEquals("never the same twice", sealed, seal().seal("ckd_secret"))
        assertEquals("ckd_secret", seal().open(sealed))
        val (iv, body) = sealed.split(":")
        assertThrows(Exception::class.java) { seal().open(iv + ":" + body.reversed()) }
        assertFalse(Account("https://a.example", "ckd_secret").toString().contains("ckd_secret"))
    }

    @Test fun `a Keystore that doesn't answer for a moment doesn't end the pairing`() = runBlocking {
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32), "AES")
        var use: () -> javax.crypto.SecretKey = { key }
        val prefs = prefs(KeySeal { use() })
        prefs.pair(Account("https://a.example", "ckd_1"))
        use = { throw java.security.ProviderException("Keystore operation failed") }
        assertNull(prefs.account())
        assertFalse(prefs.rejected())
        use = { key }
        assertEquals("ckd_1", prefs.account()!!.key)
        // The key is gone and Android made a new one.
        use = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 1 }, "AES") }
        assertNull(prefs.account())
        assertTrue(prefs.rejected())
    }

    @Test fun `pairing and the look survive`() = runBlocking {
        val prefs = prefs()
        assertNull(prefs.account())
        prefs.setLook(Look(Theme.DARK, Accent.TEAL))
        prefs.pair(Account("https://a.example", "ckd_1"))
        prefs.setRejected()
        assertTrue(prefs.link.first().rejected)
        prefs.pair(Account("https://b.example", "ckd_2"))
        assertEquals("ckd_2", prefs.account()!!.key)
        assertFalse(prefs.rejected())
        prefs.unpair()
        assertNull(prefs.account())
        assertNull(prefs.link.first().server)
        assertEquals(Look(Theme.DARK, Accent.TEAL), prefs.look.first())
    }

    @Test fun `a correction shows at once`() {
        val day = "2026-12-14T"
        fun block(id: String, from: String, to: String, split: Split) = Routine.Block(id, at(day + from), at(day + to), id, split = split)
        val routine = Routine(
            1, listOf(block("a", "09:00", "10:00", Split(productive = 60)), block("b", "10:00", "11:00", Split(wasted = 60))), Split(60, 0, 60),
        )
        fun fix(from: String, to: String) = Routine.Correction("c", at(day + from), at(day + to), "Lunch", Category.PERSONAL, 2)

        val whole = Corrections.lay(routine, listOf(fix("10:00", "11:00")))
        assertEquals(listOf("a", "Lunch"), whole.blocks.map { it.title })
        assertEquals(Split(60, 60, 0), whole.totals)

        val middle = Corrections.lay(routine, listOf(fix("09:15", "09:45")))
        assertEquals(listOf("a", "Lunch", "a", "b"), middle.blocks.map { it.title })
        assertEquals(4, middle.blocks.map { it.id }.toSet().size)
        assertEquals(Split(30, 30, 60), middle.totals)

        assertEquals("the server has it", routine.copy(corrections = listOf(fix("10:00", "11:00"))),
            Corrections.lay(routine.copy(corrections = listOf(fix("10:00", "11:00"))), listOf(fix("10:00", "11:00"))))
    }
}
