package dev.clockit.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.Settings
import dev.clockit.core.Words

private const val REPOSITORY = "akh1le8h/clockit-mcp"
private const val USUAL_CHECK = "22:00"

private enum class Sheet { CHECK, SERVER }

@Composable
internal fun SettingsScreen(
    clockIt: ClockIt,
    version: String,
    act: (suspend ClockIt.() -> Unit) -> Unit,
    onBack: () -> Unit,
    onApps: () -> Unit,
    onPair: () -> Unit,
    onConnect: () -> Unit,
    onAgent: () -> Unit,
    onUnpaired: () -> Unit,
) {
    val look by clockIt.look.collectAsStateWithLifecycle()
    val settings by clockIt.settings.collectAsStateWithLifecycle()
    val categories by clockIt.appCategories.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val limits by clockIt.limits.collectAsStateWithLifecycle()
    val connection by clockIt.connection.collectAsStateWithLifecycle()
    val now by clockIt.now.collectAsStateWithLifecycle()
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }

    fun set(change: Settings) = act { setSettings(change) }

    Screen(
        bottom = 24.dp,
        covered = sheet != null,
        over = {
            CheckSheet(sheet == Sheet.CHECK, settings.calendarCheck, { sheet = null }) {
                set(settings.copy(calendarCheck = it))
                sheet = null
            }
            ServerSheet(
                sheet == Sheet.SERVER, connection, now, { sheet = null },
                onSetup = {
                    connection.server?.let { clockIt.openUrl(it.trimEnd('/') + "/setup") }
                    sheet = null
                },
                onPair = {
                    sheet = null
                    onPair()
                },
                onDisconnect = {
                    sheet = null
                    act { unpair() }
                    onUnpaired()
                },
            )
        },
    ) {
        BackBar(stringResource(R.string.settings), onBack)
        Section(R.string.appearance)
        AppearancePanel(look) { act { setLook(it) } }

        Section(R.string.screen_time)
        RowsPanel(listOf(categories.size), line = colors.border) { count ->
            ListRow(
                R.drawable.ic_apps, stringResource(R.string.apps), if (count == 0) stringResource(R.string.none_chosen) else stringResource(R.string.n_chosen, count),
                Modifier.clickable(role = Role.Button, onClick = onApps),
            ) { Chevron() }
        }

        Section(R.string.calendar)
        RowsPanel(listOf(settings.calendarCheck), line = colors.border) { at ->
            ListRow(
                R.drawable.ic_calendar, stringResource(R.string.check_calendar),
                if (at != null) stringResource(R.string.every_night_at, at) else stringResource(R.string.off),
                Modifier.clickable(role = Role.Button) { sheet = Sheet.CHECK },
            ) { Chevron() }
        }

        Section(R.string.notifications)
        RowsPanel(Note.entries, line = colors.border) { note ->
            val on = when (note) {
                Note.SUMMARY -> settings.dailySummary
                Note.SYNC -> settings.syncProblems
                Note.WEEKLY -> settings.weeklyReport
            }
            ListRow(
                note.icon, stringResource(note.title), stringResource(note.text),
                Modifier.switchRow(on) {
                    set(
                        when (note) {
                            Note.SUMMARY -> settings.copy(dailySummary = it)
                            Note.SYNC -> settings.copy(syncProblems = it)
                            Note.WEEKLY -> settings.copy(weeklyReport = it)
                        },
                    )
                },
            ) { SwitchLook(on) }
        }

        Section(R.string.phone_permissions)
        // Full-screen alarms are allowed on most phones, so they only get a row when they aren't. Drawing over other apps is
        // only needed with a limit.
        val needs = Need.entries.filter {
            (it != Need.FULL_SCREEN || permissions[Permission.FULL_SCREEN] == false) && (it != Need.OVERLAY || !limits.none)
        }
        RowsPanel(needs, line = colors.border) { need ->
            val granted = permissions[need.permission] == true
            ListRow(
                need.icon, stringResource(need.title), stringResource(need.text),
                Modifier.clickable(role = Role.Button) { clockIt.ask(need.permission) },
                badge = { Badge(stringResource(if (granted) R.string.allowed else R.string.fix), if (granted) colors.success else colors.warning) },
            )
        }

        Section(R.string.connection)
        RowsPanel(Link.entries, line = colors.border) { link ->
            when (link) {
                Link.SERVER -> ListRow(
                    R.drawable.ic_link, stringResource(R.string.server), stringResource(R.string.server_text),
                    Modifier.clickable(role = Role.Button) { if (connection.state == Connection.State.NOT_PAIRED) onConnect() else sheet = Sheet.SERVER },
                    badge = {
                        when (connection.state) {
                            Connection.State.CONNECTED -> Badge(stringResource(R.string.badge_connected), colors.success)
                            Connection.State.OFFLINE -> Badge(stringResource(R.string.badge_offline), colors.warning)
                            Connection.State.REJECTED -> Badge(stringResource(R.string.pair_again), colors.danger)
                            Connection.State.NOT_PAIRED -> Badge(stringResource(R.string.not_paired), colors.text2)
                        }
                    },
                )
                Link.LAPTOP -> {
                    val latest = connection.laptops.maxByOrNull { it.lastSeen ?: 0 }
                    val seen = latest?.lastSeen
                    val more = connection.laptops.size - 1
                    ListRow(
                        R.drawable.ic_laptop, stringResource(R.string.laptop_helper),
                        when {
                            latest == null -> stringResource(R.string.no_laptop)
                            seen == null -> latest.name
                            else -> "${latest.name} · ${Words.ago(seen, now, zone())}"
                        } + if (more > 0) " · " + stringResource(R.string.and_more, more) else "",
                        Modifier.clickable(enabled = connection.server != null, role = Role.Button) {
                            connection.server?.let { clockIt.openUrl(it.trimEnd('/') + "/setup") }
                        },
                    ) { Chevron() }
                }
                Link.AGENT -> {
                    val before = connection.server == null
                    ListRow(
                        R.drawable.ic_sync, stringResource(if (before) R.string.connect_agent else R.string.pair_agent_again),
                        stringResource(if (before) R.string.connect_agent_settings_text else R.string.pair_agent_again_text),
                        Modifier.clickable(role = Role.Button, onClick = if (before) onConnect else onAgent),
                    ) { Chevron() }
                }
            }
        }

        Section(R.string.about)
        RowsPanel(About.entries, line = colors.border) { about ->
            when (about) {
                About.VERSION -> ListRow(
                    R.drawable.ic_notes, stringResource(R.string.version), stringResource(R.string.version_text, version),
                    Modifier.clickable(role = Role.Button) { clockIt.openUrl("https://github.com/$REPOSITORY/blob/main/LICENSE") },
                ) { Chevron() }
                About.SOURCE -> ListRow(
                    R.drawable.ic_link, stringResource(R.string.source_code), REPOSITORY,
                    Modifier.clickable(role = Role.Button) { clockIt.openUrl("https://github.com/$REPOSITORY") },
                ) { Chevron() }
            }
        }
    }
}

private enum class Note(@param:DrawableRes val icon: Int, @param:StringRes val title: Int, @param:StringRes val text: Int) {
    SUMMARY(R.drawable.ic_routine, R.string.daily_summary, R.string.daily_summary_text),
    SYNC(R.drawable.ic_sync, R.string.sync_problems, R.string.sync_problems_text),
    WEEKLY(R.drawable.ic_chart, R.string.weekly_report, R.string.weekly_report_text),
}

private enum class Need(val permission: Permission, @param:DrawableRes val icon: Int, @param:StringRes val title: Int, @param:StringRes val text: Int) {
    EXACT(Permission.EXACT_ALARMS, R.drawable.ic_alarm, R.string.need_alarms, R.string.need_alarms_text),
    FULL_SCREEN(Permission.FULL_SCREEN, R.drawable.ic_lock, R.string.need_full_screen, R.string.allow_full_screen_text),
    USAGE(Permission.USAGE, R.drawable.ic_chart, R.string.need_usage, R.string.need_usage_text),
    OVERLAY(Permission.OVERLAY, R.drawable.ic_lock, R.string.need_overlay, R.string.need_overlay_text),
    CALENDAR(Permission.CALENDAR, R.drawable.ic_calendar, R.string.calendar, R.string.need_calendar_text),
    NOTIFICATIONS(Permission.NOTIFICATIONS, R.drawable.ic_bell, R.string.notifications, R.string.need_notifications_text),
    BATTERY(Permission.BATTERY, R.drawable.ic_warning, R.string.need_battery, R.string.need_battery_text),
}

private enum class Link { SERVER, LAPTOP, AGENT }

private enum class About { VERSION, SOURCE }

@Composable
private fun Section(@StringRes title: Int) = Txt(stringResource(title), 13, SemiBold, colors.text2, Modifier.semantics { heading() })

@Composable
internal fun Accent.label() = stringResource(
    when (this) {
        Accent.EMBER -> R.string.ember
        Accent.OCEAN -> R.string.ocean
        Accent.IRIS -> R.string.iris
        Accent.TEAL -> R.string.teal
        Accent.ROSE -> R.string.rose
        Accent.GRAPHITE -> R.string.graphite
    },
)

@Composable
private fun AppearancePanel(look: Look, onChange: (Look) -> Unit) = Panel(line = colors.border, gap = 14.dp) {
    Txt(stringResource(R.string.theme), 15, Bold)
    Segments(
        Theme.entries, look.theme,
        {
            stringResource(
                when (it) {
                    Theme.LIGHT -> R.string.light
                    Theme.DARK -> R.string.dark
                    Theme.SYSTEM -> R.string.system
                },
            )
        },
        9.dp,
    ) { onChange(look.copy(theme = it)) }
    Line()
    Txt(stringResource(R.string.accent_colour), 15, Bold)
    LimitFontScale(1.15f) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
            Accent.entries.forEach { accent -> Swatch(accent, accent == look.accent) { onChange(look.copy(accent = accent)) } }
        }
    }
    val sample = stringResource(R.string.preview)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surface2).padding(12.dp).clearAndSetSemantics { contentDescription = sample },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.height(52.dp).clip(RoundedCornerShape(16.dp)).background(colors.accent).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
            LimitFontScale(1.3f) { Txt(stringResource(R.string.set_alarm), 16, Bold, colors.onAccent, maxLines = 1) }
        }
        SwitchLook(true)
        LimitFontScale(1.3f) { Badge(stringResource(R.string.next, "07:12"), colors.accent) }
    }
}

@Composable
private fun Swatch(accent: Accent, selected: Boolean, onClick: () -> Unit) {
    val color = accent.color(colors.dark)
    Column(
        Modifier.clip(RoundedCornerShape(24.dp, 24.dp, 2.dp, 2.dp)).selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(48.dp).then(if (selected) Modifier.border(2.dp, color, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(color))
        }
        Txt(accent.label(), 11, if (selected) Bold else Medium, if (selected) colors.text else colors.text2, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun BoxScope.ServerSheet(
    open: Boolean,
    connection: Connection,
    now: Long,
    onDismiss: () -> Unit,
    onSetup: () -> Unit,
    onPair: () -> Unit,
    onDisconnect: () -> Unit,
) = SheetHost(connection.takeIf { open }, title = { it.server?.host() }, onDismiss = onDismiss) { shown ->
    val rejected = shown.state == Connection.State.REJECTED
    Txt(
        when {
            rejected -> stringResource(R.string.rejected_text)
            shown.lastSync != null -> stringResource(R.string.last_synced, Words.ago(shown.lastSync, now, zone()))
            else -> stringResource(R.string.never_synced)
        },
        14, Medium, colors.text2, leading = 1.45f,
    )
    if (rejected) Button(stringResource(R.string.pair_again), onPair, Modifier.fillMaxWidth())
    else Button(stringResource(R.string.open_setup), onSetup, Modifier.fillMaxWidth())
    Txt(stringResource(R.string.disconnect_text), 13, Medium, colors.text2, leading = 1.45f)
    Button(stringResource(R.string.disconnect), onDisconnect, Modifier.fillMaxWidth(), ButtonKind.DANGER)
}

/** The time of the nightly calendar reading, in quarters of an hour. */
@Composable
private fun BoxScope.CheckSheet(open: Boolean, time: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    val title = stringResource(R.string.check_every_night)
    SheetHost(if (open) time ?: USUAL_CHECK else null, title = { title }, onDismiss = onDismiss, gap = 20.dp) { start ->
        var hour by rememberSaveable(start) { mutableStateOf(start.substringBefore(':').toInt()) }
        var quarter by rememberSaveable(start) { mutableStateOf(start.substringAfter(':').toInt() / 15) }
        TimeWheel(hour, quarter, { hour = it }, { quarter = it })
        ButtonPair(
            { Button(stringResource(R.string.turn_off), { onSave(null) }, it, ButtonKind.SECONDARY) },
            { Button(stringResource(R.string.save), { onSave("%02d:%02d".format(hour, quarter * 15)) }, it) },
        )
    }
}

@Composable
private fun TimeWheel(hour: Int, quarter: Int, onHour: (Int) -> Unit, onQuarter: (Int) -> Unit) {
    val hourNow by rememberUpdatedState(hour)
    val quarterNow by rememberUpdatedState(quarter)
    val turnHour = { by: Int -> onHour((hourNow + by).mod(24)) }
    val turnQuarter = { by: Int -> onQuarter((quarterNow + by).mod(4)) }
    val turnHourNow by rememberUpdatedState(turnHour)
    val turnQuarterNow by rememberUpdatedState(turnQuarter)
    LimitFontScale(1.4f) {
        Column(
            Modifier.fillMaxWidth().pointerInput(Unit) {
                val step = 40.dp.toPx()
                var left = true
                var moved = 0f
                detectVerticalDragGestures(onDragStart = {
                    left = it.x < size.width / 2
                    moved = 0f
                }) { change, by ->
                    change.consume()
                    moved += by
                    while (kotlin.math.abs(moved) >= step) {
                        val turn = if (moved > 0) -1 else 1
                        if (left) turnHourNow(turn) else turnQuarterNow(turn)
                        moved += turn * step
                    }
                }
            },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WheelRow {
                WheelOption(two(hour - 1, 24), stringResource(R.string.earlier_hour)) { turnHour(-1) }
                WheelOption(two(quarter - 1, 4, 15), stringResource(R.string.earlier_minute)) { turnQuarter(-1) }
            }
            val said = "${two(hour, 24)}:${two(quarter, 4, 15)}"
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surface2).padding(vertical = 8.dp)
                    .clearAndSetSemantics { contentDescription = said; liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.Center,
            ) {
                Txt(two(hour, 24), 32, ExtraBold, modifier = Modifier.width(90.dp), align = TextAlign.Center)
                Txt(":", 32, ExtraBold)
                Txt(two(quarter, 4, 15), 32, ExtraBold, modifier = Modifier.width(90.dp), align = TextAlign.Center)
            }
            WheelRow {
                WheelOption(two(hour + 1, 24), stringResource(R.string.later_hour)) { turnHour(1) }
                WheelOption(two(quarter + 1, 4, 15), stringResource(R.string.later_minute)) { turnQuarter(1) }
            }
        }
    }
}

private fun two(value: Int, count: Int, unit: Int = 1): String = "%02d".format(value.mod(count) * unit)

@Composable
private fun WheelRow(content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { content() }

@Composable
private fun WheelOption(text: String, label: String, onClick: () -> Unit) = Txt(
    text, 20, Medium, colors.muted,
    Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "$label, $text" }
        .width(90.dp).padding(vertical = 6.dp),
    align = TextAlign.Center,
)
