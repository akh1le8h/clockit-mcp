package dev.clockit.app.phone

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import dev.clockit.core.Days
import dev.clockit.core.Interval
import dev.clockit.core.UsageEvent
import java.util.concurrent.ConcurrentHashMap

/** Reads what Android noted about the use of the phone. Nothing here watches the screen. */
class PhoneUsage(private val context: Context) {
    private val stats = context.getSystemService(UsageStatsManager::class.java)
    private val packages = context.packageManager

    fun allowed(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        if (mode != AppOpsManager.MODE_DEFAULT) return mode == AppOpsManager.MODE_ALLOWED
        return context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
    }

    /** Null without access. */
    fun events(from: Long, to: Long): List<UsageEvent>? {
        if (!allowed()) return null
        val events = stats.queryEvents(from, to) ?: return null
        val list = ArrayList<UsageEvent>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            UsageMapper.map(event.eventType, event.timeStamp, event.packageName)?.let(list::add)
        }
        list.sortBy { it.at }
        val secure = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
        return if (secure && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) list else UsageMapper.withLocks(list)
    }

    /** Unlock to lock, for the last two days. Null without access. */
    fun activity(now: Long): List<Interval>? = events(now - 48 * 3_600_000L, now)?.let { Days.activity(it, now) }

    /** Packages whose use doesn't count as use of an app. */
    fun ignored(): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launchers = packages.queryIntentActivities(home, 0).mapNotNull { it.activityInfo?.packageName }
        // Settings contains a stand-in launcher for the first start.
        return (launchers - SETTINGS).toSet() + context.packageName + "com.android.systemui" + "android"
    }

    private val names = ConcurrentHashMap<String, String>()

    /** An app's name, or its package name when it's gone. */
    fun name(pkg: String): String = names.getOrPut(pkg) {
        try {
            packages.getApplicationLabel(packages.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    private companion object { const val SETTINGS = "com.android.settings" }
}

/** Android's event numbers as [UsageEvent]s. Some have no public name on older versions, hence the plain numbers. */
object UsageMapper {
    fun map(type: Int, at: Long, pkg: String?): UsageEvent? {
        val kind = when (type) {
            1 -> UsageEvent.Type.APP_FRONT      // ACTIVITY_RESUMED, before Android 10 MOVE_TO_FOREGROUND
            2 -> UsageEvent.Type.APP_BACK       // ACTIVITY_PAUSED, before MOVE_TO_BACKGROUND
            15 -> UsageEvent.Type.SCREEN_ON     // SCREEN_INTERACTIVE
            16 -> UsageEvent.Type.SCREEN_OFF    // SCREEN_NON_INTERACTIVE
            17 -> UsageEvent.Type.LOCK          // KEYGUARD_SHOWN
            18 -> UsageEvent.Type.UNLOCK        // KEYGUARD_HIDDEN
            26 -> UsageEvent.Type.SHUTDOWN      // DEVICE_SHUTDOWN
            27 -> UsageEvent.Type.STARTUP       // DEVICE_STARTUP
            else -> return null
        }
        val app = kind == UsageEvent.Type.APP_FRONT || kind == UsageEvent.Type.APP_BACK
        if (app && pkg == null) return null
        return UsageEvent(at, kind, if (app) pkg else null)
    }

    /**
     * Phones without a lock screen note no unlocks: there, the screen going on and off counts. Android 8 notes neither:
     * there, the first app after a pause counts as an unlock and the last one as a lock.
     */
    fun withLocks(events: List<UsageEvent>): List<UsageEvent> {
        if (events.any { it.type == UsageEvent.Type.UNLOCK }) return events
        if (events.any { it.type == UsageEvent.Type.SCREEN_ON }) {
            return events.filter { it.type != UsageEvent.Type.LOCK }.flatMap {
                when (it.type) {
                    UsageEvent.Type.SCREEN_ON -> listOf(it, UsageEvent(it.at, UsageEvent.Type.UNLOCK))
                    UsageEvent.Type.SCREEN_OFF -> listOf(it, UsageEvent(it.at, UsageEvent.Type.LOCK))
                    else -> listOf(it)
                }
            }
        }
        val result = ArrayList<UsageEvent>()
        var inFront: String? = null
        var leftAt: Long? = null
        for (event in events) {
            when (event.type) {
                UsageEvent.Type.APP_FRONT -> {
                    val left = leftAt
                    if (inFront == null && (left == null || event.at - left > GAP)) {
                        left?.let { result += UsageEvent(it, UsageEvent.Type.LOCK) }
                        result += UsageEvent(event.at, UsageEvent.Type.UNLOCK)
                    }
                    inFront = event.pkg
                }
                UsageEvent.Type.APP_BACK -> if (event.pkg == inFront) { inFront = null; leftAt = event.at }
                else -> Unit
            }
            result += event
        }
        val left = leftAt
        if (inFront == null && left != null) result += UsageEvent(left, UsageEvent.Type.LOCK)
        return result.sortedBy { it.at }
    }

    private const val GAP = 60_000L
}
