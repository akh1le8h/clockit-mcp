package dev.clockit.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.How
import dev.clockit.core.Repeat
import dev.clockit.core.RuleStatus
import dev.clockit.core.Weekday
import dev.clockit.core.When
import dev.clockit.core.Words
import java.time.LocalDate

private const val PROMPT_LIMIT = 1000

@Composable
internal fun NewRuleScreen(clockIt: ClockIt, act: (suspend ClockIt.() -> Unit) -> Unit, onClose: () -> Unit) {
    val now by clockIt.now.collectAsStateWithLifecycle()
    val connection by clockIt.connection.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("") }
    // Kept as text, because a Repeat can't be saved by itself
    var repeatText by rememberSaveable { mutableStateOf(Repeat.Daily.saved()) }
    val repeat = restoreRepeat(repeatText)
    var page by rememberSaveable { mutableStateOf<DaysPage?>(null) }
    var focused by remember { mutableStateOf(false) }
    val ready = prompt.isNotBlank()

    fun save() {
        if (!ready) return
        val text = prompt.trim()
        act { createRule(text, repeat) }
        onClose()
    }

    Screen(
        bottom = 24.dp,
        covered = page != null,
        over = {
            DaysSheet(page, repeat, now.date(), { page = it }) {
                repeatText = it.saved()
                page = null
            }
        },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_close, stringResource(R.string.close), onClick = onClose)
            Title(stringResource(R.string.new_rule), 18, Modifier.weight(1f), Bold)
            Txt(
                stringResource(R.string.save), 16, ExtraBold, if (ready) colors.accent else colors.muted,
                Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = ready, role = Role.Button, onClick = ::save),
            )
        }
        val note = if (connection.state == Connection.State.NOT_PAIRED) R.string.new_rule_note_unpaired else R.string.new_rule_note
        Txt(stringResource(note), 14, Medium, colors.text2, leading = 20f / 14)
        val shape = CardShape
        val active = focused || prompt.isNotEmpty()
        val line = if (active) 2.dp else 1.dp
        val hint = stringResource(R.string.add_your_prompt)
        BasicTextField(
            prompt,
            { prompt = it.take(PROMPT_LIMIT) },
            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = hint },
            textStyle = manropeStyle(18, Medium, colors.text, leading = 26f / 18),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 176.dp).clip(shape).background(colors.surface)
                        .border(line, if (active) colors.accent else colors.border, shape).padding(16.dp + line),
                ) {
                    if (prompt.isEmpty()) Txt(hint, 18, Medium, colors.muted, Modifier.clearAndSetSemantics { }, leading = 26f / 18)
                    field()
                }
            },
        )
        RowsPanel(listOf(repeat)) { DaysRow(it) { page = DaysPage.OPTIONS } }
        Box(Modifier.weight(1f))
        Button(stringResource(R.string.save_rule), ::save, Modifier.fillMaxWidth(), enabled = ready)
    }
}

@Composable
private fun DaysRow(repeat: Repeat, onClick: () -> Unit) = ListRow(
    R.drawable.ic_calendar, stringResource(R.string.days), Words.days(repeat), Modifier.clickable(role = Role.Button, onClick = onClick),
) {
    Chevron()
}

private fun Repeat.saved(): String = when (this) {
    is Repeat.Once -> "once $date"
    Repeat.Weekdays -> "weekdays"
    is Repeat.Days -> "days " + days.joinToString(",") { it.name }
    is Repeat.Monthly -> "monthly ${day ?: 0}"
    else -> "daily"
}

private fun restoreRepeat(text: String): Repeat {
    val rest = text.substringAfter(' ', "")
    return when (text.substringBefore(' ')) {
        "once" -> Repeat.Once(rest)
        "weekdays" -> Repeat.Weekdays
        "days" -> Repeat.Days(rest.split(',').map(Weekday::valueOf))
        "monthly" -> Repeat.Monthly(rest.toInt().takeIf { it > 0 })
        else -> Repeat.Daily
    }
}

@Composable
internal fun RuleScreen(clockIt: ClockIt, id: String, act: (suspend ClockIt.() -> Unit) -> Unit, onBack: () -> Unit) {
    val flow = remember(id) { clockIt.rule(id) }
    val item by flow.collectAsStateWithLifecycle(remember(id) { clockIt.rules.value.find { it.rule.id == id } })
    val now by clockIt.now.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf<DaysPage?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    // Leaving happens once, whether the owner deletes the rule here or the agent does while it's open
    var left by remember { mutableStateOf(false) }
    fun leave() {
        if (left) return
        left = true
        onBack()
    }
    val shown = remember { Kept(item) }
    if (item != null) shown.row = item
    LaunchedEffect(item == null) { if (item == null && shown.row != null) leave() }
    BackHandler(enabled = page == null && !deleting) { leave() }

    val row = shown.row
    if (row == null) {
        Screen(Tab.HOME, top = 20.dp) { BackBar("") { leave() } }
        return
    }
    val rule = row.rule
    val waiting = rule.status == RuleStatus.WAITING
    val title = if (waiting) stringResource(R.string.waiting_for_agent) else rule.title

    Screen(
        Tab.HOME, top = 20.dp, gap = 20.dp,
        covered = page != null || deleting,
        over = {
            DaysSheet(page, rule.repeat, now.date(), { page = it }) {
                if (it != rule.repeat) act { setRepeat(id, it) }
                page = null
            }
            val question = stringResource(R.string.delete_question, rule.title)
            SheetHost(if (deleting) question else null, title = { it }, onDismiss = { deleting = false }) {
                ButtonPair(
                    { Button(stringResource(R.string.cancel), { deleting = false }, it, ButtonKind.SECONDARY) },
                    {
                        Button(
                            stringResource(R.string.delete),
                            {
                                act { deleteRule(id) }
                                leave()
                            },
                            it, ButtonKind.DANGER,
                        )
                    },
                )
            }
        },
    ) {
        BackBar(title) { leave() }
        if (!waiting) StateCard(row, now) { act { setEnabled(id, it) } }
        Panel(line = colors.border, gap = 14.dp) {
            Txt(if (waiting) rule.prompt ?: rule.title else Words.explanation(rule), 15, Medium, leading = 23f / 15)
            Line()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Sym(R.drawable.ic_agent, size = 20.dp)
                Txt(if (waiting) Words.explanation(rule) else stringResource(R.string.ask_for_changes), 14, Medium, colors.text2)
            }
        }
        val rows = if (waiting) listOf(Control.DAYS, Control.DELETE) else Control.entries
        RowsPanel(rows, line = colors.border) { control ->
            when (control) {
                Control.SKIP -> SkipRow(row, now) { act { setSkipNext(id, it) } }
                Control.DAYS -> DaysRow(rule.repeat) { page = DaysPage.OPTIONS }
                Control.DELETE -> ListRow(
                    R.drawable.ic_delete, stringResource(R.string.delete), null,
                    Modifier.clickable(role = Role.Button) { deleting = true },
                    tileTint = colors.danger, titleColor = colors.danger,
                )
            }
        }
    }
}

private class Kept(var row: RuleRow?)

private enum class Control { SKIP, DAYS, DELETE }

@Composable
private fun StateCard(item: RuleRow, now: Long, onSwitch: (Boolean) -> Unit) {
    val rule = item.rule
    val on = rule.enabled
    val next = nextText(item, now)
    val problem = noteText(item.note)
    Panel(line = if (on) colors.accentLine else colors.border) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(rule.icon(), fill = if (on) colors.accentSoft else colors.surface2, tint = if (on) colors.accent else colors.text2)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(onOff(on), 15, Bold, leading = 1.4f)
                Txt(problem ?: next, 12, SemiBold, if (on) colors.accent else colors.text2, leading = 1.4f)
            }
            Switch(on, rule.title, onSwitch)
        }
    }
}

@Composable
private fun nextText(item: RuleRow, now: Long): String {
    val rule = item.rule
    val at = item.nextAt
    if (!rule.enabled) return stringResource(R.string.wont_start)
    if (at == null) {
        return stringResource(
            when (item.note) {
                "no_events" -> R.string.next_no_events
                "needs_use" -> R.string.next_needs_use
                "finished" -> R.string.next_finished
                else -> R.string.next_nothing
            },
        )
    }
    // Tonight's sleep alarm needs no weekday
    val time = if (rule.`when` is When.Sleep && at - now < 24 * 3_600_000L) Words.time(at, zone()) else dayAndTime(at, now)
    return stringResource(if (rule.how is How.Alarm) R.string.next_alarm else R.string.next, time)
}

@Composable
private fun SkipRow(item: RuleRow, now: Long, onSkip: (Boolean) -> Unit) {
    val skipped = item.rule.skipDate
    val at = item.nextAt
    val possible = skipped != null || item.rule.enabled && at != null
    val text = when {
        skipped != null -> stringResource(R.string.skipping, Words.date(LocalDate.parse(skipped)))
        possible && at != null -> dayAndTime(at, now)
        else -> stringResource(R.string.next_nothing)
    }
    ListRow(
        R.drawable.ic_skip, stringResource(R.string.skip_next), text,
        Modifier.switchRow(skipped != null, enabled = possible, onChange = onSkip),
        titleColor = if (possible) colors.text else colors.muted,
    ) {
        SwitchLook(skipped != null)
    }
}
