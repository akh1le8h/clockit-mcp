package dev.clockit.app.limit

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.clockit.app.Log

/** A window over every app, for as long as there is something to cover. */
class Overlay(private val context: Context) {
    /** Compose wants to know when a window begins and ends. An activity says that by itself, this has to be told. */
    private class Owner : SavedStateRegistryOwner {
        private val life = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = life
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        fun begin() {
            saved.performRestore(null)
            life.currentState = Lifecycle.State.RESUMED
        }
        fun end() { life.currentState = Lifecycle.State.DESTROYED }
    }

    private val windows = context.getSystemService(WindowManager::class.java)
    private var shown: Triple<Any, ComposeView, Owner>? = null

    /** Shows [content] unless the window for [key] is there already. */
    fun show(key: Any, content: @Composable () -> Unit) {
        if (shown?.first == key) return
        hide()
        val owner = Owner().apply { begin() }
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent(content)
        }
        // It takes the focus, so that a keyboard under it closes.
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) params.fitInsetsTypes = 0
        try {
            windows.addView(view, params)
            shown = Triple(key, view, owner)
        } catch (e: RuntimeException) {
            // The permission can be taken back at any moment.
            Log.w("Android doesn't let us draw over apps", e)
            owner.end()
        }
    }

    fun hide() {
        val (_, view, owner) = shown ?: return
        shown = null
        try {
            windows.removeView(view)
        } catch (e: IllegalArgumentException) {
            Log.w("The window was gone already", e)
        }
        owner.end()
    }
}
