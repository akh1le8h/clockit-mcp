package dev.clockit.app.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.clockit.app.ClockItApplication
import dev.clockit.app.Graph
import dev.clockit.app.Log
import dev.clockit.app.WakeLocks
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps the phone awake while [work] runs, and lets go of the broadcast in good time. */
internal fun BroadcastReceiver.awake(context: Context, work: suspend (Graph) -> Unit) {
    val graph = ClockItApplication.graph(context)
    val wake = WakeLocks.hold(context, "work", 60_000)
    val result = goAsync()
    val job = graph.scope.launch {
        try {
            work(graph)
        } catch (e: Exception) {
            Log.e("Work after a broadcast failed", e)
        } finally {
            wake.release()
        }
    }
    // Android gives a receiver about 10 seconds. The work itself goes on under the wake lock.
    graph.scope.launch {
        withTimeoutOrNull(8_000) { job.join() }
        result?.finish()
    }
}

/** Every system alarm of ours arrives here. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val slot = Intents.slot(intent.data) ?: return
        val payload = Intents.payload(intent)
        awake(context) { graph ->
            when (slot) {
                is Slot.Rule -> payload?.let { graph.scheduler.goOff(it) } ?: graph.scheduler.rearm()
                is Slot.Snooze -> payload?.let { graph.scheduler.snoozeOver(it) } ?: graph.scheduler.rearm()
                is Slot.Nag -> payload?.let { graph.scheduler.nagAgain(it) } ?: graph.scheduler.rearm()
                is Slot.Check -> graph.scheduler.rearm()
                is Slot.Chore -> graph.chore(slot.name)
            }
        }
    }

    companion object {
        fun intent(context: Context, slot: Slot, payload: Payload?): Intent {
            val intent = Intent(context, AlarmReceiver::class.java).setData(Intents.uri(slot)).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            return if (payload == null) intent else Intents.put(intent, payload)
        }
    }
}

/** The buttons on our notifications. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = Intents.payload(intent)
        awake(context) { graph ->
            when (intent.action) {
                DISMISS -> graph.scheduler.dismiss()
                SNOOZE -> graph.scheduler.snooze()
                CANCEL_SNOOZE -> graph.scheduler.dismissSnoozed()
                REMINDER_DISMISSED -> payload?.let {
                    graph.notices.clear(it.ruleId)
                    graph.scheduler.notificationDismissed(it)
                }
            }
        }
    }

    companion object {
        const val DISMISS = "dev.clockit.app.DISMISS"
        const val SNOOZE = "dev.clockit.app.SNOOZE"
        const val CANCEL_SNOOZE = "dev.clockit.app.CANCEL_SNOOZE"
        const val REMINDER_DISMISSED = "dev.clockit.app.REMINDER_DISMISSED"
    }
}

/** Android forgets alarms at a reboot and an update, and they mean something else after a change of time or zone. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        awake(context) { graph ->
            graph.scheduler.startOver()
            if (intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED) graph.unlocked()
            // The server learns the time zone from our hello.
            if (intent.action == Intent.ACTION_TIMEZONE_CHANGED && graph.device.storageOpen()) graph.connector.restart()
        }
    }

    companion object {
        val ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
