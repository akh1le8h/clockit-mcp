package dev.clockit.app.limit

import android.os.Bundle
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
import dev.clockit.app.ClockItApplication
import dev.clockit.core.Limiting
import dev.clockit.ui.BackInScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The wait and the sentence that free the phone for a while once the day's limit is used up. */
class BackInActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = ClockItApplication.graph(this)
        val look = graph.clockIt.look.value
        setContent {
            val backIn by graph.prefs.backIn.collectAsStateWithLifecycle(null)
            var now by remember { mutableLongStateOf(graph.device.now()) }
            LaunchedEffect(Unit) {
                while (true) {
                    now = graph.device.now()
                    // A wait that wasn't used in time begins anew, and so does one that never began.
                    if (!Limiting.waiting(graph.prefs.backIn.first().asked, now)) graph.prefs.askBackIn(now)
                    delay(1_000 - now % 1_000)
                }
            }
            val asked = backIn?.asked?.takeIf { Limiting.waiting(it, now) } ?: now
            BackInScreen(
                now, asked + Limiting.WAIT, look,
                onBack = { finish() },
                onUnlock = {
                    lifecycleScope.launch {
                        graph.prefs.grantBackIn(graph.device.now() + Limiting.GRACE)
                        finishAndRemoveTask()
                    }
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    companion object {
        /** While it is on screen, nothing is drawn over it. */
        @Volatile var visible = false
            private set
    }
}
