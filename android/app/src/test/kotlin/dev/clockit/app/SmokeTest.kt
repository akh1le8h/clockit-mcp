package dev.clockit.app

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import dev.clockit.app.alarm.AlarmReceiver
import dev.clockit.app.alarm.Payload
import dev.clockit.app.alarm.RingService
import dev.clockit.app.alarm.Slot
import dev.clockit.app.alarm.SystemReceiver
import dev.clockit.app.notice.Notifications
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.ZoneId
import java.time.ZonedDateTime

/** The whole app put together, with everything real that runs without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = ClockItApplication::class)
class SmokeTest {
    private val app get() = context() as ClockItApplication
    private val graph get() = app.graph
    private val manager get() = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test fun `a boot sets the alarms, and one that goes off rings until it's dismissed`() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val soon = ZonedDateTime.now(ZoneId.systemDefault()).plusHours(2)
        graph.store.replaceRules(1, listOf(alarm("r_1", "%02d:%02d".format(soon.hour, soon.minute), title = "Up")))
        shadowOf(manager).scheduledAlarms.clear()

        SystemReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        eventually("set") { shadowOf(manager).scheduledAlarms.any { it.alarmClockInfo != null } }
        val set = shadowOf(manager).scheduledAlarms.first { it.alarmClockInfo != null }
        assertEquals(soon.minute, java.time.Instant.ofEpochMilli(set.triggerAtMs).atZone(ZoneId.systemDefault()).minute)

        // Its time has come.
        graph.store.dao.putArmed(listOf(graph.store.dao.armed("r_1")!!.copy(at = System.currentTimeMillis())))
        val payload = Payload("r_1", graph.store.dao.armed("r_1")!!.date!!, "Up", true)
        // The engine would say "not yet" two hours early, so the rule is moved to now.
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        graph.store.replaceRules(2, listOf(alarm("r_1", "%02d:%02d".format(now.hour, now.minute), title = "Up", version = 2)))
        graph.store.dao.putArmed(listOf(graph.store.dao.armed("r_1")!!.copy(date = now.toLocalDate().toString(), at = System.currentTimeMillis())))
        AlarmReceiver().onReceive(app, AlarmReceiver.intent(app, Slot.Rule("r_1"), payload))
        eventually("rings") { graph.ringer.ringing.isNotEmpty() }
        eventually("keeps ringing in a service") { shadowOf(app).peekNextStartedService()?.component?.className == RingService::class.java.name }

        val service = Robolectric.buildService(RingService::class.java).create().startCommand(0, 1)
        assertEquals(Notifications.RINGING, shadowOf(service.get()).lastForegroundNotificationId)
        val screen = Robolectric.buildActivity(RingActivity::class.java).setup()
        idle()

        graph.scheduler.dismiss()
        eventually("stopped") { idle(); shadowOf(service.get()).isStoppedBySelf && screen.get().isFinishing }
        assertTrue(graph.ringer.ringing.isEmpty())
    }

    @Test fun `the app opens`() = runBlocking {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup()
        graph.clockIt.ready()
        idle()
        val id = graph.clockIt.createRule("Wake me an hour before my first event", dev.clockit.core.Repeat.Weekdays)
        eventually("listed") { graph.clockIt.rules.value.any { it.rule.id == id && it.note == "waiting" } }
        assertNotNull(graph.clockIt.permissions.value[dev.clockit.ui.Permission.USAGE])
        graph.clockIt.deleteRule(id)
        eventually("gone") { graph.clockIt.rules.value.isEmpty() }
        main.pause().stop().destroy()
        Unit
    }
}
