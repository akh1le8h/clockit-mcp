package dev.clockit.app.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import dev.clockit.app.Log
import dev.clockit.app.alarm.SystemAlarms
import dev.clockit.app.notice.Notifications
import dev.clockit.ui.Permission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Why an alarm would only vibrate right now. */
enum class Silence {
    VOLUME, DO_NOT_DISTURB;

    companion object {
        /** [alarmsAllowed]: whether Do Not Disturb lets alarms through when it's on. Null before Android 11, where nobody may ask. */
        fun find(volume: Int, filter: Int, alarmsAllowed: Boolean?): Silence? = when {
            filter == NotificationManager.INTERRUPTION_FILTER_NONE -> DO_NOT_DISTURB
            // Do Not Disturb turns the volume down to 0 as well.
            filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && !(alarmsAllowed ?: (volume > 0)) -> DO_NOT_DISTURB
            volume == 0 -> VOLUME
            else -> null
        }
    }
}

/** What Android allows us at the moment, and the way to change it. */
class Permissions(private val context: Context, private val usage: PhoneUsage) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Map<Permission, Boolean>> = _state
    fun refresh() { _state.value = read() }
    fun overlay() = Settings.canDrawOverlays(context)

    private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun read(): Map<Permission, Boolean> = mapOf(
        Permission.NOTIFICATIONS to NotificationManagerCompat.from(context).areNotificationsEnabled(),
        Permission.FULL_SCREEN to (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
            ),
        Permission.EXACT_ALARMS to SystemAlarms(context).exactAllowed(),
        Permission.USAGE to usage.allowed(),
        Permission.OVERLAY to Settings.canDrawOverlays(context),
        Permission.CALENDAR to has(Manifest.permission.READ_CALENDAR),
        Permission.BATTERY to context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
        Permission.CAMERA to has(Manifest.permission.CAMERA),
    ) + silence().let { mapOf(Permission.ALARM_VOLUME to (it != Silence.VOLUME), Permission.DO_NOT_DISTURB to (it != Silence.DO_NOT_DISTURB)) }

    /** The names from docs/PROTOCOL.md. The camera is nobody else's business, and neither are the owner's limits. */
    fun forServer(): Map<String, Boolean> {
        val now = read()
        val sound = now[Permission.ALARM_VOLUME] != false && now[Permission.DO_NOT_DISTURB] != false
        return (now - setOf(Permission.CAMERA, Permission.OVERLAY, Permission.ALARM_VOLUME, Permission.DO_NOT_DISTURB)).mapKeys { it.key.name.lowercase() } +
            ("alarm_sound" to sound) + ("reminders" to reminders())
    }

    /** Whether the owner has left the channel for reminders on. */
    private fun reminders(): Boolean {
        val channel = NotificationManagerCompat.from(context).getNotificationChannelCompat(Notifications.CH_REMINDERS)
        return channel == null || channel.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    private fun silence(): Silence? {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val allowed = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) null else try {
            notifications.consolidatedNotificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS != 0
        } catch (e: RuntimeException) {
            Log.w("The rules of Do Not Disturb can't be read", e)
            null
        }
        val volume = context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM)
        return Silence.find(volume, notifications.currentInterruptionFilter, allowed)
    }

    companion object {
        /** The permission to ask for with a dialog, or null when there is only a settings screen. */
        fun dialog(permission: Permission): String? = when (permission) {
            Permission.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null
            Permission.CALENDAR -> Manifest.permission.READ_CALENDAR
            Permission.CAMERA -> Manifest.permission.CAMERA
            else -> null
        }

        /** Settings screens, best first. Not every phone has every one. */
        @SuppressLint("BatteryLife")
        fun screens(context: Context, permission: Permission): List<Intent> {
            val ours = Uri.fromParts("package", context.packageName, null)
            val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ours)
            val best = when (permission) {
                Permission.NOTIFICATIONS -> listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                Permission.FULL_SCREEN ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) listOf(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, ours)) else emptyList()
                Permission.EXACT_ALARMS ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, ours)) else emptyList()
                Permission.USAGE -> listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, ours), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                Permission.BATTERY -> listOf(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, ours),
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                )
                Permission.OVERLAY -> listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, ours), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                Permission.ALARM_VOLUME -> listOf(Intent(Settings.ACTION_SOUND_SETTINGS))
                Permission.DO_NOT_DISTURB -> listOf(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS), Intent(Settings.ACTION_SOUND_SETTINGS))
                Permission.CALENDAR, Permission.CAMERA -> emptyList()
            }
            return best + details
        }
    }
}
