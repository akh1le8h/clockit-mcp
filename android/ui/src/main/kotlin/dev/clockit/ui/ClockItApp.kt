package dev.clockit.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Where the app opens. */
sealed interface Start {
    /** The five steps that connect a new phone. */
    data object Connect : Start
    data object Home : Start
    data object ScreenTime : Start
    data object Routine : Start
    data class Rule(val id: String) : Start
}

/**
 * The whole app. [start] null means: Connect while the phone isn't paired, Home otherwise. Put it in an
 * edge-to-edge activity and recreate it with another [start] (inside `key`) to follow a tapped notification.
 *
 * [scanner] shows the camera and calls `onCode` with the text of each QR code it sees. It is only shown
 * once [Permission.CAMERA] is granted, fills the modifier it gets, and may call `onCode` repeatedly.
 */
@Composable
fun ClockItApp(
    clockIt: ClockIt,
    start: Start? = null,
    version: String = "0.1.0",
    scanner: @Composable (onCode: (String) -> Unit, modifier: Modifier) -> Unit,
) {
    Box(Modifier)
}
