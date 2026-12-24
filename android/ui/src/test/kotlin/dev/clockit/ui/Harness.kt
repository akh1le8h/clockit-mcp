package dev.clockit.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import java.util.TimeZone

/** Shows screens in a real activity of any size, with the status bar of the design's frames. */
internal class Harness(val compose: ComposeTestRule) {
    private var controller: ActivityController<ComponentActivity>? = null
    private var shown: @Composable () -> Unit = {}

    fun show(width: Int = 360, height: Int = 800, fontScale: Float = 1f, content: @Composable () -> Unit) {
        TimeZone.setDefault(TimeZone.getTimeZone(Design.zone))
        val side = if (width > height) "land" else "port"
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-$side-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        shown = content
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        fill()
    }

    private fun fill() {
        controller!!.get().setContent {
            CompositionLocalProvider(LocalInsets provides WindowInsets(top = 30.dp), content = shown)
        }
        compose.waitForIdle()
    }

    fun app(fake: FakeClockIt, start: Start? = Start.Home, width: Int = 360, height: Int = 800, fontScale: Float = 1f) =
        show(width, height, fontScale) { ClockItApp(fake, start, scanner = { _, modifier -> SampleScanner(modifier) }) }

    /** Turns the phone, or anything else that makes a new activity from the saved state. */
    fun recreate() {
        controller!!.recreate()
        fill()
    }

    fun back() {
        controller!!.get().onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
    }

    fun text(text: String): SemanticsNodeInteraction = compose.onAllNodes(hasText(text)).onFirst()
    fun lastText(text: String): SemanticsNodeInteraction = compose.onAllNodes(hasText(text)).onLast()
    fun label(label: String): SemanticsNodeInteraction = compose.onAllNodes(hasContentDescription(label)).onFirst()

    fun tap(text: String) = text(text).performClick().also { compose.waitForIdle() }
    fun tapLast(text: String) = lastText(text).performClick().also { compose.waitForIdle() }
    fun tapLabel(label: String) = label(label).performClick().also { compose.waitForIdle() }

    /** Taps what a screen reader announces with this action. */
    fun tapLabeled(action: String) {
        compose.onAllNodes(SemanticsMatcher("does \"$action\"") { it.config.getOrNull(SemanticsActions.OnClick)?.label == action }).onFirst().performClick()
        compose.waitForIdle()
    }

    fun picture(): Bitmap {
        compose.waitForIdle()
        val view = controller!!.get().window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }
}

/** Stands in for the camera: a QR code where the design has one. */
@Composable
private fun SampleScanner(modifier: Modifier) = Box(modifier) {
    Sym(R.drawable.ic_qr, Modifier.align(Alignment.TopCenter).padding(top = 37.dp), size = 84.dp, tint = Color.White)
}
