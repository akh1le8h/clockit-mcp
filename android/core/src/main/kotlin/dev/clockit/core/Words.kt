package dev.clockit.core

import java.time.LocalDate
import java.time.ZoneId

/** Plain words, exactly as in docs/RULES.md. English only. */
object Words {
    fun explanation(rule: Rule): String = TODO()

    /** The part of the Home subtitle that only depends on the rule. */
    fun subtitle(rule: Rule): String = TODO()

    /** The Home subtitle with what only the phone knows: "07:12 · asleep since 23:12", "1 hour before · next Tue 06:30", "Tomorrow at 08:00". */
    fun homeSubtitle(rule: Rule, next: Next, asleepSince: Long?, now: Long, zone: ZoneId): String = TODO()

    /** "Every day", "Weekdays", "Mon, Thu", "On the 14th", "Last day of the month", "Once, Mon 14 Dec". */
    fun days(repeat: Repeat): String = TODO()

    /** "1 hour 30 minutes" */
    fun duration(minutes: Int): String = TODO()

    /** "4h 12m", "26m", "34h 00m", and from 100 hours on "464h". */
    fun short(ms: Long): String = TODO()

    /** "Mon 14 Dec" */
    fun date(date: LocalDate): String = TODO()

    /** "23:12" */
    fun time(at: Long, zone: ZoneId): String = TODO()

    /** "just now", "2 min ago", "3 h ago", "Tue 09:12" */
    fun ago(at: Long, now: Long, zone: ZoneId): String = TODO()
}
