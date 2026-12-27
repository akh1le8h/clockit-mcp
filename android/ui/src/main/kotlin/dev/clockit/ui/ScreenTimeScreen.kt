package dev.clockit.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.DayFacts
import dev.clockit.core.Period
import dev.clockit.core.Stats
import dev.clockit.core.Usage
import dev.clockit.core.Words
import java.time.LocalDate
import kotlin.math.abs

/** Long enough to compare a year with the one before. */
private const val DAYS_READ = 731L

/** Apps in a day are shown one more than in longer periods, as in the design. The rest is one tap away. */
private const val APPS_TODAY = 6
private const val APPS = 5

/** Everything measured up to today, or null while it's loading. */
@Composable
private fun measured(clockIt: ClockIt, today: LocalDate): Map<LocalDate, DayFacts>? {
    val flow = remember(clockIt, today) { clockIt.days(today.minusDays(DAYS_READ), today) }
    val days by flow.collectAsStateWithLifecycle(null)
    return days
}

@Composable
internal fun ScreenTimeScreen(clockIt: ClockIt, act: (suspend ClockIt.() -> Unit) -> Unit, onApp: (String) -> Unit) {
    val now by clockIt.now.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(Period.TODAY) }
    var menu by rememberSaveable { mutableStateOf(false) }
    val limits by clockIt.limits.collectAsStateWithLifecycle()
    var limiting by rememberSaveable { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(Offset.Zero) }
    val today = now.date()
    val days = measured(clockIt, today)

    Screen(
        Tab.SCREEN_TIME,
        covered = menu || limiting,
        over = {
            if (menu) PeriodMenu(period, anchor, { menu = false }) { period = it; menu = false }
            LimitSheet(limiting, stringResource(R.string.daily_limit), DAY_LIMITS, limits.day, { limiting = false }) {
                act { setDayLimit(it) }
                limiting = false
            }
        },
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title(stringResource(R.string.screen_time), 26, Modifier.weight(1f))
            Row(
                Modifier
                    .onGloballyPositioned { anchor = it.positionInRoot() + Offset(it.size.width.toFloat(), it.size.height.toFloat()) }
                    .clip(CircleShape)
                    .background(colors.surface)
                    .border(1.dp, colors.border, CircleShape)
                    .clickable(role = Role.DropdownList) { menu = true }
                    .padding(start = 15.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(period.label(), 14, Bold)
                Sym(R.drawable.ic_chevron, Modifier.rotate(90f), size = 20.dp)
            }
        }
        if (permissions[Permission.USAGE] == false) {
            UsageRow(clockIt)
        }
        if (!limits.none && permissions[Permission.OVERLAY] == false) OverlayRow(clockIt)
        if (days == null) return@Screen
        if (days.values.none { it.screenMs > 0 }) {
            Notice(R.drawable.ic_chart, stringResource(R.string.no_screen_time), stringResource(R.string.no_screen_time_text))
            LimitRow(limits.day) { limiting = true }
            return@Screen
        }
        val usage = remember(period, today, days) { Stats.usage(period, today, days) }
        val facts = days[today]
        val long = period != Period.TODAY
        Total(
            stringResource(if (long) R.string.total else R.string.today),
            if (long) usage.totalMs else usage.headlineMs, usage.changePercent, period,
            if (long) {
                pluralStringResource(R.plurals.unlocks_a_day, usage.unlocksPerDay, usage.unlocksPerDay)
            } else {
                val unlocks = facts?.unlocks ?: 0
                val first = facts?.firstUnlock?.let { stringResource(R.string.first_unlock_at, Words.time(it, zone())) }
                listOfNotNull(pluralStringResource(R.plurals.unlocks, unlocks, unlocks), first).joinToString(" · ")
            },
            average = if (long) stringResource(R.string.a_day, Words.short(usage.headlineMs)) else null,
        )
        LimitRow(limits.day) { limiting = true }
        if (usage.apps.isNotEmpty()) AppsPanel(period, usage.apps, onApp)
        PeriodChart(period, usage)
        when (period) {
            Period.TODAY -> UnlockDays(today, 4, days)
            // Back to Monday
            Period.WEEK -> UnlockDays(today, today.dayOfWeek.value, days)
            else -> UnlockAverages(usage)
        }
    }
}

@Composable
private fun Period.label() = stringResource(
    when (this) {
        Period.TODAY -> R.string.today
        Period.WEEK -> R.string.this_week
        Period.MONTH -> R.string.this_month
        Period.M3 -> R.string.period_3m
        Period.M6 -> R.string.period_6m
        Period.Y1 -> R.string.period_1y
    },
)

/** The menu under the period button, over the whole screen so that a tap beside it closes it. */
@Composable
private fun BoxScope.PeriodMenu(selected: Period, anchor: Offset, onClose: () -> Unit, onSelect: (Period) -> Unit) {
    BackHandler(onBack = onClose)
    val name = stringResource(R.string.period)
    Box(
        Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = stringResource(R.string.close), onClick = onClose),
    )
    val shape = RoundedCornerShape(16.dp)
    val density = LocalDensity.current
    val wide = with(density) { 178.sp.toDp().coerceIn(178.dp, 260.dp) }
    val left = with(density) { (anchor.x.toDp() - wide).coerceAtLeast(0.dp) }
    val top = with(density) { anchor.y.toDp() } + 6.dp
    Column(
        Modifier
            .padding(start = left, top = top, bottom = 16.dp)
            .width(wide)
            .dropShadow(shape, Shadow(radius = 24.dp, color = Color.Black.copy(alpha = 0.14f), offset = DpOffset(0.dp, 8.dp)))
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape)
            .semantics { paneTitle = name }
            .verticalScroll(rememberScrollState())
            .padding(7.dp)
            .selectableGroup(),
    ) {
        Period.entries.forEach { period ->
            val on = period == selected
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) colors.accentSoft else colors.surface)
                    .selectable(on, role = Role.RadioButton) { onSelect(period) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Txt(period.label(), 15, if (on) Bold else SemiBold, if (on) colors.accent else colors.text)
            }
        }
    }
}

/** The big number with its comparison. Over a week or longer it is the total, and the comparison is in the [average]. */
@Composable
private fun Total(label: String, ms: Long, change: Int?, period: Period, text: String, average: String? = null) = Panel(gap = 4.dp) {
    Txt(label, 13, SemiBold, colors.text2)
    BaselineFlow(10) {
        Txt(Words.short(ms), 40, ExtraBold, tracking = (-1).sp)
        if (average == null && change != null) Change(change, period)
    }
    if (average != null) {
        BaselineFlow(8) {
            Txt(average, 13, Medium, colors.text2)
            if (change != null) Change(change, period)
        }
    }
    Txt(text, 13, Medium, colors.text2)
}

@Composable
private fun Change(percent: Int, period: Period) {
    val versus = stringResource(
        when (period) {
            Period.TODAY -> R.string.average
            Period.WEEK -> R.string.last_week
            Period.MONTH -> R.string.last_month
            Period.M3 -> R.string.last_3m
            Period.M6 -> R.string.last_6m
            Period.Y1 -> R.string.last_1y
        },
    )
    when {
        percent < 0 -> Badge(stringResource(R.string.under, abs(percent), versus), colors.success)
        percent > 0 -> Badge(stringResource(R.string.over, percent, versus), colors.warning)
        else -> Badge(stringResource(R.string.same_as, versus), colors.text2)
    }
}

/** Two things on one line of text, or below each other when they don't fit. */
@Composable
internal fun BaselineFlow(gap: Int, content: @Composable () -> Unit) = Layout(content) { measurables, constraints ->
    val placed = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
    val first = placed.first()
    val second = placed.getOrNull(1)
    val space = gap.dp.roundToPx()
    val beside = second != null && first.width + space + second.width <= constraints.maxWidth
    // Whichever has its baseline higher moves down to the other
    val apart = if (beside) first[FirstBaseline] - second!![FirstBaseline] else 0
    val top = (-apart).coerceAtLeast(0)
    val drop = if (beside) apart.coerceAtLeast(0) else first.height
    val height = maxOf(top + first.height, if (second == null) 0 else drop + second.height)
    layout(constraints.maxWidth, height) {
        first.place(0, top)
        second?.place(if (beside) first.width + space else 0, drop)
    }
}

@Composable
private fun AppsPanel(period: Period, apps: List<Usage.App>, onApp: (String) -> Unit) {
    val limit = if (period == Period.TODAY) APPS_TODAY else APPS
    var all by rememberSaveable(period) { mutableStateOf(false) }
    val most = apps.maxOf { it.ms }.coerceAtLeast(1)
    Panel(gap = 16.dp) {
        CardHead(stringResource(if (period == Period.TODAY) R.string.apps_today else R.string.apps))
        (if (all) apps else apps.take(limit)).forEach { app ->
            AppRow(app, app.ms.toFloat() / most, if (app.pkg == OTHER_APPS) null else ({ onApp(app.pkg) }))
        }
        if (!all && apps.size > limit) {
            Txt(
                stringResource(R.string.show_all, apps.size), 14, Bold, colors.accent,
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { all = true }.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun AppRow(app: Usage.App, part: Float, onClick: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) { },
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    AppTile(app.name)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(app.name, 14, SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
            Txt(Words.short(app.ms), 13, Medium, colors.text2)
        }
        Meter(part, 6.dp)
    }
    if (onClick != null) Chevron(20.dp, colors.muted) else Box(Modifier.size(20.dp))
}

/** The first letter stands in for the app's icon, as in the design. */
@Composable
internal fun AppTile(name: String, size: Dp = 36.dp) = Box(
    Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(colors.surface2).clearAndSetSemantics { },
    contentAlignment = Alignment.Center,
) {
    LimitFontScale(1.3f) { Txt(name.trim().take(1).uppercase(), 15, Bold, colors.text2, maxLines = 1) }
}

@Composable
private fun PeriodChart(period: Period, usage: Usage) = Panel(gap = 12.dp) {
    val title = stringResource(
        when (period) {
            Period.TODAY -> R.string.today_by_hour
            Period.WEEK, Period.MONTH -> R.string.by_day
            Period.M3 -> R.string.by_week
            Period.M6, Period.Y1 -> R.string.by_month
        },
    )
    CardHead(title)
    if (period == Period.TODAY) HourChart(usage.bars.map { it.ms }, hoursSummary(title, usage.bars.map { it.ms }))
    else BarChart(
        usage.bars.map { Bar(it.label, it.ms, it.current) },
        summary(title, usage.bars.map { bar ->
            when (period) {
                Period.TODAY, Period.WEEK -> bar.from.dayOfWeek.short()
                Period.MONTH -> Words.date(bar.from)
                Period.M3 -> stringResource(R.string.week_from, Words.date(bar.from))
                Period.M6, Period.Y1 -> bar.from.monthName()
            } to bar.ms
        }),
    )
}

/** Reads a short chart out in full, and only the highest and lowest of a long one. */
@Composable
private fun summary(title: String, bars: List<Pair<String, Long>>): String {
    val shown = bars.filter { it.second > 0 }
    if (shown.isEmpty()) return title
    if (shown.size <= 7) return shown.joinToString(prefix = "$title: ") { "${it.first} ${Words.short(it.second)}" }
    val most = shown.maxBy { it.second }
    val least = shown.minBy { it.second }
    return stringResource(R.string.chart_summary, title, most.first, Words.short(most.second), least.first, Words.short(least.second))
}

@Composable
private fun hoursSummary(title: String, hours: List<Long>): String {
    val most = hours.withIndex().maxByOrNull { it.value }?.takeIf { it.value > 0 } ?: return title
    return stringResource(R.string.hours_summary, title, "%02d:00".format(most.index), Words.short(most.value))
}

@Composable
private fun UnlockDays(today: LocalDate, count: Int, days: Map<LocalDate, DayFacts>) {
    val shown = (0L until count.toLong()).map { today.minusDays(it) }.filter { days[it]?.firstUnlock != null }
    if (shown.isEmpty()) return
    val label = with(LocalDensity.current) { 44.dp * fontScale.coerceIn(1f, 2f) }
    Panel(gap = 10.dp) {
        CardHead(stringResource(R.string.first_and_last))
        shown.forEachIndexed { i, date ->
            if (i > 0) Line()
            val facts = days.getValue(date)
            Row(Modifier.semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt(if (date == today) stringResource(R.string.today) else date.dayOfWeek.short(), 13, Bold, modifier = Modifier.width(label))
                val up = stringResource(R.string.up_at, Words.time(facts.firstUnlock ?: 0, zone()))
                val last = facts.lastLock
                val down = when {
                    last == null -> stringResource(R.string.down_not_yet)
                    last.date() > date -> stringResource(R.string.down_after_midnight, Words.time(last, zone()))
                    else -> stringResource(R.string.down_at, Words.time(last, zone()))
                }
                Txt("$up  ·  $down", 13, Medium, colors.text2, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun UnlockAverages(usage: Usage) {
    val rows = listOf(R.string.first_unlock to usage.averageFirstUnlock, R.string.last_lock to usage.averageLastLock).filter { it.second != null }
    if (rows.isEmpty()) return
    Panel(gap = 10.dp) {
        CardHead(stringResource(R.string.first_and_last))
        rows.forEachIndexed { i, (name, time) ->
            if (i > 0) Line()
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }) {
                Txt(stringResource(name), 13, Bold, modifier = Modifier.weight(1f))
                Txt(time.orEmpty(), 13, Medium, colors.text2)
            }
        }
    }
}

/** One app today, over the last seven days and by hour. */
@Composable
internal fun AppScreen(clockIt: ClockIt, pkg: String, act: (suspend ClockIt.() -> Unit) -> Unit, onBack: () -> Unit) {
    val categories by clockIt.appCategories.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }
    val limits by clockIt.limits.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    var limiting by rememberSaveable { mutableStateOf(false) }
    val now by clockIt.now.collectAsStateWithLifecycle()
    val today = now.date()
    val days = measured(clockIt, today)
    val app = days?.get(today)?.apps?.find { it.pkg == pkg }
    val name = app?.name ?: days?.entries?.sortedByDescending { it.key }?.firstNotNullOfOrNull { (_, day) -> day.apps.find { it.pkg == pkg }?.name } ?: ""
    Screen(
        Tab.SCREEN_TIME,
        covered = choosing || limiting,
        over = {
            ChoiceSheet(if (choosing) pkg else null, name, categories, act) { choosing = false }
            LimitSheet(limiting, name, APP_LIMITS, limits.apps[pkg], { limiting = false }) {
                act { setAppLimit(pkg, it) }
                limiting = false
            }
        },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_back, stringResource(R.string.back), onClick = onBack)
            AppTile(name)
            Title(name, 22, Modifier.weight(1f))
        }
        if (!limits.none && permissions[Permission.OVERLAY] == false) OverlayRow(clockIt)
        if (days == null) return@Screen
        val usage = remember(today, days) { Stats.usage(Period.TODAY, today, days, pkg) }
        Total(
            stringResource(R.string.today), usage.headlineMs, usage.changePercent, Period.TODAY,
            if (app == null || app.ms == 0L) stringResource(R.string.not_used_today)
            else listOfNotNull(
                pluralStringResource(R.plurals.opens, app.opens, app.opens),
                app.lastUsed?.let { stringResource(R.string.last_used, Words.time(it, zone())) },
            ).joinToString(" · "),
        )
        val week = (6L downTo 0L).map { today.minusDays(it) }.map { date ->
            Triple(date, days[date], days[date]?.apps?.find { it.pkg == pkg }?.ms ?: 0L)
        }
        val known = week.filter { it.second != null }
        Panel(gap = 12.dp) {
            val title = stringResource(R.string.last_7_days)
            val sum = known.sumOf { it.third }
            CardHead(title, if (known.isEmpty()) null else stringResource(R.string.total_and_avg, Words.short(sum), Words.short(sum / known.size)))
            BarChart(
                week.map { (date, _, ms) -> Bar(date.dayOfWeek.short(), ms, date == today) },
                summary(title, week.map { (date, _, ms) -> date.dayOfWeek.short() to ms }),
            )
        }
        Panel(gap = 12.dp) {
            val title = stringResource(R.string.today_by_hour)
            CardHead(title)
            val hours = app?.hoursMs ?: List(24) { 0L }
            HourChart(hours, hoursSummary(title, hours))
        }
        Panel(onClick = { choosing = true }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.counts_as), 15, Bold, modifier = Modifier.weight(1f))
                ChoiceBadge(categories[pkg])
                Chevron(20.dp, colors.muted)
            }
        }
        LimitRow(limits.apps[pkg]) { limiting = true }
    }
}
