package dev.clockit.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.During
import dev.clockit.core.Next
import dev.clockit.core.RuleStatus
import dev.clockit.core.Until
import dev.clockit.core.How
import dev.clockit.core.When
import dev.clockit.core.Words

private const val EVENTS_SHOWN = 3

@Composable
internal fun HomeScreen(
    clockIt: ClockIt,
    act: (suspend ClockIt.() -> Unit) -> Unit,
    onSettings: () -> Unit,
    onNewRule: () -> Unit,
    onRule: (String) -> Unit,
    onPair: () -> Unit,
    onConnect: () -> Unit,
) {
    val connection by clockIt.connection.collectAsStateWithLifecycle()
    val rules by clockIt.rules.collectAsStateWithLifecycle()
    val asleepSince by clockIt.asleepSince.collectAsStateWithLifecycle()
    val calendar by clockIt.calendar.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val now by clockIt.now.collectAsStateWithLifecycle()

    val sleep = rules.firstOrNull { it.rule.status == RuleStatus.ACTIVE && it.rule.`when` is When.Sleep }
    val others = rules.filter { it !== sleep }.sortedBy { it.rule.status != RuleStatus.WAITING }

    val row: @Composable (RuleRow, Boolean) -> Unit = { item, featured ->
        RuleItem(item, featured, asleepSince, now, onOpen = { onRule(item.rule.id) }) { on -> act { setEnabled(item.rule.id, on) } }
    }

    val limits by clockIt.limits.collectAsStateWithLifecycle()

    Screen(Tab.HOME, top = 20.dp, gap = 20.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Title(stringResource(R.string.app_name), 26)
                val unpaired = connection.state == Connection.State.NOT_PAIRED
                ConnectionLine(connection, now, if (unpaired) R.string.connect else R.string.sync_now) { if (unpaired) onConnect() else act { refresh() } }
            }
            RingButton(R.drawable.ic_settings, stringResource(R.string.settings), onClick = onSettings)
        }
        if (connection.state == Connection.State.REJECTED) {
            Notice(
                R.drawable.ic_warning, stringResource(R.string.rejected_title), stringResource(R.string.rejected_text), line = colors.warning,
                action = stringResource(R.string.pair_again), onAction = onPair,
            )
        }
        if (connection.state == Connection.State.NOT_PAIRED) {
            Notice(
                R.drawable.ic_agent, stringResource(R.string.connect_agent), stringResource(R.string.not_connected_text),
                action = stringResource(R.string.connect), onAction = onConnect,
            )
        }
        val missing = missing(permissions, rules)
        if (missing.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title(stringResource(R.string.alarms_may_not_ring), 15, weight = Bold)
                RowsPanel(missing) { ask -> AskRow(ask, granted = false) { clockIt.ask(ask.permission) } }
            }
        }
        val forLimits = listOf(Ask.USAGE, Ask.OVERLAY).filter { !limits.none && permissions[it.permission] == false && it !in missing }
        if (forLimits.isNotEmpty()) RowsPanel(forLimits) { ask -> AskRow(ask, granted = false) { clockIt.ask(ask.permission) } }
        if (sleep != null) {
            RowsPanel(listOf(sleep), line = if (sleep.rule.enabled) colors.accent else colors.border) { row(it, true) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title(stringResource(R.string.alarms_and_rules), 15, Modifier.weight(1f), Bold)
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(colors.accentSoft).clickable(role = Role.Button, onClick = onNewRule),
                contentAlignment = Alignment.Center,
            ) {
                Sym(R.drawable.ic_add, tint = colors.accent, description = stringResource(R.string.new_rule))
            }
        }
        if (others.isNotEmpty()) RowsPanel(others) { row(it, false) }
        else if (sleep == null) Notice(R.drawable.ic_alarm, stringResource(R.string.no_rules), stringResource(R.string.no_rules_text))
        else Notice(R.drawable.ic_notes, stringResource(R.string.no_other_rules), stringResource(R.string.no_rules_text))

        Title(stringResource(R.string.calendar), 15, weight = Bold)
        val events = calendar
        if (events == null) {
            RowsPanel(listOf(Ask.CALENDAR)) { AskRow(it, granted = false) { clockIt.ask(Permission.CALENDAR) } }
        } else {
            val next = events.filter { !it.declined && it.end > now }.take(EVENTS_SHOWN)
            if (next.isEmpty()) {
                Notice(R.drawable.ic_calendar, stringResource(R.string.no_events), stringResource(R.string.no_events_text))
            } else {
                RowsPanel(next) { event ->
                    ListRow(
                        R.drawable.ic_calendar, event.title.ifBlank { stringResource(R.string.untitled) }, whenPhrase(event, now),
                        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_in_calendar)) { clockIt.openCalendarEvent(event) },
                        titleLines = 2,
                    ) {
                        Sym(R.drawable.ic_open)
                    }
                }
            }
        }
    }
}

/** What keeps the alarms and rules the owner has from working. */
private fun missing(permissions: Map<Permission, Boolean>, rules: List<RuleRow>): List<Ask> {
    val on = rules.map { it.rule }.filter { it.enabled && it.status == RuleStatus.ACTIVE }
    if (on.isEmpty()) return emptyList()
    val alarms = on.any { it.how is How.Alarm }
    val usage = on.any {
        val w = it.`when`
        val h = it.how
        w is When.Sleep || w is When.Interval && w.during == During.PHONE || h is How.Notify && h.until == Until.PHONE_LOCKED
    }
    return Ask.entries.filter { ask ->
        permissions[ask.permission] == false && when (ask) {
            Ask.NOTIFICATIONS, Ask.EXACT_ALARMS -> true
            Ask.FULL_SCREEN, Ask.ALARM_VOLUME, Ask.DO_NOT_DISTURB -> alarms
            Ask.USAGE -> usage
            // Have their own places on Home
            Ask.CALENDAR, Ask.OVERLAY -> false
        }
    }
}

@Composable
private fun ConnectionLine(connection: Connection, now: Long, @StringRes action: Int, onClick: () -> Unit) {
    val (dot, name) = when (connection.state) {
        Connection.State.CONNECTED -> colors.success to R.string.connected
        Connection.State.OFFLINE -> colors.warning to R.string.offline
        Connection.State.REJECTED -> colors.danger to R.string.not_paired_any_more
        Connection.State.NOT_PAIRED -> colors.muted to R.string.not_paired
    }
    val synced = connection.lastSync?.let { stringResource(R.string.synced, Words.ago(it, now, zone())) }
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(action), onClick = onClick)
            .padding(end = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(dot)
        Txt(listOfNotNull(stringResource(name), synced).joinToString(" · "), 13, Medium, colors.text2)
    }
}

@Composable
private fun RuleItem(item: RuleRow, featured: Boolean, asleepSince: Long?, now: Long, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) {
    val rule = item.rule
    val waiting = rule.status == RuleStatus.WAITING
    val subtitle = Words.homeSubtitle(rule, Next(item.nextAt, item.nextDate, item.note), asleepSince, now, zone())
    ListRow(
        rule.icon(), rule.title, noteText(item.note)?.let { "$subtitle · $it" } ?: subtitle,
        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_rule), onClick = onOpen).semantics(mergeDescendants = true) { },
        tileFill = if (featured) colors.accentSoft else colors.surface2,
        tileTint = if (featured) colors.accent else colors.text2,
        titleLines = if (waiting) 1 else 2,
    ) {
        if (!waiting) Switch(rule.enabled, rule.title, onSwitch)
    }
}

/** Notes worth a word on Home. The others show in the switch, or are nothing to act on. */
@Composable
internal fun noteText(note: String?): String? = when (note) {
    "no_calendar" -> stringResource(R.string.note_no_calendar)
    "no_usage_access" -> stringResource(R.string.note_no_usage)
    "no_exact_alarms" -> stringResource(R.string.note_no_exact)
    "unsupported" -> stringResource(R.string.note_unsupported)
    else -> null
}
