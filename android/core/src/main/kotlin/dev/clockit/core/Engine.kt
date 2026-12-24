package dev.clockit.core

import java.time.LocalDate
import java.time.ZoneId

/** Everything the engine may look at. It has no clock, no storage and no Android of its own. */
data class World(
    val now: Long,
    val zone: ZoneId,
    val rules: List<Rule>,
    /** Unlock to lock, oldest first. An open one ends at [now] or later. Null without usage access. */
    val phone: List<Interval>?,
    val laptop: List<Interval> = emptyList(),
    /** Null without calendar permission. */
    val events: List<CalendarEvent>? = null,
    /** Occurrence dates already dealt with (rang, missed, suppressed, or woken by the other wake rule), by rule id. */
    val done: Map<String, Set<LocalDate>> = emptyMap(),
    /** When an interval rule last fired or was switched on, by rule id. */
    val countFrom: Map<String, Long> = emptyMap(),
)

/** [note] is one of the `armed` notes in docs/PROTOCOL.md. */
data class Next(val at: Long?, val date: LocalDate?, val note: String? = null)

/** What to do when the system alarm for a rule goes off. */
sealed interface Decision {
    data class Fire(val date: LocalDate) : Decision
    /** Not yet. Arm again for [at]. */
    data class Later(val at: Long, val date: LocalDate) : Decision
    /** Not today: `already_up`, `sleep_rule_earlier`, `muted`, `phone_locked`, `no_events`, `skipped`, `off`. */
    data class Silent(val date: LocalDate, val reason: String) : Decision
}

object Engine {
    /** Null when there was no activity in the last 36 hours. */
    fun sleepStart(now: Long, phone: List<Interval>, laptop: List<Interval>): Long? = TODO()

    /** The sleep start, only while the owner counts as asleep. */
    fun asleepSince(now: Long, phone: List<Interval>, laptop: List<Interval>): Long? = TODO()

    fun next(rule: Rule, world: World): Next = TODO()

    /** The rule was armed for [date]. [phoneLocked] is the state right now. */
    fun decide(rule: Rule, date: LocalDate, world: World, phoneLocked: Boolean): Decision = TODO()

    /** The mute rule in force at [world].now, if any. */
    fun mutedBy(world: World): Rule? = TODO()

    /** Occurrence dates of a repeat, from [from] on. */
    fun dates(repeat: Repeat, from: LocalDate): Sequence<LocalDate> = TODO()
}
