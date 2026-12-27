package dev.clockit.app.phone

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.clockit.app.Phone
import dev.clockit.app.ZONE
import dev.clockit.app.at
import dev.clockit.app.context
import dev.clockit.app.data.DayRecord
import dev.clockit.app.data.RoutineRecord
import dev.clockit.app.history
import dev.clockit.core.CalendarEvent
import dev.clockit.core.DayFacts
import dev.clockit.core.UsageEvent
import dev.clockit.core.UsageEvent.Type
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class PhoneFactsTest {
    // Usage events

    @Test fun `Android's event numbers`() {
        assertEquals(UsageEvent(5, Type.APP_FRONT, "a.b"), UsageMapper.map(1, 5, "a.b"))
        assertEquals(UsageEvent(5, Type.APP_BACK, "a.b"), UsageMapper.map(2, 5, "a.b"))
        assertEquals(UsageEvent(5, Type.UNLOCK), UsageMapper.map(18, 5, "android"))
        assertEquals(UsageEvent(5, Type.LOCK), UsageMapper.map(17, 5, "android"))
        assertEquals(Type.SHUTDOWN, UsageMapper.map(26, 5, "android")!!.type)
        assertNull("standby and the like", UsageMapper.map(11, 5, "a.b"))
        assertNull(UsageMapper.map(1, 5, null))
    }

    @Test fun `a screen that lights up isn't use, with or without a lock screen`() {
        val m = 60_000L
        val events = listOf(
            UsageEvent(0, Type.SCREEN_ON), UsageEvent(100, Type.APP_FRONT, "a"), UsageEvent(5 * m, Type.SCREEN_OFF),
            // A notification at night
            UsageEvent(45 * m, Type.SCREEN_ON), UsageEvent(46 * m, Type.SCREEN_OFF),
        )
        assertEquals(events, UsageMapper.withLocks(events))
        assertEquals(5 * m, dev.clockit.core.Days.activity(UsageMapper.withLocks(events), 60 * m).last().to)
    }

    @Test fun `on Android 8 the apps have to do`() {
        val m = 60_000L
        val events = listOf(
            UsageEvent(0, Type.APP_FRONT, "a"), UsageEvent(5 * m, Type.APP_BACK, "a"), UsageEvent(5 * m + 100, Type.APP_FRONT, "b"),
            UsageEvent(9 * m, Type.APP_BACK, "b"), UsageEvent(60 * m, Type.APP_FRONT, "a"),
        )
        val locks = UsageMapper.withLocks(events).filter { it.pkg == null }
        assertEquals(listOf(0L to Type.UNLOCK, 9 * m to Type.LOCK, 60 * m to Type.UNLOCK), locks.map { it.at to it.type })
    }

    // Silence

    @Test fun `why an alarm would only vibrate`() {
        val all = android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        val some = android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
        assertNull(Silence.find(5, all, false))
        assertEquals(Silence.VOLUME, Silence.find(0, all, true))
        assertNull("Do Not Disturb with alarms", Silence.find(5, some, true))
        assertEquals("and the volume at 0", Silence.VOLUME, Silence.find(0, some, true))
        assertEquals(Silence.DO_NOT_DISTURB, Silence.find(0, some, false))
        assertEquals("nobody may ask, but the volume tells", Silence.DO_NOT_DISTURB, Silence.find(0, some, null))
        assertNull(Silence.find(5, some, null))
        assertNull("alarms only", Silence.find(5, android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS, false))
        assertEquals("total silence", Silence.DO_NOT_DISTURB, Silence.find(5, android.app.NotificationManager.INTERRUPTION_FILTER_NONE, true))
    }

    @Test fun `the server hears that alarms make no sound and reminders are off`() {
        val permissions = Permissions(context(), PhoneUsage(context()))
        dev.clockit.app.notice.Notifications(context())
        val audio = context().getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, 5, 0)
        assertEquals(true, permissions.forServer()["alarm_sound"])
        assertEquals(true, permissions.forServer()["reminders"])
        assertEquals(setOf("notifications", "full_screen", "exact_alarms", "usage", "calendar", "battery", "alarm_sound", "reminders"), permissions.forServer().keys)
        audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, 0, 0)
        val manager = context().getSystemService(android.app.NotificationManager::class.java)
        manager.deleteNotificationChannel("reminders")
        manager.createNotificationChannel(android.app.NotificationChannel("reminders", "Reminders", android.app.NotificationManager.IMPORTANCE_NONE))
        assertEquals(false, permissions.forServer()["alarm_sound"])
        assertEquals(false, permissions.forServer()["reminders"])
        permissions.refresh()
        assertEquals(false, permissions.state.value[dev.clockit.ui.Permission.ALARM_VOLUME])
        assertEquals(true, permissions.state.value[dev.clockit.ui.Permission.DO_NOT_DISTURB])
    }

    // Days

    private class Box(start: String) {
        val phone = Phone(start)
        val history = history()
        var events: List<UsageEvent>? = emptyList()
        val days = DayKeeper(history, phone.store, phone.device, { from, to -> events?.filter { it.at in from..to } }, { setOf("home") }, { it }) { date, list, now, _, _ ->
            val over = date.plusDays(1).atTime(4, 0).atZone(ZONE).toInstant().toEpochMilli()
            DayFacts(final = now >= over, unlocks = list.count { it.type == Type.UNLOCK && it.at >= date.atStartOfDay(ZONE).toInstant().toEpochMilli() && it.at < over })
        }
    }

    private fun unlock(text: String) = UsageEvent(at(text), Type.UNLOCK)

    @Test fun `days are kept, finished once, and reported`() = runBlocking {
        val box = Box("2026-12-14T12:00")
        box.phone.store.setPaired()
        box.events = listOf(unlock("2026-12-12T23:00"), unlock("2026-12-13T08:00"), unlock("2026-12-14T08:00"))
        box.days.collect()
        // The 12th began before the oldest event, so it would look too quiet.
        assertNull(box.days.day("2026-12-12"))
        assertTrue(box.days.day("2026-12-13")!!.final)
        assertFalse(box.days.day("2026-12-14")!!.final)
        assertEquals(listOf("day:2026-12-13"), box.phone.store.dao.outbox().map { it.opId })

        // Android has forgotten the 13th in the meantime. The stored day stays.
        box.phone.device.now = at("2026-12-15T04:05")
        box.events = listOf(unlock("2026-12-14T08:00"), unlock("2026-12-14T20:00"))
        box.days.collect()
        assertEquals(1, box.days.day("2026-12-13")!!.unlocks)
        assertEquals(2, box.days.day("2026-12-14")!!.unlocks)
        assertTrue(box.days.day("2026-12-14")!!.final)
        assertEquals(2, box.phone.store.dao.outbox().size)
    }

    @Test fun `without access nothing is written and old days go`() = runBlocking {
        val box = Box("2026-12-14T12:00")
        for (date in listOf("2025-12-13", "2025-12-14", "2026-12-13")) {
            box.history.dao().putDay(DayRecord(date, "{}", true))
            box.history.dao().putRoutine(RoutineRecord(date, "{}"))
        }
        box.events = null
        box.days.collect()
        assertNull(box.history.dao().day("2025-12-13"))
        assertNull(box.history.dao().routine("2025-12-13"))
        assertEquals(DayFacts(), box.days.day("2025-12-14"))
        assertNull(box.days.day("2026-12-14"))
    }

    // Calendar

    private fun rows(vararg rows: Array<Any?>) = MatrixCursor(PhoneCalendar.COLUMNS).apply { rows.forEach(::addRow) }

    @Test fun `events as Android has them`() {
        val christmas = LocalDate.of(2026, 12, 25).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val events = PhoneCalendar.map(
            rows(
                arrayOf(7L, "Standup", at("2026-12-14T09:00"), at("2026-12-14T09:15"), 0, 1, 1, "Work"),
                arrayOf(7L, "Standup", at("2026-12-15T09:00"), at("2026-12-15T09:15"), 0, null, 2, "Work"),
                arrayOf(8L, "Cancelled", at("2026-12-14T10:00"), at("2026-12-14T11:00"), 0, 2, 1, "Work"),
                arrayOf(9L, null, christmas, christmas + 86_400_000L, 1, null, null, null),
            ),
            ZONE,
        )
        assertEquals(3, events.size)
        assertEquals(3, events.map { it.id }.toSet().size)
        assertEquals("Work", events[0].calendar)
        assertFalse(events[0].declined)
        assertTrue(events[1].declined)
        assertEquals("a whole day begins at midnight here", at("2026-12-25T00:00"), events[2].start)
        assertEquals(at("2026-12-26T00:00"), events[2].end)
        assertTrue(events[2].allDay)
        assertEquals("", events[2].title)
    }

    class FakeCalendar : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? {
            asked = uri
            if (silent) return null
            return MatrixCursor(projection!!).apply {
                addRow(arrayOf<Any?>(6L, "Dentist", at("2026-12-13T17:00"), at("2026-12-13T17:30"), 0, 1, 1, "Private"))
                addRow(arrayOf<Any?>(7L, "Standup", at("2026-12-15T09:00"), at("2026-12-15T09:15"), 0, 1, 1, "Work"))
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("never writes")
        override fun delete(uri: Uri, where: String?, args: Array<String>?): Int = error("never writes")
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int = error("never writes")
        companion object {
            var asked: Uri? = null
            var silent = false
        }
    }

    @Test fun `the calendar is read from 7 days back to 14 ahead, and forgotten with the permission`() = runBlocking {
        Robolectric.buildContentProvider(FakeCalendar::class.java).create("com.android.calendar")
        val phone = Phone("2026-12-14T12:00")
        val history = history()
        val calendar = PhoneCalendar(context(), history, phone.store, phone.device)
        assertNull(calendar.read())
        assertNull(phone.store.events())

        shadowOf(context() as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
        val reading = calendar.read()!!
        assertEquals("2026-12-07", reading.from)
        assertEquals("2026-12-27", reading.to)
        assertEquals(listOf(at("2026-12-07T00:00"), at("2026-12-28T00:00")), FakeCalendar.asked!!.pathSegments.takeLast(2).map { it.toLong() })
        assertEquals(listOf("Dentist", "Standup"), reading.events.map { it.title })
        assertEquals("the event rules only look ahead", listOf(at("2026-12-15T09:00")), phone.store.events()!!.map { it.start })
        assertEquals(listOf("Dentist", "Standup"), history.dao().events().map { PhoneCalendar.stored(it)!!.title })

        FakeCalendar.silent = true
        assertThrows(java.io.IOException::class.java) { runBlocking { calendar.read() } }
        FakeCalendar.silent = false
        assertEquals("what was known stays", 1, phone.store.events()!!.size)
        assertEquals(2, history.dao().events().size)

        shadowOf(context() as Application).denyPermissions(Manifest.permission.READ_CALENDAR)
        calendar.read()
        assertNull(phone.store.events())
        assertTrue(history.dao().events().isEmpty())
    }

    @Test fun `the events of one day`() {
        fun event(id: String, start: String, end: String, allDay: Boolean = false) = CalendarEvent(id, id, at(start), at(end), allDay)
        val events = listOf(
            event("trip", "2026-12-12T00:00", "2026-12-15T00:00", allDay = true),
            event("party", "2026-12-12T22:00", "2026-12-13T02:00"),
            event("over", "2026-12-12T10:00", "2026-12-13T00:00"),
            event("reminder", "2026-12-13T00:00", "2026-12-13T00:00"),
            event("lunch", "2026-12-13T13:00", "2026-12-13T14:00"),
            event("next", "2026-12-14T00:00", "2026-12-14T01:00"),
        )
        val day = PhoneCalendar.onDay(events, at("2026-12-13T00:00"), at("2026-12-14T00:00"))
        assertEquals(listOf("trip", "party", "reminder", "lunch"), day.map { it.id })
        assertEquals("only the part on this day", at("2026-12-13T00:00") to at("2026-12-13T02:00"), day[1].start to day[1].end)
        assertEquals(events[0], day[0])
    }

    // The QR code

    @Test fun `a QR code is read from the brightness of a picture`() {
        val text = "clockit://pair?v=1&u=https%3A%2F%2Fclockit.example.workers.dev&s=abc_DEF-123"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 200, 200)
        val stride = 256
        for (inverted in listOf(false, true)) {
            // The last row ends with the picture, as Android's do.
            val picture = ByteArray(stride * 199 + 200) { i ->
                val x = i % stride
                val black = x < 200 && code[x, i / stride]
                (if (black != inverted) 20 else 230).toByte()
            }
            assertEquals(text, QrCode.read(picture, stride, 200, 200))
        }
        assertNull(QrCode.read(ByteArray(stride * 200), stride, 200, 200))
        assertNull(QrCode.read(ByteArray(0), stride, 200, 200))
    }
}
