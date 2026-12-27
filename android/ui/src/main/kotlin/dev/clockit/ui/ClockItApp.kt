package dev.clockit.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch

/** Where the app opens. */
sealed interface Start {
    /** The five steps that connect a new phone. */
    data object Connect : Start
    data object Home : Start
    data object ScreenTime : Start
    data object Routine : Start
    data class Rule(val id: String) : Start
}

private object Page {
    const val WELCOME = "welcome"
    const val SERVER = "server"
    const val PAIR = "pair"
    const val AGENT = "agent"
    const val DONE = "done"
    const val HOME = "home"
    const val NEW_RULE = "new-rule"
    const val RULE = "rule/{id}"
    const val SCREEN_TIME = "screen-time"
    const val APP = "app/{pkg}"
    const val APPS = "apps"
    const val ROUTINE = "routine"
    const val STATISTICS = "statistics"
    const val SETTINGS = "settings"
}

private fun Tab.page() = when (this) {
    Tab.HOME -> Page.HOME
    Tab.SCREEN_TIME -> Page.SCREEN_TIME
    Tab.ROUTINE -> Page.ROUTINE
}

/** Home is always at the bottom, so back leads there from every other tab. */
private fun NavHostController.openTab(tab: Tab) {
    // On a page below its own tab, the tab leads back to the top of it
    if (popBackStack(tab.page(), inclusive = false)) return
    navigate(tab.page()) {
        popUpTo(Page.HOME) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun NavHostController.toHome() = navigate(Page.HOME) {
    popUpTo(graph.id) { inclusive = true }
    launchSingleTop = true
}

/**
 * The whole app. [start] null means Home, but the welcome page the first time. Put it in an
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
    val look by clockIt.look.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    // Outlives single screens, so an action finishes after its screen has closed
    val scope = rememberCoroutineScope()
    val act: (suspend ClockIt.() -> Unit) -> Unit = { action -> scope.launch { clockIt.action() } }
    // Decided once: being unpaired later doesn't throw the owner out of the app
    val first = rememberSaveable {
        when (start) {
            Start.Connect -> Page.WELCOME
            Start.Home -> Page.HOME
            Start.ScreenTime -> Page.SCREEN_TIME
            Start.Routine -> Page.ROUTINE
            is Start.Rule -> "rule/" + start.id
            null -> if (clockIt.connection.value.state == Connection.State.NOT_PAIRED && !clockIt.welcomed.value) Page.WELCOME else Page.HOME
        }
    }

    var opened by rememberSaveable { mutableStateOf(first == Page.WELCOME || first == Page.HOME) }

    ClockItTheme(look) {
        CompositionLocalProvider(LocalOpenTab provides nav::openTab) {
            NavHost(
                nav,
                startDestination = if (first == Page.WELCOME) Page.WELCOME else Page.HOME,
                enterTransition = { fadeIn(tween(150)) },
                exitTransition = { fadeOut(tween(150)) },
                popEnterTransition = { fadeIn(tween(150)) },
                popExitTransition = { fadeOut(tween(150)) },
            ) {
                composable(Page.WELCOME) { WelcomeScreen(onNext = { nav.navigate(Page.SERVER) }, onLook = { nav.toHome() }) }
                composable(Page.SERVER) {
                    ServerScreen({ nav.popBackStack() }, { clockIt.openUrl(DEPLOY_URL) }) { nav.navigate(Page.PAIR) }
                }
                composable(Page.PAIR) {
                    val again = rememberSaveable { clockIt.connection.value.state != Connection.State.NOT_PAIRED }
                    PairScreen(clockIt, scanner, { nav.popBackStack() }) {
                        // Paired again from Home or Settings: straight back to Home. The first time: on to the agent
                        if (!again || !nav.popBackStack(Page.HOME, inclusive = false)) nav.navigate(Page.AGENT) { popUpTo(Page.PAIR) { inclusive = true } }
                    }
                }
                composable(Page.AGENT) {
                    AgentScreen(clockIt, { nav.popBackStack() }) {
                        // Opened from Settings: back there
                        if (nav.previousBackStackEntry?.destination?.route == Page.SETTINGS) nav.popBackStack() else nav.navigate(Page.DONE)
                    }
                }
                composable(Page.DONE) { DoneScreen(clockIt) { nav.toHome() } }
                composable(Page.HOME) {
                    LaunchedEffect(Unit) { act { setWelcomed() } }
                    HomeScreen(
                        clockIt, act,
                        onSettings = { nav.navigate(Page.SETTINGS) },
                        onNewRule = { nav.navigate(Page.NEW_RULE) },
                        onRule = { nav.navigate("rule/$it") },
                        onPair = { nav.navigate(Page.PAIR) },
                        onConnect = { nav.navigate(Page.SERVER) },
                    )
                }
                composable(Page.NEW_RULE) { NewRuleScreen(clockIt, act) { nav.popBackStack() } }
                composable(Page.RULE) { entry -> RuleScreen(clockIt, entry.arguments?.getString("id").orEmpty(), act) { nav.popBackStack() } }
                composable(Page.SCREEN_TIME) { ScreenTimeScreen(clockIt, act) { nav.navigate("app/$it") } }
                composable(Page.APP) { entry -> AppScreen(clockIt, entry.arguments?.getString("pkg").orEmpty(), act) { nav.popBackStack() } }
                composable(Page.ROUTINE) { RoutineScreen(clockIt, act, onApps = { nav.navigate(Page.APPS) }) { nav.navigate(Page.STATISTICS) } }
                composable(Page.APPS) {
                    // With the tabs from Routine, without them from Settings, like the page it was opened from
                    val fromRoutine = rememberSaveable { nav.previousBackStackEntry?.destination?.route == Page.ROUTINE }
                    AppsScreen(clockIt, if (fromRoutine) Tab.ROUTINE else null, act) { nav.popBackStack() }
                }
                composable(Page.STATISTICS) { StatisticsScreen(clockIt) { nav.popBackStack() } }
                composable(Page.SETTINGS) {
                    SettingsScreen(
                        clockIt, version, act,
                        onBack = { nav.popBackStack() },
                        onApps = { nav.navigate(Page.APPS) },
                        onPair = { nav.navigate(Page.PAIR) },
                        onConnect = { nav.navigate(Page.SERVER) },
                        onAgent = { nav.navigate(Page.AGENT) },
                        onUnpaired = { nav.toHome() },
                    )
                }
            }
        }
    }
    // Other pages open on top of Home, so that back leads there
    LaunchedEffect(Unit) {
        if (!opened) nav.navigate(first)
        opened = true
    }
}
