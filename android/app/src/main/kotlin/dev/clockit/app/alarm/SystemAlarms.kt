package dev.clockit.app.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import dev.clockit.app.Log
import dev.clockit.app.MainActivity

/** [Alarms] on Android's AlarmManager. Never throws: a worse alarm is better than none. */
class SystemAlarms(private val context: Context) : Alarms {
    private val manager = context.getSystemService(AlarmManager::class.java)

    override fun exactAllowed() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()

    override fun ring(slot: Slot, at: Long, payload: Payload) {
        val intent = pending(slot, payload)
        if (exactAllowed()) {
            try {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, MainActivity.pending(context)), intent)
                return
            } catch (e: SecurityException) {
                Log.w("Exact alarms aren't allowed", e)
            }
        }
        roughly(at, intent)
    }

    override fun wake(slot: Slot, at: Long, payload: Payload?) {
        val intent = pending(slot, payload)
        if (exactAllowed()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                return
            } catch (e: SecurityException) {
                Log.w("Exact alarms aren't allowed", e)
            }
        }
        roughly(at, intent)
    }

    private fun roughly(at: Long, intent: PendingIntent) = manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)

    override fun cancel(slot: Slot) = manager.cancel(pending(slot, null))

    private fun pending(slot: Slot, payload: Payload?) = PendingIntent.getBroadcast(
        context, 0, AlarmReceiver.intent(context, slot, payload), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Slots and payloads as intents. The data address keeps the intents of different rules apart. */
internal object Intents {
    const val SCHEME = "clockit-alarm"

    fun uri(slot: Slot): Uri = when (slot) {
        is Slot.Rule -> uri("rule", slot.id)
        is Slot.Snooze -> uri("snooze", "")
        is Slot.Nag -> uri("nag", slot.id)
        is Slot.Check -> uri("check", "")
        is Slot.Chore -> uri("chore", slot.name)
    }

    fun slot(uri: Uri?): Slot? = when (uri?.host) {
        "rule" -> Slot.Rule(uri.lastPathSegment.orEmpty())
        "snooze" -> Slot.Snooze
        "nag" -> Slot.Nag(uri.lastPathSegment.orEmpty())
        "check" -> Slot.Check
        "chore" -> Slot.Chore(uri.lastPathSegment.orEmpty())
        else -> null
    }

    private fun uri(kind: String, id: String) = Uri.Builder().scheme(SCHEME).authority(kind).appendPath(id).build()

    fun put(intent: Intent, payload: Payload): Intent = intent
        .putExtra("rule", payload.ruleId)
        .putExtra("date", payload.date)
        .putExtra("title", payload.title)
        .putExtra("rings", payload.rings)
        .putExtra("message", payload.message)
        .putExtra("snooze", payload.snoozeMin)
        .putExtra("stop", payload.stopAfterMin)

    fun payload(intent: Intent): Payload? {
        return Payload(
            ruleId = intent.getStringExtra("rule") ?: return null,
            date = intent.getStringExtra("date") ?: return null,
            title = intent.getStringExtra("title").orEmpty(),
            rings = intent.getBooleanExtra("rings", true),
            message = intent.getStringExtra("message"),
            snoozeMin = intent.getIntExtra("snooze", 10),
            stopAfterMin = intent.getIntExtra("stop", 10),
        )
    }
}
