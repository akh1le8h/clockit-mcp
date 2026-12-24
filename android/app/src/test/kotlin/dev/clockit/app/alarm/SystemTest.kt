package dev.clockit.app.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import dev.clockit.app.RingActivity
import dev.clockit.app.context
import dev.clockit.app.data.Ring
import dev.clockit.app.notice.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** Against Android's own classes, as far as they exist without a phone. */
@RunWith(RobolectricTestRunner::class)
class SystemTest {
    private val manager = context().getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val payload = Payload("r_1", "2026-12-14", "Up", true, null, 5, 15)

    @Test fun `alarms are alarm clocks, one for each rule`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val alarms = SystemAlarms(context())
        alarms.ring(Slot.Rule("r_1"), 5_000, payload)
        alarms.ring(Slot.Rule("r_1"), 6_000, payload)
        alarms.wake(Slot.Rule("r_2"), 7_000, payload.copy(ruleId = "r_2", rings = false))
        alarms.wake(Slot.Chore("summary"), 8_000, null)
        val set = shadowOf(manager).scheduledAlarms.sortedBy { it.triggerAtMs }
        assertEquals(listOf(6_000L, 7_000L, 8_000L), set.map { it.triggerAtMs })
        assertNotNull(set[0].alarmClockInfo)
        assertNull(set[1].alarmClockInfo)
        assertTrue(set[1].isAllowWhileIdle)

        val intent = shadowOf(set[0].operation).savedIntent
        assertEquals(Slot.Rule("r_1"), Intents.slot(intent.data))
        assertEquals(payload, Intents.payload(intent))

        alarms.cancel(Slot.Rule("r_1"))
        assertEquals(2, shadowOf(manager).scheduledAlarms.size)
    }

    @Test fun `without the permission they are set less exactly, but they are set`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val alarms = SystemAlarms(context())
        assertFalse(alarms.exactAllowed())
        alarms.ring(Slot.Rule("r_1"), 5_000, payload)
        assertEquals(1, shadowOf(manager).scheduledAlarms.size)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @Test fun `slots survive the trip through an intent`() {
        for (slot in listOf(Slot.Rule("r_a-B"), Slot.Nag("r_x"), Slot.Snooze, Slot.Check, Slot.Chore(Chores.WEEKLY))) {
            assertEquals(slot, Intents.slot(Intents.uri(slot)))
        }
        assertNull(Intents.slot(null))
    }

    @Test fun `it hears about reboots, updates and changes of time, also before the first unlock`() {
        val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        for (action in SystemReceiver.ACTIONS) {
            val found = context().packageManager.queryBroadcastReceivers(Intent(action).setPackage(context().packageName), flags)
            val ours = found.single { it.activityInfo.name == SystemReceiver::class.java.name }
            assertTrue(action, ours.activityInfo.directBootAware)
        }
        val packages = context().packageManager
        assertTrue(packages.getReceiverInfo(android.content.ComponentName(context(), AlarmReceiver::class.java), flags).directBootAware)
        assertTrue(packages.getActivityInfo(android.content.ComponentName(context(), RingActivity::class.java), flags).directBootAware)
        val service = packages.getServiceInfo(android.content.ComponentName(context(), RingService::class.java), flags)
        assertTrue(service.directBootAware)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType,
        )
    }

    private val ring = Ring("r_1", "2026-12-14", "Up", 5, 10, false, 0)

    @Test fun `the ringing notification opens over the lock screen and has two buttons`() {
        val notification = Notifications(context()).ringingNotification(listOf(ring, ring.copy(ruleId = "r_2", title = "Bus")))
        assertEquals("Up · Bus", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(Notification.CATEGORY_ALARM, notification.category)
        assertEquals(RingActivity::class.java.name, shadowOf(notification.fullScreenIntent).savedIntent.component!!.className)
        assertEquals(listOf("Snooze 5 min", "Dismiss"), notification.actions.map { it.title.toString() })
        assertEquals(Notifications.CH_RINGING, notification.channelId)
    }

    @Test fun `channels`() {
        Notifications(context())
        val channels = context().getSystemService(NotificationManager::class.java).notificationChannels.associateBy { it.id }
        assertEquals(8, channels.size)
        assertNull("the service makes the sound", channels.getValue(Notifications.CH_RINGING).sound)
        assertNotNull(channels.getValue(Notifications.CH_BACKUP).sound)
        assertEquals(NotificationManager.IMPORTANCE_MIN, channels.getValue(Notifications.CH_CONNECTION).importance)
    }

    @Test @Config(sdk = [30]) fun `it works on Android 11 too`() {
        val alarms = SystemAlarms(context())
        assertTrue(alarms.exactAllowed())
        alarms.ring(Slot.Snooze, 5_000, payload)
        assertNotNull(shadowOf(manager).scheduledAlarms.single().alarmClockInfo)
        Notifications(context()).remind(payload.copy(rings = false, message = "Hello"), true)
        val shown = shadowOf(context().getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("Hello", shown.extras.getString(Notification.EXTRA_TEXT))
        assertNotNull(shown.deleteIntent)
    }

    @Test fun `the fallback sound is a clean loop`() {
        val samples = AlarmSound.beepSamples()
        assertEquals(44_100, samples.size)
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())
        assertTrue(samples.max() in 20_000..30_000)
    }
}
