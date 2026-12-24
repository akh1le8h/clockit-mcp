package dev.clockit.ui

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.How
import dev.clockit.core.Rule
import dev.clockit.core.RuleStatus
import dev.clockit.core.Until
import dev.clockit.core.When
import dev.clockit.core.Words
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Small phrases that only the screens need. Everything about rules comes from [Words]. */

internal fun zone(): ZoneId = ZoneId.systemDefault()

internal fun Long.date(): LocalDate = Instant.ofEpochMilli(this).atZone(zone()).toLocalDate()

internal fun DayOfWeek.short(): String = getDisplayName(TextStyle.SHORT, Locale.ENGLISH)

internal fun LocalDate.monthName(): String = month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

/** "Mon 07:12" in the coming week, "Mon 28 Dec 07:12" later on. */
internal fun dayAndTime(at: Long, now: Long): String {
    val day = at.date()
    val soon = ChronoUnit.DAYS.between(now.date(), day) in 0..6
    return "${if (soon) day.dayOfWeek.short() else Words.date(day)} ${Words.time(at, zone())}"
}

/** "Tomorrow at 10:00" */
@Composable
internal fun whenPhrase(event: CalendarEvent, now: Long): String {
    val day = event.start.date()
    val name = when (ChronoUnit.DAYS.between(now.date(), day)) {
        0L -> stringResource(R.string.today)
        1L -> stringResource(R.string.tomorrow)
        in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        else -> Words.date(day)
    }
    return if (event.allDay) stringResource(R.string.all_day_on, name)
    else stringResource(R.string.day_at, name, Words.time(event.start, zone()))
}

/** "3h", "1h 05m", "24m". Whole hours are written without minutes, as on the timeline. */
internal fun brief(minutes: Int): String = when {
    minutes < 60 -> "${minutes}m"
    minutes % 60 == 0 -> "${minutes / 60}h"
    else -> Words.short(minutes * 60_000L)
}

internal fun minutes(from: Long, to: Long): Int = ((to - from) / 60_000).toInt()

/** "4h 12m" from minutes. */
internal fun short(minutes: Int): String = Words.short(minutes * 60_000L)

/** "https://clockit.alex.workers.dev" without the scheme. */
internal fun String.host(): String = substringAfter("://").trimEnd('/')

@Composable
internal fun Category.label(): String = stringResource(
    when (this) {
        Category.PRODUCTIVE -> R.string.productive
        Category.PERSONAL -> R.string.personal
        Category.WASTED -> R.string.wasted
    },
)

@Composable
internal fun Category.color() = when (this) {
    Category.PRODUCTIVE -> colors.productive
    Category.PERSONAL -> colors.personal
    Category.WASTED -> colors.danger
}

@DrawableRes
internal fun Rule.icon(): Int = if (status == RuleStatus.WAITING) R.drawable.ic_agent else when (`when`) {
    is When.Sleep -> R.drawable.ic_moon
    is When.Event -> R.drawable.ic_calendar
    is When.Window -> R.drawable.ic_clock
    else -> when (val h = how) {
        is How.Alarm -> R.drawable.ic_alarm
        is How.Notify -> if (h.until == Until.PHONE_LOCKED) R.drawable.ic_lock else R.drawable.ic_bell
        is How.Mute -> R.drawable.ic_clock
        else -> R.drawable.ic_notes
    }
}

@Composable
internal fun days(count: Int): String = pluralStringResource(R.plurals.days, count, count)
