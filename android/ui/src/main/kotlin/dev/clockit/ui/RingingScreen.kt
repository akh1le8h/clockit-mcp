package dev.clockit.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The full-screen alarm, for the alarm activity. [now] is the time to show. Wrap nothing around it, it brings its theme. */
@Composable
fun RingingScreen(ringing: Ringing, now: Long, look: Look = Look(), onDismiss: () -> Unit, onSnooze: () -> Unit) {
    Box(Modifier)
}
