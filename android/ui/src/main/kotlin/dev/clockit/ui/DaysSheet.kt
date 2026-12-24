package dev.clockit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.clockit.core.Repeat
import dev.clockit.core.Weekday
import dev.clockit.core.Words
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

internal enum class DaysPage { OPTIONS, ONCE, CHOSEN, MONTH }

private enum class Kind { ONCE, DAILY, WEEKDAYS, CHOSEN, MONTHLY }

private fun Repeat.kind(): Kind? = when (this) {
    is Repeat.Once -> Kind.ONCE
    Repeat.Daily -> Kind.DAILY
    Repeat.Weekdays -> Kind.WEEKDAYS
    is Repeat.Days -> Kind.CHOSEN
    is Repeat.Monthly -> Kind.MONTHLY
    is Repeat.Unknown -> null
}

/**
 * The Days sheet with its three pages. [page] is null while it is closed. "Done" on any page hands the choice to
 * [onDone]; back on a page returns to the options.
 */
@Composable
internal fun BoxScope.DaysSheet(page: DaysPage?, repeat: Repeat, today: LocalDate, onPage: (DaysPage?) -> Unit, onDone: (Repeat) -> Unit) {
    val open = page != null
    val tomorrow = today.plusDays(1)
    var kind by rememberSaveable(open) { mutableStateOf(repeat.kind()) }
    var once by rememberSaveable(open) {
        mutableStateOf(((repeat as? Repeat.Once)?.date?.let(LocalDate::parse)?.takeIf { it >= today } ?: tomorrow).toString())
    }
    // Suggestions before the first choice: tomorrow, and a second day later in the week
    var chosen by rememberSaveable(open) {
        mutableStateOf(((repeat as? Repeat.Days)?.days ?: listOf(tomorrow.weekday(), tomorrow.plusDays(3).weekday())).map { it.ordinal })
    }
    var monthDay by rememberSaveable(open) {
        mutableStateOf(if (repeat is Repeat.Monthly) repeat.day ?: LAST else tomorrow.dayOfMonth)
    }

    fun result(kind: Kind?): Repeat = when (kind) {
        Kind.ONCE -> Repeat.Once(once)
        Kind.DAILY -> Repeat.Daily
        Kind.WEEKDAYS -> Repeat.Weekdays
        Kind.CHOSEN -> Repeat.Days(chosen.sorted().map { Weekday.entries[it] })
        Kind.MONTHLY -> Repeat.Monthly(monthDay.takeIf { it != LAST })
        null -> repeat
    }
    val titles = mapOf(
        DaysPage.OPTIONS to stringResource(R.string.days),
        DaysPage.CHOSEN to stringResource(R.string.chosen_days),
        DaysPage.MONTH to stringResource(R.string.every_month_on),
    )

    SheetHost(
        page,
        title = { titles[it] },
        onDismiss = { onPage(null) },
        onBack = { onPage(if (page == DaysPage.OPTIONS) null else DaysPage.OPTIONS) },
    ) { shown ->
        when (shown) {
            DaysPage.OPTIONS -> {
                Column(Modifier.selectableGroup()) {
                    RadioRow(stringResource(R.string.once), kind == Kind.ONCE, onceLabel(LocalDate.parse(once))) { onPage(DaysPage.ONCE) }
                    Line()
                    RadioRow(stringResource(R.string.every_day), kind == Kind.DAILY) { kind = Kind.DAILY }
                    Line()
                    RadioRow(stringResource(R.string.weekdays), kind == Kind.WEEKDAYS) { kind = Kind.WEEKDAYS }
                    Line()
                    RadioRow(stringResource(R.string.chosen_days), kind == Kind.CHOSEN, Words.days(result(Kind.CHOSEN))) { onPage(DaysPage.CHOSEN) }
                    Line()
                    RadioRow(stringResource(R.string.every_month), kind == Kind.MONTHLY, Words.days(result(Kind.MONTHLY))) { onPage(DaysPage.MONTH) }
                }
                Done { onDone(result(kind)) }
            }
            DaysPage.ONCE -> {
                MonthCalendar(LocalDate.parse(once), today) { once = it.toString() }
                Done { onDone(result(Kind.ONCE)) }
            }
            DaysPage.CHOSEN -> {
                WeekdayPicker(chosen) { chosen = it }
                Done(enabled = chosen.isNotEmpty()) { onDone(result(Kind.CHOSEN)) }
            }
            DaysPage.MONTH -> {
                MonthDays(monthDay) { monthDay = it }
                Done { onDone(result(Kind.MONTHLY)) }
            }
        }
    }
}

/** Stands for the last day of the month. */
private const val LAST = 0

private fun LocalDate.weekday() = Weekday.entries[dayOfWeek.ordinal]

private fun onceLabel(date: LocalDate): String = Words.date(date).replaceFirst(" ", ", ")

@Composable
private fun Done(enabled: Boolean = true, onClick: () -> Unit) =
    Button(stringResource(R.string.done), onClick, Modifier.fillMaxWidth(), enabled = enabled)

@Composable
private fun MonthCalendar(selected: LocalDate, today: LocalDate, onSelect: (LocalDate) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(YearMonth.from(selected).toString()) }
    val month = YearMonth.parse(shown)
    val first = month.atDay(1)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Title("${first.monthName()} ${month.year}", 18, Modifier.weight(1f), Bold)
        MonthButton(stringResource(R.string.previous_month), month > YearMonth.from(today), Modifier.rotate(180f)) { shown = month.minusMonths(1).toString() }
        MonthButton(stringResource(R.string.next_month), true) { shown = month.plusMonths(1).toString() }
    }
    LimitFontScale(1.3f) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().height(24.dp).clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                DayOfWeek.entries.forEach {
                    Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) { Txt(it.short(), 12, Medium, colors.muted, maxLines = 1) }
                }
            }
            val lead = first.dayOfWeek.ordinal
            (0 until (lead + month.lengthOfMonth() + 6) / 7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    (0..6).forEach { column ->
                        val day = week * 7 + column - lead + 1
                        if (day in 1..month.lengthOfMonth()) {
                            val date = month.atDay(day)
                            DayCell(day, date == selected, Words.date(date), enabled = date >= today) { onSelect(date) }
                        } else {
                            Box(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthButton(label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Sym(R.drawable.ic_chevron, modifier, tint = if (enabled) colors.text else colors.muted, description = label)
}

@Composable
private fun RowScope.DayCell(day: Int, selected: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.weight(1f),
    contentAlignment = Alignment.Center,
) {
    Box(
        Modifier
            .widthIn(max = 44.dp)
            .fillMaxWidth()
            .height(44.dp)
            .clip(CircleShape)
            .background(if (selected) colors.accent else colors.surface)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Txt(
            "$day", 15,
            when { selected -> Bold; enabled -> SemiBold; else -> Medium },
            when { selected -> colors.onAccent; enabled -> colors.text; else -> colors.muted },
            Modifier.clearAndSetSemantics { },
            maxLines = 1,
        )
    }
}

@Composable
private fun WeekdayPicker(chosen: List<Int>, onChange: (List<Int>) -> Unit) = LimitFontScale(1.15f) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        DayOfWeek.entries.forEach { day ->
            val on = day.ordinal in chosen
            val label = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .widthIn(max = 44.dp)
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(if (on) colors.accent else colors.surface2)
                        .toggleable(on, role = Role.Checkbox) { onChange(if (it) (chosen + day.ordinal).sorted() else chosen - day.ordinal) }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Txt(day.short(), 13, if (on) Bold else SemiBold, if (on) colors.onAccent else colors.text, Modifier.clearAndSetSemantics { }, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MonthDays(selected: Int, onSelect: (Int) -> Unit) = LimitFontScale(1.3f) {
    BoxWithConstraints {
        // As wide as the four days it stands in for, with the gaps between them
        val rest = (maxWidth - 12.dp) / 7 * 4 + 6.dp
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..31).chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    week.forEach { day -> DayCell(day, day == selected, Words.days(Repeat.Monthly(day))) { onSelect(day) } }
                    if (week.size < 7) LastDay(selected == LAST, Modifier.width(rest)) { onSelect(LAST) }
                }
            }
        }
    }
}

@Composable
private fun LastDay(on: Boolean, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier
        .height(44.dp)
        .clip(CircleShape)
        .background(if (on) colors.accent else colors.surface2)
        .selectable(on, role = Role.RadioButton, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Txt(stringResource(R.string.last_day), 15, if (on) Bold else SemiBold, if (on) colors.onAccent else colors.text, maxLines = 1)
}
