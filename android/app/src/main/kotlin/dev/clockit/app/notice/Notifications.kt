package dev.clockit.app.notice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.clockit.app.Log
import dev.clockit.app.MainActivity
import dev.clockit.app.R
import dev.clockit.app.RingActivity
import dev.clockit.app.alarm.ActionReceiver
import dev.clockit.app.alarm.Intents
import dev.clockit.app.alarm.Notices
import dev.clockit.app.alarm.Payload
import dev.clockit.app.alarm.RingService
import dev.clockit.app.data.Ring
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Every notification of the app. */
class Notifications(private val context: Context) : Notices {
    private val manager = NotificationManagerCompat.from(context)

    init { channels() }

    private fun channels() {
        fun channel(id: String, importance: Int, name: Int, more: NotificationChannelCompat.Builder.() -> Unit = {}) =
            NotificationChannelCompat.Builder(id, importance).setName(context.getString(name)).apply(more).build()

        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        try {
            manager.createNotificationChannelsCompat(
                listOf(
                    // Sound and vibration come from the ringing service.
                    channel(CH_RINGING, NotificationManagerCompat.IMPORTANCE_HIGH, R.string.channel_ringing) { setSound(null, null); setVibrationEnabled(false) },
                    channel(CH_BACKUP, NotificationManagerCompat.IMPORTANCE_HIGH, R.string.channel_ringing_backup) {
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), alarm)
                        setVibrationEnabled(true)
                    },
                    channel(CH_REMINDERS, NotificationManagerCompat.IMPORTANCE_HIGH, R.string.channel_reminders) { setVibrationEnabled(true) },
                    channel(CH_MISSED, NotificationManagerCompat.IMPORTANCE_DEFAULT, R.string.channel_missed),
                    channel(CH_SNOOZED, NotificationManagerCompat.IMPORTANCE_LOW, R.string.channel_snoozed),
                    channel(CH_SUMMARIES, NotificationManagerCompat.IMPORTANCE_DEFAULT, R.string.channel_summaries),
                    channel(CH_PROBLEMS, NotificationManagerCompat.IMPORTANCE_DEFAULT, R.string.channel_problems),
                    channel(CH_LIMITS, NotificationManagerCompat.IMPORTANCE_MIN, R.string.channel_limits) { setShowBadge(false) },
                    channel(CH_CONNECTION, NotificationManagerCompat.IMPORTANCE_MIN, R.string.channel_connection) {
                        setDescription(context.getString(R.string.channel_connection_text))
                        setShowBadge(false)
                    },
                ),
            )
        } catch (e: Exception) {
            Log.e("Notification channels can't be made", e)
        }
    }

    private fun builder(channel: String) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setColor(ACCENT)

    @SuppressLint("MissingPermission")
    private fun show(tag: String?, id: Int, notification: Notification) {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (allowed) manager.notify(tag, id, notification)
    }

    private fun time(at: Long) = CLOCK.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

    // Ringing

    fun ringingNotification(rings: List<Ring>, channel: String = CH_RINGING): Notification {
        val screen = PendingIntent.getActivity(
            context, 0, Intent(context, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = rings.map { it.title }.distinct().joinToString(" · ").ifEmpty { context.getString(R.string.alarm) }
        val snooze = rings.minOfOrNull { it.snoozeMin } ?: 10
        return builder(channel)
            .setContentTitle(title)
            .setContentText(time(rings.minOfOrNull { it.at } ?: System.currentTimeMillis()))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .addAction(0, context.getString(R.string.snooze, snooze), RingService.action(context, ActionReceiver.SNOOZE))
            .addAction(0, context.getString(R.string.dismiss), RingService.action(context, ActionReceiver.DISMISS))
            .build()
    }

    /** Without the service: a notification that itself makes a noise until it's answered. */
    fun ringing(rings: List<Ring>) =
        show(null, RINGING, ringingNotification(rings, CH_BACKUP).apply { flags = flags or Notification.FLAG_INSISTENT })

    fun stopRinging() = manager.cancel(RINGING)

    override fun snoozed(rings: List<Ring>) {
        if (rings.isEmpty()) return manager.cancel(SNOOZED)
        show(
            null, SNOOZED,
            builder(CH_SNOOZED)
                .setContentTitle(rings.map { it.title }.distinct().joinToString(" · "))
                .setContentText(context.getString(R.string.snoozed_until, time(rings.minOf { it.at })))
                .setOngoing(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(MainActivity.pending(context))
                .addAction(0, context.getString(R.string.dismiss), RingService.action(context, ActionReceiver.CANCEL_SNOOZE))
                .build(),
        )
    }

    override fun missed(title: String, at: Long) = show(
        "$title $at", MISSED,
        builder(CH_MISSED)
            .setContentTitle(context.getString(R.string.missed_title, title))
            .setContentText(context.getString(R.string.missed_text, time(at)))
            .setAutoCancel(true)
            .setContentIntent(MainActivity.pending(context))
            .build(),
    )

    // Reminders

    override fun remind(payload: Payload) {
        val intent = Intents.put(
            Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.REMINDER_DISMISSED)
                .setData(Intents.uri(dev.clockit.app.alarm.Slot.Nag(payload.ruleId))),
            payload,
        )
        val dismissed = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Taken away first, so that it makes a sound again.
        manager.cancel(payload.ruleId, REMINDER)
        show(
            payload.ruleId, REMINDER,
            builder(CH_REMINDERS)
                .setContentTitle(payload.title)
                .setContentText(payload.message)
                .setStyle(payload.message?.let { NotificationCompat.BigTextStyle().bigText(it) })
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(false)
                .setContentIntent(MainActivity.pending(context, MainActivity.OPEN_RULE, payload.ruleId))
                .setDeleteIntent(dismissed)
                .addAction(0, context.getString(R.string.dismiss), dismissed)
                .build(),
        )
    }

    override fun clear(ruleId: String) = manager.cancel(ruleId, REMINDER)

    // Problems

    override fun tooLate(title: String, at: Long) = show(
        "$title $at", TOO_LATE,
        problem(context.getString(R.string.too_late_title, title), context.getString(R.string.too_late_text, time(at))),
    )

    fun unreachable() = show(null, UNREACHABLE, problem(context.getString(R.string.unreachable_title), context.getString(R.string.unreachable_text)))
    fun reachable() = manager.cancel(UNREACHABLE)
    fun tooOld() = show(null, TOO_OLD, problem(context.getString(R.string.too_old_title), context.getString(R.string.too_old_text)))

    private fun problem(title: String, text: String) = builder(CH_PROBLEMS)
        .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setAutoCancel(true).setOnlyAlertOnce(true).setContentIntent(MainActivity.pending(context)).build()

    // Summaries

    fun summary(title: String, text: String, open: String) = show(
        null, if (open == MainActivity.OPEN_ROUTINE) SUMMARY else WEEKLY,
        builder(CH_SUMMARIES)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(MainActivity.pending(context, open)).build(),
    )

    // Limits

    fun limits(): Notification = builder(CH_LIMITS)
        .setContentTitle(context.getString(R.string.limits_on))
        .setOngoing(true).setShowWhen(false).setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(MainActivity.pending(context, MainActivity.OPEN_SCREEN_TIME))
        .build()

    // Connection

    fun connection(connected: Boolean): Notification = builder(CH_CONNECTION)
        .setContentTitle(context.getString(if (connected) R.string.connected else R.string.connecting))
        .setOngoing(true).setShowWhen(false).setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(MainActivity.pending(context))
        .build()

    fun updateConnection(connected: Boolean) = show(null, CONNECTION, connection(connected))

    companion object {
        const val RINGING = 1
        const val CONNECTION = 2
        private const val SNOOZED = 3
        private const val MISSED = 4
        private const val REMINDER = 5
        private const val TOO_LATE = 6
        private const val UNREACHABLE = 7
        private const val TOO_OLD = 8
        private const val SUMMARY = 9
        private const val WEEKLY = 10
        const val LIMITS = 11

        const val CH_RINGING = "ringing"
        const val CH_BACKUP = "ringing_backup"
        const val CH_REMINDERS = "reminders"
        const val CH_MISSED = "missed"
        const val CH_SNOOZED = "snoozed"
        const val CH_SUMMARIES = "summaries"
        const val CH_PROBLEMS = "problems"
        const val CH_CONNECTION = "connection"
        const val CH_LIMITS = "limits"

        private const val ACCENT = 0xFFE8590C.toInt()
        private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
