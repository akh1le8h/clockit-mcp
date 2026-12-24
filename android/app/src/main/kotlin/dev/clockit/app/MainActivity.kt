package dev.clockit.app

import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.clockit.app.phone.Permissions
import dev.clockit.app.phone.Scanner
import dev.clockit.core.PairLink
import dev.clockit.ui.ClockItApp
import dev.clockit.ui.PairResult
import dev.clockit.ui.Permission
import dev.clockit.ui.Start
import dev.clockit.ui.Theme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), Screen {
    private val graph by lazy { ClockItApplication.graph(this) }
    private var ready by mutableStateOf(false)
    private var start by mutableStateOf<Start?>(null)
    private var opened by mutableIntStateOf(0)
    /** The text of the pairing link the owner is asked about. */
    internal var link by mutableStateOf<String?>(null)
        private set
    private var keepRules by mutableStateOf<CompletableDeferred<Boolean>?>(null)
    private var asked: Permission? = null

    private val dialog: ActivityResultLauncher<String> = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permission = asked ?: return@registerForActivityResult
        asked = null
        // After two refusals Android shows no dialog any more. Then only the settings screen helps.
        val name = Permissions.dialog(permission)
        if (!granted && name != null && !shouldShowRequestPermissionRationale(name) && refusedBefore) openSettings(permission)
        refresh()
    }
    private var refusedBefore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            follow(intent)
        } else {
            // Turning the phone keeps the page and the question.
            opened = savedInstanceState.getInt(OPENED)
            link = savedInstanceState.getString(LINK)
        }
        lifecycleScope.launch {
            graph.clockIt.ready()
            ready = true
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // While the app is in front, Android shows a small notification instead of the full screen.
                graph.ringer.rings.collect { if (it.isNotEmpty()) startActivity(Intent(this@MainActivity, RingActivity::class.java)) }
            }
        }
        setContent {
            if (ready) {
                key(opened) {
                    ClockItApp(graph.clockIt, start, BuildConfig.VERSION_NAME) { onCode, modifier -> Scanner(onCode, modifier) }
                }
                Dialogs {
                    link?.let { PairLink.parse(it, BuildConfig.DEBUG) }?.let { PairDialog(it) }
                    keepRules?.let { KeepRulesDialog(it) }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(OPENED, opened)
        outState.putString(LINK, link)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    override fun onResume() {
        super.onResume()
        graph.clockIt.screen = this
        refresh()
    }

    override fun onDestroy() {
        if (graph.clockIt.screen === this) graph.clockIt.screen = null
        keepRules?.complete(true)
        super.onDestroy()
    }

    private fun refresh() {
        graph.scope.launch { attempt("Refreshing") { graph.clockIt.refresh() } }
    }

    /** A tapped notification, or a `clockit://pair` link from the camera app. */
    private fun follow(intent: Intent) {
        val data = intent.dataString
        if (intent.action == Intent.ACTION_VIEW && data != null) {
            link = data.takeIf { PairLink.parse(it, BuildConfig.DEBUG) != null }
            if (link == null) Toast.makeText(this, R.string.pair_bad_address, Toast.LENGTH_LONG).show()
            return
        }
        start = when (intent.getStringExtra(OPEN)) {
            OPEN_ROUTINE -> Start.Routine
            OPEN_SCREEN_TIME -> Start.ScreenTime
            OPEN_RULE -> intent.getStringExtra(OPEN_ID)?.let { Start.Rule(it) }
            else -> return
        }
        opened++
    }

    // Permissions

    override fun askPermission(permission: Permission) {
        runOnUiThread {
            val name = Permissions.dialog(permission)
            if (name == null) {
                openSettings(permission)
            } else if (graph.permissions.state.value[permission] == true) {
                refresh()
            } else {
                asked = permission
                refusedBefore = shouldShowRequestPermissionRationale(name) || wasAsked(name)
                getPreferences(MODE_PRIVATE).edit().putBoolean(name, true).apply()
                dialog.launch(name)
            }
        }
    }

    private fun wasAsked(name: String) = getPreferences(MODE_PRIVATE).getBoolean(name, false)

    private fun openSettings(permission: Permission) {
        for (intent in Permissions.screens(this, permission)) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
    }

    // Questions

    override suspend fun askToKeepRules(): Boolean {
        val answer = CompletableDeferred<Boolean>()
        keepRules = answer
        return try { answer.await() } finally { keepRules = null }
    }

    @Composable
    private fun Dialogs(content: @Composable () -> Unit) {
        val look by graph.clockIt.look.collectAsStateWithLifecycle()
        val dark = look.theme == Theme.DARK || look.theme == Theme.SYSTEM && isSystemInDarkTheme()
        val accent = colorResource(R.color.accent)
        MaterialTheme(if (dark) darkColorScheme(primary = accent) else lightColorScheme(primary = accent), content = content)
    }

    /** Anybody can put a link on a page or a poster, so the owner decides, and sees which server it is. */
    @Composable
    private fun PairDialog(link: PairLink) {
        val connection by graph.clockIt.connection.collectAsStateWithLifecycle()
        val current = connection.server
        NothingOnTop()
        val text = stringResource(R.string.pair_text, link.server) +
            if (current != null && current != link.server) "\n\n" + stringResource(R.string.pair_replaces, current) else ""
        AlertDialog(
            onDismissRequest = { this.link = null },
            title = { Text(stringResource(R.string.pair_title)) },
            text = {
                Text(text)
                // A tap that went through another app's window doesn't count.
                val view = LocalView.current
                SideEffect { view.rootView.filterTouchesWhenObscured = true }
            },
            confirmButton = {
                TextButton(onClick = {
                    this.link = null
                    pair(link)
                }) { Text(stringResource(R.string.pair_yes)) }
            },
            dismissButton = { TextButton(onClick = { this.link = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    /** Keeps other apps from covering the question, so that nobody agrees to something they can't read. From Android 12 on. */
    @Composable
    private fun NothingOnTop() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        // Android gives it at the installation. Without it, asking would crash.
        if (checkSelfPermission(Manifest.permission.HIDE_OVERLAY_WINDOWS) != PackageManager.PERMISSION_GRANTED) return
        DisposableEffect(Unit) {
            window.setHideOverlayWindows(true)
            onDispose { window.setHideOverlayWindows(false) }
        }
    }

    private fun pair(link: PairLink) {
        lifecycleScope.launch {
            val result = graph.clockIt.pair(link.server, link.secret)
            val message = when (result) {
                PairResult.OK -> R.string.pair_ok
                PairResult.BAD_ADDRESS -> R.string.pair_bad_address
                PairResult.NOT_HTTPS -> R.string.pair_not_https
                PairResult.UNREACHABLE -> R.string.pair_unreachable
                PairResult.NOT_CLOCKIT -> R.string.pair_not_clockit
                PairResult.BAD_CODE -> R.string.pair_bad_code
                PairResult.LOCKED -> R.string.pair_locked
                PairResult.SERVER_TOO_NEW -> R.string.pair_too_new
            }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    @Composable
    private fun KeepRulesDialog(answer: CompletableDeferred<Boolean>) {
        AlertDialog(
            onDismissRequest = { answer.complete(true) },
            title = { Text(stringResource(R.string.unpair_title)) },
            text = { Text(stringResource(R.string.unpair_text)) },
            confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text(stringResource(R.string.unpair_keep)) } },
            dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text(stringResource(R.string.unpair_remove)) } },
        )
    }

    companion object {
        private const val OPENED = "opened"
        private const val LINK = "link"
        private const val OPEN = "open"
        private const val OPEN_ID = "id"
        const val OPEN_ROUTINE = "routine"
        const val OPEN_SCREEN_TIME = "screen_time"
        const val OPEN_RULE = "rule"

        fun pending(context: Context, open: String? = null, id: String? = null): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(OPEN, open).putExtra(OPEN_ID, id)
            return PendingIntent.getActivity(
                context, (open.orEmpty() + id.orEmpty()).hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
