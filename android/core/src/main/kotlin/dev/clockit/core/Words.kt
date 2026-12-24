package dev.clockit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Plain words, exactly as in docs/RULES.md. English only. */
object Words {
    private const val WAITING = "Your agent hasn't read this yet. It won't start by itself."
    private const val UNSUPPORTED = "This version of the app doesn't know this kind of rule. Update ClockIt to use it."
    private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    fun explanation(rule: Rule): String {
        val whenPart = rule.`when`
        val how = rule.how
        if (rule.status == RuleStatus.WAITING || whenPart == null || how == null) return WAITING
        val repeat = rule.repeat
        if (whenPart is When.Unknown || how is How.Unknown || repeat is Repeat.Unknown) return UNSUPPORTED

        val days = phrase(repeat)
        if (whenPart is When.Window) return "This keeps reminders quiet from ${whenPart.from} to ${whenPart.to} $days. Alarms still ring."

        val does = if (how is How.Alarm) "rings" else "sends a notification"
        val someDays = if (repeat == Repeat.Daily) "" else ", $days"
        val again = (how as? How.Notify)?.againEveryMin?.let(::duration)
        val locked = (how as? How.Notify)?.until == Until.PHONE_LOCKED
        val until = if (locked) "until you lock your phone." else "until you dismiss it."
        // Ends the sentence that ends with the days
        val end = if (again == null) "." else ", then again every $again $until" + if (locked) " Laptop activity doesn't count." else ""
        val repeats = if (again == null) "" else " It repeats every $again $until"

        return when (whenPart) {
            is When.Time ->
                if (repeat is Repeat.Once) "This $does once, $days at ${whenPart.at}$end"
                else "This $does at ${whenPart.at} $days$end"
            is When.Sleep ->
                "This $does ${duration(whenPart.afterMin)} after you last used your phone or laptop$someDays. " +
                    "Unlocks under 15 minutes don't count, and it never $does before ${whenPart.notBefore} or after ${whenPart.notAfter}.$repeats"
            is When.Event -> {
                val floor = whenPart.notBefore?.let { ", but never before $it" } ?: ""
                val wake = if (how is How.Alarm) ", and if your wake alarm is earlier, that one rings instead" else ""
                "This $does ${duration(whenPart.beforeMin)} before the first event in your calendar$someDays$floor. All-day events don't count$wake.$repeats"
            }
            is When.Interval -> {
                val between = if (whenPart.from != null) ", between ${whenPart.from} and ${whenPart.to}" else ""
                val every = duration(whenPart.everyMin)
                if (whenPart.during == During.ALWAYS) "This $does every $every $days$between$end"
                else "This $does after every $every on your ${device(whenPart.during)} $days$between$end A break of 15 minutes starts the count again."
            }
            is When.Window, is When.Unknown -> UNSUPPORTED // both handled above
        }
    }

    /** The part of the Home subtitle that only depends on the rule. */
    fun subtitle(rule: Rule): String {
        if (rule.status == RuleStatus.WAITING) return "Waiting for your agent"
        return when (val it = rule.`when`) {
            null -> "Waiting for your agent"
            is When.Time -> "${if (rule.repeat is Repeat.Once) onceDate(rule.repeat) else days(rule.repeat)} at ${it.at}"
            is When.Sleep -> "${duration(it.afterMin)} after sleep starts"
            is When.Event -> "${duration(it.beforeMin)} before"
            is When.Interval -> "Every ${duration(it.everyMin)}" + if (it.during == During.ALWAYS) "" else " on my ${device(it.during)}"
            is When.Window -> "${it.from} to ${it.to}"
            is When.Unknown -> "Needs a newer app"
        }
    }

    /** The Home subtitle with what only the phone knows: "07:12 · asleep since 23:12", "1 hour before · next Tue 06:30", "Tomorrow at 08:00". */
    fun homeSubtitle(rule: Rule, next: Next, asleepSince: Long?, now: Long, zone: ZoneId): String {
        val plain = subtitle(rule)
        val at = next.at ?: return plain
        if (rule.status == RuleStatus.WAITING) return plain
        val today = localDate(now, zone)
        val day = localDate(at, zone)
        val whenPart = rule.`when`
        return when {
            whenPart is When.Sleep && asleepSince != null && at - now < 24 * HOUR ->
                "${time(at, zone)} · asleep since ${time(asleepSince, zone)}"
            whenPart is When.Event -> {
                val far = ChronoUnit.DAYS.between(today, day) >= 7
                "$plain · next ${if (far) date(day) else weekday(day)} ${time(at, zone)}"
            }
            whenPart is When.Time && rule.repeat is Repeat.Once && day == today -> "Today at ${whenPart.at}"
            whenPart is When.Time && rule.repeat is Repeat.Once && day == today.plusDays(1) -> "Tomorrow at ${whenPart.at}"
            else -> plain
        }
    }

    /** "Every day", "Weekdays", "Mon, Thu", "On the 14th", "Last day of the month", "Once, Mon 14 Dec". */
    fun days(repeat: Repeat): String = when (repeat) {
        is Repeat.Once -> "Once, ${onceDate(repeat)}"
        Repeat.Daily -> "Every day"
        Repeat.Weekdays -> "Weekdays"
        is Repeat.Days -> repeat.days.sorted().joinToString(", ") { DAYS[it.ordinal] }
        is Repeat.Monthly -> if (repeat.day == null) "Last day of the month" else "On the ${ordinal(repeat.day)}"
        is Repeat.Unknown -> "Needs a newer app"
    }

    /** "1 hour 30 minutes" */
    fun duration(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return listOfNotNull(
            if (hours > 0) "$hours ${if (hours == 1) "hour" else "hours"}" else null,
            if (rest > 0 || hours == 0) "$rest ${if (rest == 1) "minute" else "minutes"}" else null,
        ).joinToString(" ")
    }

    /** "4h 12m", "26m", "34h 00m", and from 100 hours on "464h". Rounded to the nearest minute, like the server does. */
    fun short(ms: Long): String {
        val minutes = (ms.coerceAtLeast(0) + MINUTE / 2) / MINUTE
        return when {
            minutes < 60 -> "${minutes}m"
            minutes < 6000 -> "${minutes / 60}h ${two(minutes % 60)}m"
            else -> "${(minutes + 30) / 60}h"
        }
    }

    /** "Mon 14 Dec" */
    fun date(date: LocalDate): String = "${weekday(date)} ${date.dayOfMonth} ${month(date)}"

    /** "23:12" */
    fun time(at: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(at).atZone(zone).let { "${two(it.hour.toLong())}:${two(it.minute.toLong())}" }

    /** "just now", "2 min ago", "3 h ago", "Tue 09:12", and "Tue 8 Dec" from a week on. */
    fun ago(at: Long, now: Long, zone: ZoneId): String {
        val passed = now - at
        val day = localDate(at, zone)
        return when {
            passed < MINUTE -> "just now"
            passed < HOUR -> "${passed / MINUTE} min ago"
            passed < 24 * HOUR -> "${passed / HOUR} h ago"
            ChronoUnit.DAYS.between(day, localDate(now, zone)) < 7 -> "${weekday(day)} ${time(at, zone)}"
            else -> date(day)
        }
    }

    /** "every day", "on Mon and Thu", "on the last day of every month" */
    private fun phrase(repeat: Repeat): String = when (repeat) {
        is Repeat.Once -> "on ${onceDate(repeat)}"
        Repeat.Daily -> "every day"
        Repeat.Weekdays -> "on weekdays"
        is Repeat.Days -> {
            val names = repeat.days.sorted().map { DAYS[it.ordinal] }
            "on " + if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        is Repeat.Monthly -> if (repeat.day == null) "on the last day of every month" else "on the ${ordinal(repeat.day)} of every month"
        is Repeat.Unknown -> ""
    }

    private fun onceDate(repeat: Repeat.Once): String = dateOf(repeat.date)?.let(::date) ?: repeat.date

    private fun ordinal(day: Int): String = "$day" + when {
        day in 11..13 -> "th"
        day % 10 == 1 -> "st"
        day % 10 == 2 -> "nd"
        day % 10 == 3 -> "rd"
        else -> "th"
    }

    private fun device(during: During) = if (during == During.LAPTOP) "laptop" else "phone"
    private fun two(number: Long) = number.toString().padStart(2, '0')
    internal fun weekday(date: LocalDate) = DAYS[date.dayOfWeek.value - 1]
    internal fun month(date: LocalDate) = MONTHS[date.monthValue - 1]
}
