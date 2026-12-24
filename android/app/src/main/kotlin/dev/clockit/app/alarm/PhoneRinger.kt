package dev.clockit.app.alarm

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.clockit.app.ClockItApplication
import dev.clockit.app.Log
import dev.clockit.app.WakeLocks
import dev.clockit.app.data.Ring
import dev.clockit.app.notice.Notifications
import dev.clockit.ui.Ringing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The ringing itself belongs to the process, not to the service: if Android refuses to start the service, there is
 * still a sound. The service keeps the process alive, also when the owner swipes the app away.
 */
class PhoneRinger(
    private val context: Context,
    private val scope: CoroutineScope,
    private val notifications: Notifications,
    private val sound: Noise,
    private val now: () -> Long,
    /** Nobody answered in time. */
    private val timeOut: suspend () -> Unit,
) : Ringer {
    private val _rings = MutableStateFlow<List<Ring>>(emptyList())
    val rings: StateFlow<List<Ring>> = _rings
    override val ringing: List<Ring> get() = _rings.value
    private var end: Job? = null
    private var wake: PowerManager.WakeLock? = null

    /** Whether [RingService] is in the foreground. */
    private var inService = false
    /** Whether the sound began while it was. */
    private var soundInService = false
    /** Plays without the service if it takes too long. */
    private var impatience: Job? = null

    @Synchronized
    override fun ring(rings: List<Ring>) {
        if (rings.isEmpty()) return
        val before = _rings.value
        _rings.value = rings
        val length = rings.maxOf { it.at + it.stopAfterMin * 60_000L } - now()
        wake?.release()
        wake = WakeLocks.hold(context, "ring", length.coerceIn(60_000, 60 * 60_000L) + 30_000)
        sound.shake()
        end?.cancel()
        end = scope.launch {
            delay(length.coerceIn(10_000, 60 * 60_000L))
            // On its own, because answering cancels this timer.
            scope.launch { timeOut() }
        }
        if (before != rings) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, RingService::class.java))
            } catch (e: Exception) {
                Log.e("The ringing service can't start, ringing without it", e)
                notifications.ringing(rings)
                play()
            }
        }
        if (inService) play()
        else if (impatience == null) impatience = scope.launch {
            delay(SERVICE_TIME)
            synchronized(this@PhoneRinger) { if (ringing.isNotEmpty() && isActive) play() }
        }
    }

    private fun play() {
        impatience?.cancel()
        soundInService = inService
        sound.play()
    }

    /**
     * Android 17 silences sound that begins without a foreground service, and doesn't say so. So the sound begins when the
     * service is there. If it began earlier after all, it begins again.
     */
    @Synchronized
    fun serviceStarted() {
        inService = true
        if (ringing.isEmpty()) return
        if (!soundInService) sound.stop()
        sound.shake()
        play()
    }

    @Synchronized
    fun serviceEnded() {
        inService = false
        soundInService = false
    }

    @Synchronized
    override fun quiet() {
        sound.stop()
        impatience?.cancel()
        impatience = null
        end?.cancel()
        end = null
        _rings.value = emptyList()
        notifications.stopRinging()
        wake?.release()
        wake = null
    }

    companion object {
        /** Usually it takes a few hundredths of a second. */
        private const val SERVICE_TIME = 1_500L

        /** Two alarms in the same minute ring as one, so the screen shows one. */
        fun shown(rings: List<Ring>): Ringing? = if (rings.isEmpty()) null else Ringing(
            titles = rings.map { it.title }.distinct(),
            asleepSince = rings.firstNotNullOfOrNull { it.asleepSince },
            snoozeMin = rings.minOf { it.snoozeMin },
            stopAfterMin = rings.maxOf { it.stopAfterMin },
        )
    }
}

class RingService : Service() {
    private var watching: Job? = null
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        ClockItApplication.graph(this).ringer.serviceEnded()
        watching?.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = ClockItApplication.graph(this)
        val rings = graph.ringer.ringing
        val notification = graph.notifications.ringingNotification(rings)
        try {
            start(notification)
        } catch (e: Exception) {
            Log.e("No foreground service for ringing, going on without it", e)
            if (rings.isNotEmpty()) graph.notifications.ringing(rings)
            stopSelf()
            return START_NOT_STICKY
        }
        graph.ringer.serviceStarted()
        latest = startId
        if (watching == null) watching = graph.scope.launch(Dispatchers.Main) {
            // Stops by itself, never from outside: Android crashes an app whose service is stopped before it's in the foreground.
            graph.ringer.rings.drop(if (rings.isEmpty()) 1 else 0).collect { if (it.isEmpty()) stopSelf(latest) }
        }
        // Android restarted us after the process died. What was ringing is in the database.
        if (rings.isEmpty()) {
            graph.scope.launch {
                try { graph.scheduler.startOver() } finally { if (graph.ringer.ringing.isEmpty()) stopSelf(startId) }
            }
        }
        return START_STICKY
    }

    private fun start(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                // The type meant for alarm clocks. It needs the exact alarm permission.
                ServiceCompat.startForeground(this, Notifications.RINGING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
                return
            } catch (e: Exception) {
                Log.w("Not as an alarm clock, trying as playback", e)
            }
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, Notifications.RINGING, notification, type)
    }

    companion object {
        fun action(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, ActionReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
