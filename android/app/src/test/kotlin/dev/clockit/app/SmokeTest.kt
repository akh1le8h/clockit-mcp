package dev.clockit.app

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import dev.clockit.app.alarm.AlarmReceiver
import dev.clockit.app.alarm.RingService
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

/** The app with a clock that only moves when a test moves it. It starts at 06:00 on Monday 14 December. */
class TestApplication : ClockItApplication() {
    val device by lazy { FakeDevice(at("2026-12-14T06:00")) }
    override fun device(): Device = device
}

/** The whole app put together, with everything real that runs without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class SmokeTest {
    private val app get() = context() as TestApplication
    private val graph get() = app.graph
    private val manager get() = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test fun `a boot sets the alarms, and one that goes off rings until it's dismissed`() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        app.starting.join()
        graph.scheduler.rearm(graph.store.replaceRules(1, listOf(alarm("r_1", title = "Up"))))
        // Everything a boot takes away.
        shadowOf(manager).scheduledAlarms.toList().forEach { manager.cancel(it.operation!!) }
        assertTrue(shadowOf(manager).scheduledAlarms.none { it.alarmClockInfo != null })

        SystemReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        fun clock() = shadowOf(manager).scheduledAlarms.find { it.alarmClockInfo != null }
        eventually("set") { clock()?.triggerAtMs == at("2026-12-14T07:00") }
        val broadcast = shadowOf(clock()!!.operation).savedIntent

        app.device.now = at("2026-12-14T07:00")
        AlarmReceiver().onReceive(app, broadcast)
        eventually("rings") { graph.ringer.ringing.map { it.title } == listOf("Up") }
        eventually("keeps ringing in a service") { shadowOf(app).peekNextStartedService()?.component?.className == RingService::class.java.name }

        val service = Robolectric.buildService(RingService::class.java).create().startCommand(0, 1)
        assertEquals(Notifications.RINGING, shadowOf(service.get()).lastForegroundNotificationId)
        val screen = Robolectric.buildActivity(RingActivity::class.java).setup()
        idle()

        graph.scheduler.dismiss()
        eventually("stopped") { idle(); shadowOf(service.get()).isStoppedBySelf && screen.get().isFinishing }
        assertTrue(graph.ringer.ringing.isEmpty())
    }

    @Test fun `a pairing link is only a question, and turning the phone keeps it`() = runBlocking {
        val text = "clockit://pair?v=1&u=https%3A%2F%2Fclockit.example.workers.dev&s=abc_DEF-123"
        val main = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(text))).setup()
        graph.clockIt.ready()
        idle()
        assertEquals(text, main.get().link)
        main.recreate()
        idle()
        assertEquals(text, main.get().link)
        assertEquals("nothing happens without an answer", null, graph.prefs.account())
        main.pause().stop().destroy()
        Unit
    }

    @Test fun `errors are logged without what they quote`() {
        val error = IllegalStateException("clockit.example", java.io.IOException("Doctor at nine"))
        val text = Log.about(error)
        assertTrue("IllegalStateException" in text && "IOException" in text && "SmokeTest" in text)
        assertTrue("Doctor" !in text && "example" !in text)
        assertEquals("", Log.about(null))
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
