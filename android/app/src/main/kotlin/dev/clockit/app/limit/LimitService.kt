package dev.clockit.app.limit

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.clockit.app.ClockItApplication
import dev.clockit.app.Graph
import dev.clockit.app.Log
import dev.clockit.app.notice.Notifications
import dev.clockit.core.Cover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Watches which app is in front while the screen is on, and covers it once its time is up. Runs only while there is a limit. */
class LimitService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null
    private lateinit var graph: Graph
    private lateinit var overlay: Overlay
    /** Which apps never count or are never covered. */
    private var ignored = emptySet<String>()
    private var free = emptySet<String>()
    private var known = 0L
    private val watcher by lazy { Watcher(graph.usage::events, graph.device::now, graph.device::zone, { ignored }, { free }) }
    /** A button was just tapped. Until Android has said where it led, nothing is drawn again. */
    private var holdUntil = 0L

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) watch() else rest()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        graph = ClockItApplication.graph(this)
        overlay = Overlay(this)
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
        ContextCompat.registerReceiver(this, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, Notifications.LIMITS, graph.notifications.limits(), type)
        } catch (e: Exception) {
            Log.w("Android doesn't allow the limits service now", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (getSystemService(PowerManager::class.java).isInteractive) watch()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screen)
        scope.cancel()
        overlay.hide()
        super.onDestroy()
    }

    private fun rest() {
        watching?.cancel()
        watching = null
        overlay.hide()
    }

    private fun watch() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            while (isActive) {
                val wait = try {
                    step()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("Watching the limits failed", e)
                    LONG
                } ?: break
                delay(wait)
            }
        }
    }

    /** Which apps these are changes rarely, and asking is slow. */
    private fun apps() {
        if (known != 0L && SystemClock.elapsedRealtime() - known < KNOWN_FOR) return
        known = SystemClock.elapsedRealtime()
        ignored = graph.usage.ignored()
        free = free()
    }

    /** One look. How long until the next one, or null when there is nothing left to watch. */
    private suspend fun step(): Long? {
        val limits = graph.prefs.limits.first()
        if (limits.none || !Settings.canDrawOverlays(this) || !graph.usage.allowed()) {
            overlay.hide()
            stopSelf()
            return null
        }
        val call = call()
        val freeUntil = graph.prefs.backIn.first().freeUntil
        val cover = withContext(Dispatchers.Default) {
            apps()
            watcher.look(limits, freeUntil, call)
        }
        // Alarms ring as ever, getting back in is on screen, and the lock screen is nothing to cover.
        val leave = graph.ringer.rings.value.isNotEmpty() || BackInActivity.visible ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (cover == null || leave) overlay.hide() else if (SystemClock.elapsedRealtime() >= holdUntil) show(cover)
        return if (cover != null) SHORT else LONG
    }

    private fun show(cover: Cover) {
        val app = (cover as? Cover.App)?.let { graph.usage.name(it.pkg) }
        val look = graph.clockIt.look.value
        overlay.show(cover to look) {
            dev.clockit.ui.LimitScreen(
                app, cover.minutes, look,
                onClose = { leaveFor(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) },
                onPhone = { leaveFor(Intent(Intent.ACTION_DIAL)) },
                onBackIn = { leaveFor(Intent(this, BackInActivity::class.java)) },
            )
        }
    }

    private fun leaveFor(intent: Intent) {
        holdUntil = SystemClock.elapsedRealtime() + HOLD
        // Drawing over apps is what lets us open a screen from here.
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            overlay.hide()
        } catch (e: Exception) {
            Log.w("Nothing can open this", e)
        }
    }

    private fun call(): Call = when (getSystemService(AudioManager::class.java).mode) {
        AudioManager.MODE_NORMAL -> Call.NONE
        AudioManager.MODE_RINGTONE -> Call.RINGING
        else -> Call.ON
    }

    /** The phone app with its screens for calls, and the clock. */
    private fun free(): Set<String> {
        val telecom = getSystemService(TelecomManager::class.java)
        val phone = listOfNotNull(
            telecom?.defaultDialerPackage,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) telecom?.systemDialerPackage else null,
            packageManager.resolveActivity(Intent(Intent.ACTION_DIAL), 0)?.activityInfo?.packageName,
        )
        val clocks = packageManager.queryIntentActivities(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0).mapNotNull { it.activityInfo?.packageName }
        return (phone + clocks + CALL_SCREENS).toSet() - setOf("android", packageName)
    }

    companion object {
        private const val SHORT = 500L
        private const val LONG = 1_000L
        private const val HOLD = 2_000L
        private const val KNOWN_FOR = 60_000L
        private val CALL_SCREENS = listOf("com.android.incallui", "com.samsung.android.incallui", "com.android.server.telecom", "com.android.phone")

        /** Starts or stops it. Android may refuse a start from the background; then the next chance does it. */
        fun set(context: Context, on: Boolean) {
            try {
                val intent = Intent(context, LimitService::class.java)
                if (on) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
            } catch (e: Exception) {
                Log.i("The limits service can't start now: ${e.javaClass.simpleName}")
            }
        }
    }
}
