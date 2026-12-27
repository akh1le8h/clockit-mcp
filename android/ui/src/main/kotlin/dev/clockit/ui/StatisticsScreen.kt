package dev.clockit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.Category
import dev.clockit.core.Range
import dev.clockit.core.RoutineStats
import dev.clockit.core.Stats
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.roundToInt

/** Room for this period and the four before it, whatever the range. */
private fun Range.reach(date: LocalDate): LocalDate = when (this) {
    Range.WEEK -> date.minusWeeks(5)
    Range.MONTH -> date.minusMonths(5)
    Range.YEAR -> date.minusYears(4)
}

private fun Range.back(date: LocalDate, steps: Long): LocalDate = when (this) {
    Range.WEEK -> date.minusWeeks(steps)
    Range.MONTH -> date.minusMonths(steps)
    Range.YEAR -> date.minusYears(steps)
}

private fun Range.start(date: LocalDate): LocalDate = when (this) {
    Range.WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Range.MONTH -> date.withDayOfMonth(1)
    Range.YEAR -> date.withDayOfYear(1)
}

private fun Range.end(date: LocalDate): LocalDate = back(start(date), -1).minusDays(1)

@Composable
internal fun StatisticsScreen(clockIt: ClockIt, onBack: () -> Unit) {
    val now by clockIt.now.collectAsStateWithLifecycle()
    val today = now.date()
    var range by rememberSaveable { mutableStateOf(Range.WEEK) }
    var steps by rememberSaveable { mutableStateOf(0) }
    // Always inside the period, and today for the current one
    val date = if (steps == 0) today else range.start(range.back(today, steps.toLong()))
    val from = range.reach(range.start(date))
    val to = minOf(range.end(date), today)
    val routines by remember(clockIt, from, to) { clockIt.routines(from, to) }.collectAsStateWithLifecycle(null)
    val categories by clockIt.appCategories.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val days by remember(clockIt, from, to) { clockIt.days(from, to) }.collectAsStateWithLifecycle(null)

    Screen(Tab.ROUTINE) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SquareButton(R.drawable.ic_back, stringResource(R.string.back), onClick = onBack)
            Title(stringResource(R.string.statistics), 24, Modifier.weight(1f))
        }
        val sorted = routines
        val facts = days
        val stats = if (sorted == null || facts == null) null else remember(range, date, today, sorted, facts, categories) {
            Stats.routine(range, date, today, sorted, facts, categories)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Segments(Range.entries, range, { it.label() }, 8.dp) {
                range = it
                steps = 0
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Step("‹", stringResource(R.string.previous_period), true) { steps++ }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(range.heading(date), 15, Bold, align = TextAlign.Center)
                    if (stats?.splitChange != null) Txt(stringResource(range.compared()), 12, Medium, colors.muted, align = TextAlign.Center)
                }
                Step("›", stringResource(R.string.next_period), steps > 0) { steps-- }
            }
        }
        if (stats == null) return@Screen
        if (permissions[Permission.USAGE] == false) UsageRow(clockIt)
        if (stats.measuredDays == 0) {
            if (permissions[Permission.USAGE] != false) Notice(R.drawable.ic_chart, stringResource(R.string.nothing_measured), line = colors.border)
            return@Screen
        }
        TimeSplit(stats)
        Averages(stats, range)
        if (stats.planned > 0) Planned(stats)
        PhoneTrend(stats, range, current = steps == 0)
        if (stats.streaks.isNotEmpty()) Streaks(stats.streaks)
        if (stats.topApps.isNotEmpty()) TopApps(stats.topApps)
    }
}

@Composable
private fun Range.label() = stringResource(
    when (this) {
        Range.WEEK -> R.string.week
        Range.MONTH -> R.string.month
        Range.YEAR -> R.string.year
    },
)

private fun Range.compared() = when (this) {
    Range.WEEK -> R.string.compared_week
    Range.MONTH -> R.string.compared_month
    Range.YEAR -> R.string.compared_year
}

/** "7 – 13 December", "30 Nov – 6 Dec", "December 2026", "2026" */
private fun Range.heading(date: LocalDate): String {
    val from = start(date)
    val to = end(date)
    return when (this) {
        Range.WEEK -> if (from.month == to.month) "${from.dayOfMonth} – ${to.dayOfMonth} ${to.monthName()}" else span(from, to)
        Range.MONTH -> "${from.monthName()} ${from.year}"
        Range.YEAR -> "${from.year}"
    }
}

/** "16 – 22 Nov", "30 Nov – 6 Dec" */
private fun span(from: LocalDate, to: LocalDate): String =
    if (from.month == to.month) "${from.dayOfMonth} – ${to.dayOfMonth} ${to.monthName().take(3)}"
    else "${from.dayOfMonth} ${from.monthName().take(3)} – ${to.dayOfMonth} ${to.monthName().take(3)}"

@Composable
private fun Step(sign: String, label: String, enabled: Boolean, onClick: () -> Unit) = Box(
    Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
) {
    Txt(sign, 20, Bold, if (enabled) colors.text2 else colors.muted, Modifier.clearAndSetSemantics { })
}

/** "27m more", "24m less", "Same" */
@Composable
private fun changeText(minutes: Int): String = when {
    minutes > 0 -> stringResource(R.string.more, brief(minutes))
    minutes < 0 -> stringResource(R.string.less, brief(-minutes))
    else -> stringResource(R.string.same)
}

@Composable
private fun percentText(percent: Int?, range: Range): String? = when {
    percent == null -> null
    percent > 0 -> stringResource(R.string.more, "$percent%")
    percent < 0 -> stringResource(R.string.less, "${-percent}%")
    else -> range.sameAsLast()
}

@Composable
private fun Range.sameAsLast() = stringResource(
    R.string.same_as,
    stringResource(
        when (this) {
            Range.WEEK -> R.string.last_week
            Range.MONTH -> R.string.last_month
            Range.YEAR -> R.string.last_year
        },
    ),
)

@Composable
private fun TimeSplit(stats: RoutineStats) = Panel(line = colors.border, gap = 12.dp) {
    val title = stringResource(R.string.time_split)
    CardHead(title, stringResource(R.string.total))
    val change = stats.splitChange
    SplitNumbers(stats.sums.split, below = {
        listOfNotNull(stringResource(R.string.a_day, short(stats.split.of(it))), change?.let { by -> changeText(by.of(it)) }).joinToString("\n")
    })
    if (stats.sums.depends > 0) OpenTime(stats.sums.depends, stringResource(R.string.a_day, brief(stats.depends)))
    val names = Category.entries.associateWith { it.label() }
    val depends = stringResource(R.string.depends).lowercase()
    fun RoutineStats.Bar.words() = (
        Category.entries.filter { split.of(it) > 0 }.map { "${short(split.of(it))} ${names.getValue(it).lowercase()}" } +
            if (this.depends > 0) listOf("${short(this.depends)} $depends") else emptyList()
        ).joinToString()
    StackChart(
        stats.bars.map { Stack(it.label, listOf(it.depends, it.split.wasted, it.split.personal, it.split.productive).map(Int::toLong), it.current) },
        listOf(colors.muted, colors.danger, colors.personal, colors.productive),
        "$title: " + stats.bars.filter { it.words().isNotEmpty() }.joinToString(". ") { "${it.label} ${it.words()}" },
    )
}

@Composable
private fun Averages(stats: RoutineStats, range: Range) {
    val sums = stats.sums
    val cards = listOf<@Composable (Modifier) -> Unit>(
        { Number(stringResource(R.string.focus), short(sums.split.productive), aDay(short(stats.focus)), percentText(stats.focusChangePercent, range), it) },
        { Number(stringResource(R.string.phone), short(sums.phone), aDay(short(stats.phone)), percentText(stats.phoneChangePercent, range), it) },
        // Only a sorted day says what was exercise. Without one, "0m" would claim there was none.
        {
            val sorted = stats.sortedDays > 0
            Number(stringResource(R.string.active), if (sorted) short(sums.active) else "–", if (sorted) aDay(short(stats.active)) else "", percentText(stats.activeChangePercent, range), it)
        },
        {
            val change = stats.unlocksChange
            val text = when {
                change == null -> null
                change > 0 -> stringResource(R.string.more_a_day, change)
                change < 0 -> stringResource(R.string.fewer_a_day, abs(change))
                else -> range.sameAsLast()
            }
            Number(stringResource(R.string.unlocks_title), "${sums.unlocks}", aDay("${stats.unlocks}"), text, it)
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (largeText()) cards.forEach { it(Modifier.fillMaxWidth()) }
        else cards.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { pair.forEach { it(Modifier.weight(1f)) } }
        }
    }
}

@Composable
private fun aDay(value: String) = stringResource(R.string.a_day, value)

@Composable
private fun Number(label: String, total: String, average: String, change: String?, modifier: Modifier) =
    Panel(modifier.semantics(mergeDescendants = true) { }, line = colors.border, padding = 14.dp, gap = 4.dp) {
        Txt(label, 12, SemiBold, colors.text2)
        Txt(total, 22, ExtraBold)
        Txt(average, 12, Medium, colors.text2)
        Txt(change.orEmpty(), 12, Medium, colors.muted)
    }

@Composable
private fun Planned(stats: RoutineStats) = Panel(line = colors.border, gap = 12.dp) {
    val percent = (100f * stats.happened / stats.planned).roundToInt()
    CardHead(stringResource(R.string.planned_vs_done), stringResource(R.string.n_of_m, stats.happened, stats.planned))
    BaselineFlow(8) {
        Txt("$percent%", 32, ExtraBold)
        Txt(stringResource(R.string.events_happened), 13, SemiBold, colors.text2)
    }
    Meter(percent / 100f, 10.dp)
}

@Composable
private fun PhoneTrend(stats: RoutineStats, range: Range, current: Boolean) {
    val shown = stats.phoneTrend.filterIndexed { i, it -> it.minutes > 0 || i == stats.phoneTrend.lastIndex }
    val most = shown.maxOfOrNull { it.total } ?: 0
    if (most == 0) return
    Panel(line = colors.border, gap = 12.dp) {
        CardHead(
            stringResource(R.string.phone_time),
            stringResource(
                when (range) {
                    Range.WEEK -> R.string.last_4_weeks
                    Range.MONTH -> R.string.last_4_months
                    Range.YEAR -> R.string.last_4_years
                },
            ),
        )
        shown.forEachIndexed { i, item ->
            val last = i == shown.lastIndex
            val name = when {
                last && current -> stringResource(
                    when (range) {
                        Range.WEEK -> R.string.this_week
                        Range.MONTH -> R.string.this_month
                        Range.YEAR -> R.string.this_year
                    },
                )
                range == Range.WEEK -> span(item.from, item.to)
                range == Range.MONTH -> item.from.monthName()
                else -> "${item.from.year}"
            }
            Column(Modifier.semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row {
                    Txt(name, 13, if (last) Bold else Medium, if (last) colors.text else colors.text2, Modifier.weight(1f))
                    Txt(short(item.total), 13, Bold, if (last) colors.text else colors.text2)
                }
                Meter(item.total.toFloat() / most, 8.dp, color = if (last) colors.accent else colors.accent.copy(alpha = 0.45f))
                Txt(aDay(short(item.minutes)), 12, Medium, colors.muted)
            }
        }
    }
}

@Composable
private fun Streaks(streaks: List<RoutineStats.Streak>) = Panel(line = colors.border, gap = 12.dp) {
    CardHead(stringResource(R.string.streaks))
    streaks.forEach { streak ->
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(streak.name, 14, Bold)
                Txt(if (streak.days == 1) days(1) else stringResource(R.string.in_a_row, days(streak.days)), 12, Medium, colors.text2)
            }
            val said = stringResource(R.string.n_of_last_7, streak.last.count { it })
            Row(Modifier.clearAndSetSemantics { contentDescription = said }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                streak.last.forEach { Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(if (it) colors.success else colors.border)) }
            }
        }
    }
}

@Composable
private fun TopApps(apps: List<RoutineStats.TopApp>) = Panel(line = colors.border, gap = 12.dp) {
    CardHead(stringResource(R.string.top_apps), stringResource(R.string.total))
    val most = apps.maxOf { it.total }.coerceAtLeast(1)
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    apps.forEach { app ->
        // The agent may have called part of an app that depends wasted
        val wasted = if (app.category == null && app.totalWasted > 0) ", " + stringResource(R.string.of_which_wasted, brief(app.totalWasted)) else ""
        val said = choiceLabel(app.category) + wasted
        val total = if (app.total < 60) brief(app.total) else short(app.total)
        val average = aDay(brief(app.minutes))
        val merged = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }
        if (largeText()) {
            Column(merged, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Txt(app.name, 13, SemiBold, modifier = Modifier.weight(1f))
                    Txt(total, 13, Bold, colors.text2)
                }
                AppBar(app, most, Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said })
                Txt(average, 11, Medium, colors.muted)
            }
        } else {
            Row(merged, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(84.dp * scale), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(app.name, 13, SemiBold, maxLines = 1)
                    Txt(average, 11, Medium, colors.muted, maxLines = 1)
                }
                AppBar(app, most, Modifier.weight(1f).clearAndSetSemantics { contentDescription = said })
                Txt(total, 13, Bold, colors.text2, Modifier.width(56.dp * scale), align = TextAlign.End)
            }
        }
    }
}

@Composable
private fun AppBar(app: RoutineStats.TopApp, most: Int, modifier: Modifier) = Box(modifier.height(8.dp)) {
    val part = app.total.toFloat() / most
    Row(Modifier.fillMaxWidth(part.coerceIn(0.02f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp))) {
        val judged = if (app.category == null) app.totalWasted.coerceAtMost(app.total) else 0
        Part(judged, colors.danger)
        Part(app.total - judged, choiceColor(app.category))
    }
}

@Composable
private fun RowScope.Part(minutes: Int, color: Color) {
    if (minutes > 0) Box(Modifier.weight(minutes.toFloat()).height(8.dp).background(color))
}
