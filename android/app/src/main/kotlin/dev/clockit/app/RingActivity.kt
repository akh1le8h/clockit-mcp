package dev.clockit.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.clockit.app.alarm.PhoneRinger
import dev.clockit.ui.Look
import dev.clockit.ui.RingingScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The alarm over the lock screen. Leaving it doesn't stop the ringing, only an answer does. */
class RingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()

        val graph = ClockItApplication.graph(this)
        // Before the first unlock the chosen look can't be read.
        val look = if (graph.device.storageOpen()) graph.clockIt.look.value else Look()
        lifecycleScope.launch {
            graph.ringer.rings.first { it.isEmpty() }
            finishAndRemoveTask()
        }
        setContent {
            val rings by graph.ringer.rings.collectAsStateWithLifecycle()
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(1_000 - now % 1_000)
                }
            }
            PhoneRinger.shown(rings)?.let { ringing ->
                RingingScreen(
                    ringing = ringing,
                    now = now,
                    look = look,
                    onDismiss = { graph.scope.launch { graph.scheduler.dismiss() } },
                    onSnooze = { graph.scope.launch { graph.scheduler.snooze() } },
                )
            }
        }
    }
}
