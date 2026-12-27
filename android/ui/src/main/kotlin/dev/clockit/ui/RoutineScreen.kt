package dev.clockit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.BlockKind
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Routine
import dev.clockit.core.Split
import dev.clockit.core.Sum
import dev.clockit.core.Totals
import dev.clockit.core.Words
import java.time.LocalDate

/** Days are kept for a year. */
private const val DAYS_BACK = 365L
private const val TITLE_LIMIT = 80

@Composable
internal fun RoutineScreen(clockIt: ClockIt, act: (suspend ClockIt.() -> Unit) -> Unit, onApps: () -> Unit, onStatistics: () -> Unit) {
    val categories by clockIt.appCategories.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val now by clockIt.now.collectAsStateWithLifecycle()
    val today = now.date()
    // Null follows today, so the page moves on at midnight
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val date = picked?.let(LocalDate::parse) ?: today
    val flow = remember(clockIt, date) { clockIt.routine(date) }
    val loaded by flow.collectAsStateWithLifecycle(null)
    val day = loaded?.takeIf { it.date == date }
    var correcting by rememberSaveable { mutableStateOf<String?>(null) }
    val block = day?.routine?.blocks?.find { it.id == correcting }

    fun go(to: LocalDate) {
        picked = if (to >= today) null else to.toString()
    }

    Screen(
        Tab.ROUTINE,
        covered = block != null,
        over = {
            CorrectionSheet(block, block?.let { Totals.block(it, day?.facts, categories) } ?: Sum(), { correcting = null }) { title, category ->
                if (block != null) act { correctRoutine(date, block.from, block.to, title, category) }
                correcting = null
            }
        },
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title(stringResource(R.string.routine), 26, Modifier.weight(1f))
            RingButton(R.drawable.ic_chart, stringResource(R.string.statistics), onClick = onStatistics)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SquareButton(R.drawable.ic_back, stringResource(R.string.previous_day), enabled = date > today.minusDays(DAYS_BACK)) { go(date.minusDays(1)) }
            val name = when (date) {
                today -> stringResource(R.string.today_date, Words.date(date))
                today.minusDays(1) -> stringResource(R.string.yesterday_date, Words.date(date))
                else -> Words.date(date)
            }
            Txt(name, 15, Bold, modifier = Modifier.weight(1f).semantics { heading() }, align = TextAlign.Center)
            SquareButton(R.drawable.ic_chevron, stringResource(R.string.next_day), enabled = date < today) { go(date.plusDays(1)) }
        }
        if (day == null) return@Screen
        val routine = day.routine
        if (permissions[Permission.USAGE] == false) UsageRow(clockIt)
        TotalsPanel(remember(day, categories) { Totals.day(day.facts, routine, categories) }, anyChosen = categories.isNotEmpty(), onApps)
        Title(stringResource(R.string.timeline), 15, weight = Bold)
        if (routine != null) {
            Column(Modifier.fillMaxWidth()) {
                routine.blocks.forEachIndexed { i, item ->
                    BlockItem(item, Totals.block(item, day.facts, categories), last = i == routine.blocks.lastIndex) { correcting = item.id }
                }
            }
        } else {
            RawTimeline(day, categories)
        }
    }
}

/** The day's totals. Leads to the choice of what each app counts as, and says so plainly until there is one. */
@Composable
private fun TotalsPanel(totals: Sum, anyChosen: Boolean, onApps: () -> Unit) {
    val label = stringResource(R.string.choose_apps)
    Panel(gap = 14.dp, clickLabel = label, onClick = onApps) {
        Box(Modifier.fillMaxWidth()) {
            SplitNumbers(totals.split(), merged = false)
            if (anyChosen) Sym(R.drawable.ic_chevron, Modifier.align(Alignment.TopEnd), size = 20.dp, tint = colors.muted)
        }
        SplitBar(totals.parts(), Modifier.clearAndSetSemantics { })
        if (totals.depends > 0) OpenTime(totals.depends)
        if (!anyChosen) {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.accentSoft).padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Txt(label, 15, Bold, colors.accent, align = TextAlign.Center)
            }
        }
    }
}

/** "Depends 45m": time that nothing has decided yet. */
@Composable
internal fun OpenTime(minutes: Int, note: String? = null) =
    Txt(listOfNotNull("${stringResource(R.string.depends)} ${brief(minutes)}", note).joinToString(" · "), 12, Bold, colors.muted)

internal fun Sum.split() = Split(productive, personal, wasted)

/** For a bar, in the order of the numbers above it. */
@Composable
internal fun Sum.parts() = listOf(
    productive.toLong() to colors.productive, personal.toLong() to colors.personal, wasted.toLong() to colors.danger, depends.toLong() to colors.muted,
)

/** The three totals next to each other, with an optional line below each. [merged] lets a screen reader stop at each of them. */
@Composable
internal fun SplitNumbers(split: Split, merged: Boolean = true, below: (@Composable (Category) -> String?)? = null) {
    val item: @Composable (Category, Modifier) -> Unit = { category, modifier ->
        Column(if (merged) modifier.semantics(mergeDescendants = true) { } else modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(category.label(), 12, SemiBold, colors.text2)
            Txt(short(split.of(category)), 20, ExtraBold, category.color())
            below?.invoke(category)?.let { Txt(it, 12, Medium, colors.muted) }
        }
    }
    if (largeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Category.entries.forEach { item(it, Modifier.fillMaxWidth()) } }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Category.entries.forEach { item(it, Modifier.weight(1f)) } }
    }
}

internal fun Split.of(category: Category): Int = when (category) {
    Category.PRODUCTIVE -> productive
    Category.PERSONAL -> personal
    Category.WASTED -> wasted
}

@Composable
private fun BlockKind.color(): Color = when (this) {
    BlockKind.PHONE -> colors.orange
    BlockKind.WORK -> colors.blue
    BlockKind.BODY -> colors.success
    BlockKind.MEAL, BlockKind.ERRAND -> colors.warning
    BlockKind.REST -> colors.purple
    BlockKind.OTHER, BlockKind.UNLOGGED -> colors.muted
}

/** Time, dot with a line to the next one, and a card. */
@Composable
private fun TimelineItem(
    time: String,
    dot: Color,
    hollow: Boolean,
    last: Boolean,
    onClick: (() -> Unit)?,
    clickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
    val timeWidth = 40.dp * scale
    val middle = timeWidth + 12.dp + 5.dp
    val line = colors.border
    val dash = colors.muted
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .drawBehind {
                if (last) return@drawBehind
                val top = 16.dp.toPx() * scale + 10.dp.toPx()
                drawRect(line, Offset(middle.toPx() - 1.dp.toPx(), top), Size(2.dp.toPx(), size.height - top))
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LimitFontScale(1.6f) {
            Txt(time, 12, Bold, modifier = Modifier.width(timeWidth).padding(top = 14.dp), maxLines = 1, softWrap = false)
        }
        Box(
            Modifier.padding(top = 16.dp * scale).size(10.dp).clip(CircleShape)
                .then(if (hollow) Modifier.border(1.dp, dot, CircleShape) else Modifier.background(dot)),
        )
        Column(
            Modifier
                .weight(1f)
                .clip(shape)
                .then(
                    if (hollow) {
                        Modifier.drawBehind {
                            val w = 1.dp.toPx()
                            val d = 4.dp.toPx()
                            drawRoundRect(
                                dash, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(16.dp.toPx() - w / 2),
                                style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(d, d))),
                            )
                        }
                    } else {
                        Modifier.background(colors.surface).border(1.dp, line, shape)
                    },
                )
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick) else Modifier.semantics(mergeDescendants = true) { })
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun ItemHead(title: String, right: String?, color: Color = colors.text) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(title, 14, Bold, color, Modifier.weight(1f), maxLines = 3)
        if (right != null) Txt(right, 12, SemiBold, colors.text2)
    }

@Composable
private fun BlockItem(block: Routine.Block, sum: Sum, last: Boolean, onClick: () -> Unit) {
    val unlogged = block.kind == BlockKind.UNLOGGED
    val missed = block.plan?.result == Routine.Result.MISSED
    val length = brief(minutes(block.from, block.to))
    TimelineItem(
        Words.time(block.from, zone()), block.kind.color(), unlogged, last, onClick,
        stringResource(if (unlogged) R.string.say_what_you_did else R.string.correct),
    ) {
        ItemHead(block.title, if (missed) stringResource(R.string.missed) else length, if (unlogged) colors.text2 else colors.text)
        block.detail?.let { Txt(it, 12, Medium, colors.text2) }
        if (unlogged) {
            Txt(stringResource(R.string.tell_your_agent), 13, Medium)
        } else {
            // One category needs no minutes, unless they stand for less than the plan
            Parts(sum, minutes = missed)
        }
    }
}

/** "15m personal  9m wasted", or only "Personal" when all of it is and [minutes] aren't asked for. */
@Composable
private fun Parts(sum: Sum, minutes: Boolean = false) {
    val parts = CHOICES.map { it to (if (it == null) sum.depends else sum.split().of(it)) }.filter { it.second > 0 }
    if (parts.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        parts.forEach { (category, amount) ->
            val name = choiceLabel(category)
            Txt(if (parts.size == 1 && !minutes) name else "${brief(amount)} ${name.lowercase()}", 12, Bold, choiceColor(category))
        }
    }
}

/** Something measured, before the agent has made sense of it. */
private class Raw(
    val from: Long, val to: Long, val kind: BlockKind, val title: String, val detail: String?, val allDay: Boolean = false, val session: DayFacts.Session? = null,
)

/** What the phone knows by itself: phone sessions, laptop use and calendar events. */
@Composable
private fun RawTimeline(day: RoutineDay, categories: Map<String, Category>) {
    val phone = stringResource(R.string.phone)
    val laptop = stringResource(R.string.laptop)
    val untitled = stringResource(R.string.untitled)
    // Said in full: a calendar called "Personal" would look like the category
    val inCalendar = stringResource(R.string.in_calendar)
    val items = remember(day, phone, laptop) {
        val facts = day.facts
        val names = facts?.apps.orEmpty().associate { it.pkg to it.name }
        // Under a minute of use there is nothing to tell
        facts?.sessions.orEmpty().filter { it.used() >= 60_000 }.map { Raw(it.from, it.to, BlockKind.PHONE, phone, it.apps(names), session = it) } +
            day.laptop.map { Raw(it.from, it.to, BlockKind.WORK, laptop, null) } +
            day.events.filter { !it.declined }.map { Raw(it.start, it.end, BlockKind.OTHER, it.title.ifBlank { untitled }, it.calendar?.takeIf(String::isNotBlank)?.let { name -> inCalendar.format(name) }, it.allDay) }
    }.sortedWith(compareBy<Raw> { !it.allDay }.thenBy { it.from })
    if (items.isEmpty()) {
        Notice(R.drawable.ic_routine, stringResource(R.string.nothing_measured))
        return
    }
    val allDay = stringResource(R.string.all_day)
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, item ->
            TimelineItem(if (item.allDay) "" else Words.time(item.from, zone()), item.kind.color(), hollow = false, last = i == items.lastIndex, onClick = null) {
                // A phone session has breaks in it, so its length is the time in use, not from first to last
                val length = item.session?.let { ((it.used() + 30_000) / 60_000).toInt() } ?: minutes(item.from, item.to).coerceAtLeast(1)
                ItemHead(item.title, if (item.allDay) allDay else brief(length))
                item.detail?.let { Txt(it, 12, Medium, colors.text2) }
                // Before the first choice, everything depends
                if (item.session != null && categories.isNotEmpty()) Parts(Totals.session(item.session, categories))
            }
        }
    }
}

private fun DayFacts.Session.used() = apps.sumOf { it.ms }

/** "WhatsApp 11m · YouTube 9m · Chrome 4m" */
private fun DayFacts.Session.apps(names: Map<String, String>): String? =
    apps.filter { it.ms >= 60_000 && it.pkg in names }.sortedByDescending { it.ms }.take(4)
        .joinToString(" · ") { "${names[it.pkg]} ${brief((it.ms / 60_000).toInt())}" }.ifEmpty { null }

/** Changes what a block counts as. For time nobody logged, it also asks what the owner did. */
@Composable
private fun BoxScope.CorrectionSheet(block: Routine.Block?, sum: Sum, onDismiss: () -> Unit, onSave: (String, Category) -> Unit) {
    val heading = stringResource(R.string.what_did_you_do)
    SheetHost(block, title = { if (it.kind == BlockKind.UNLOGGED) heading else it.title }, onDismiss = onDismiss) { shown ->
        val unlogged = shown.kind == BlockKind.UNLOGGED
        // As it was when the sheet opened, so that nothing jumps while it closes
        val split = remember(shown.id) { sum.split() }
        val before = Category.entries.filter { split.of(it) > 0 }.maxByOrNull(split::of)
        val whole = remember(shown.id) { sum.depends == 0 } && Category.entries.count { split.of(it) > 0 } == 1
        var title by rememberSaveable(shown.id) { mutableStateOf("") }
        var category by rememberSaveable(shown.id) { mutableStateOf(before) }
        val span = "${Words.time(shown.from, zone())} – ${Words.time(shown.to, zone())} · ${brief(minutes(shown.from, shown.to))}"
        Txt(span, 13, Medium, colors.text2)
        if (unlogged) {
            val hint = stringResource(R.string.for_example_lunch)
            BasicTextField(
                title,
                { title = it.replace('\n', ' ').take(TITLE_LIMIT) },
                Modifier.fillMaxWidth().semantics { contentDescription = heading },
                textStyle = manropeStyle(15, Medium, colors.text),
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { field ->
                    val shape = RoundedCornerShape(14.dp)
                    Box(Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.border, shape).padding(horizontal = 17.dp, vertical = 16.dp)) {
                        if (title.isEmpty()) Txt(hint, 15, Medium, colors.muted, Modifier.clearAndSetSemantics { })
                        field()
                    }
                },
            )
        }
        Column(Modifier.selectableGroup()) {
            Category.entries.forEachIndexed { i, option ->
                if (i > 0) Line()
                RadioRow(option.label(), category == option, dot = option.color()) { category = option }
            }
        }
        val chosen = category
        val ready = if (unlogged) chosen != null && title.isNotBlank() else chosen != null && !(whole && chosen == before)
        Button(
            stringResource(R.string.save),
            { if (chosen != null) onSave(if (unlogged) title.trim() else shown.title, chosen) },
            Modifier.fillMaxWidth(), enabled = ready,
        )
    }
}
