package dev.clockit.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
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
    /**
     * Occurrence dates already dealt with (rang, missed, suppressed, or settled by the other wake rule), by rule id.
     * Add a date after [Engine.decide] said what to do with it, not before. Interval and window rules don't use this.
     */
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
    /**
     * Not today: `already_up`, `sleep_rule_earlier`, `muted`, `phone_locked`, `no_events`, `skipped`, `off`, or `done`
     * when [World.done] has the date. `needs_use` means a device interval whose device is no longer in use: nothing to
     * report, [Engine.next] says when to look again.
     */
    data class Silent(val date: LocalDate, val reason: String) : Decision
}

object Engine {
    private const val ASLEEP_AFTER = 60 * MINUTE
    private const val SHORT_USE = 15 * MINUTE
    private const val NIGHT_BUDGET = 15 * MINUTE
    private const val LOOK_BACK = 36 * HOUR
    /** "More than a minute away" means arming again instead of ringing. */
    private const val SAME_MINUTE = MINUTE
    /** A break this long starts the count of a device interval again. */
    private const val BREAK = 15 * MINUTE
    /** The server passes laptop activity on every 5 minutes, so a laptop is still in use when its last beat is this fresh. */
    private const val LAPTOP_LAG = 6 * MINUTE
    /** How late an alarm may ring (docs/RULES.md, Ringing). */
    private const val LATE = 10 * MINUTE

    // Sleep

    /** Null when there was no activity in the last 36 hours. */
    fun sleepStart(now: Long, phone: List<Interval>, laptop: List<Interval>): Long? {
        var start: Long? = null
        var ignored = 0L
        for ((a, b) in merge(now, phone, laptop)) {
            if (b <= now - LOOK_BACK) continue
            val before = start
            if (before != null && a - before >= ASLEEP_AFTER && b - a < SHORT_USE && ignored + (b - a) <= NIGHT_BUDGET) {
                ignored += b - a
            } else {
                start = b
                ignored = 0
            }
        }
        return start
    }

    /** The sleep start, only while the owner counts as asleep. */
    fun asleepSince(now: Long, phone: List<Interval>, laptop: List<Interval>): Long? =
        sleepStart(now, phone, laptop)?.takeIf { now - it >= ASLEEP_AFTER }

    /** One ordered list, clipped to [now], in which intervals that overlap or touch are one. */
    fun merge(now: Long, vararg lists: List<Interval>): List<Interval> {
        val merged = ArrayList<Interval>()
        lists.asSequence().flatten()
            .filter { it.from <= it.to && it.from <= now }
            .map { Interval(it.from, minOf(it.to, now)) }
            .sortedBy { it.from }
            .forEach {
                val last = merged.lastOrNull()
                if (last != null && it.from <= last.to) merged[merged.size - 1] = Interval(last.from, maxOf(last.to, it.to))
                else merged += it
            }
        return merged
    }

    // When a rule fires

    fun next(rule: Rule, world: World): Next {
        val whenPart = rule.`when`
        return when {
            rule.status == RuleStatus.WAITING -> none("waiting")
            !supported(rule) -> none("unsupported")
            !rule.enabled -> none("off")
            whenPart is When.Time -> nextTime(whenPart, rule, world)
            whenPart is When.Sleep -> nextSleep(whenPart, rule, world)
            whenPart is When.Event -> nextEvent(whenPart, rule, world)
            whenPart is When.Window -> nextWindow(whenPart, rule, world)
            whenPart is When.Interval && whenPart.during == During.ALWAYS -> nextTick(whenPart, rule, world)
            whenPart is When.Interval -> nextUse(whenPart, rule, world)
            else -> none("unsupported")
        }
    }

    /**
     * The rule was armed for [date]. [phoneLocked] is the state right now. The occurrence ends with every answer but
     * [Decision.Later], so [date] then goes into [World.done] (for an interval, now into [World.countFrom]). When a wake
     * alarm fires, [settles] names the other rules that are done for the date too.
     */
    fun decide(rule: Rule, date: LocalDate, world: World, phoneLocked: Boolean): Decision {
        val whenPart = rule.`when`
        if (rule.status == RuleStatus.WAITING || !supported(rule) || !rule.enabled) return Decision.Silent(date, "off")
        if (whenPart is When.Interval) return quiet(decideInterval(whenPart, rule, date, world), rule, world, phoneLocked)
        if (dateOf(rule.skipDate) == date) return Decision.Silent(date, "skipped")
        if (whenPart !is When.Window && date in world.done[rule.id].orEmpty()) return Decision.Silent(date, "done")
        if (!applies(rule.repeat, date)) return Decision.Silent(date, "off")

        val decision = when (whenPart) {
            is When.Time -> fireOrWait(instantOf(date, clockOf(whenPart.at)!!, world.zone), date, world)
            is When.Window -> fireOrWait(instantOf(date, clockOf(whenPart.from)!!, world.zone), date, world)
            is When.Sleep -> {
                val wait = fireOrWait(sleepFire(whenPart, date, world), date, world)
                if (wait is Decision.Fire && alreadyUp(whenPart, date, world)) Decision.Silent(date, "already_up") else wait
            }
            is When.Event -> decideEvent(whenPart, rule, date, world)
            else -> Decision.Silent(date, "off")
        }
        return quiet(decision, rule, world, phoneLocked)
    }

    /**
     * Only one of a sleep and an event alarm wakes the owner on a date. These are the ids of the rules that are done for
     * [date] because [rule] has just rung.
     */
    fun settles(rule: Rule, date: LocalDate, world: World): Set<String> {
        if (rule.how !is How.Alarm) return emptySet()
        val other: (When?) -> Boolean = when (rule.`when`) {
            is When.Sleep -> { it -> it is When.Event }
            is When.Event -> { it -> it is When.Sleep }
            else -> return emptySet()
        }
        return world.rules.filter { it.id != rule.id && other(it.`when`) && it.how is How.Alarm && due(it, date, world) }
            .mapTo(LinkedHashSet()) { it.id }
    }

    /**
     * When the rule fires on [date], as far as is known now, whether that is past or to come. Null when it doesn't, and
     * for intervals and windows. The time a system alarm was set for may be older than this.
     */
    fun time(rule: Rule, date: LocalDate, world: World): Long? {
        if (rule.status == RuleStatus.WAITING || !supported(rule)) return null
        return when (val whenPart = rule.`when`) {
            is When.Time -> instantOf(date, clockOf(whenPart.at)!!, world.zone)
            is When.Sleep -> sleepFire(whenPart, date, world)
            is When.Event -> firstEvents(world.events.orEmpty(), world.zone)[date]?.let { eventFire(whenPart, date, it, world.zone) }
            else -> null
        }
    }

    /** The mute rule in force at [world].now, if any. */
    fun mutedBy(world: World): Rule? = world.rules.firstOrNull { rule ->
        val whenPart = rule.`when`
        whenPart is When.Window && rule.enabled && rule.status == RuleStatus.ACTIVE && supported(rule) && inForce(whenPart, rule, world) != null
    }

    /** Occurrence dates of a repeat, from [from] on. */
    fun dates(repeat: Repeat, from: LocalDate): Sequence<LocalDate> {
        val days = generateSequence(from) { it.plusDays(1) }
        return when (repeat) {
            is Repeat.Once -> dateOf(repeat.date)?.takeIf { it >= from }?.let { sequenceOf(it) } ?: emptySequence()
            Repeat.Daily -> days
            Repeat.Weekdays -> days.filter { applies(repeat, it) }
            is Repeat.Days -> if (repeat.days.isEmpty()) emptySequence() else days.filter { applies(repeat, it) }
            is Repeat.Monthly -> generateSequence(YearMonth.from(from)) { it.plusMonths(1) }.map { dayIn(repeat, it) }.filter { it >= from }
            is Repeat.Unknown -> emptySequence()
        }
    }

    /** Whether [date] is one of the repeat's dates. */
    fun applies(repeat: Repeat, date: LocalDate): Boolean = when (repeat) {
        is Repeat.Once -> dateOf(repeat.date) == date
        Repeat.Daily -> true
        Repeat.Weekdays -> date.dayOfWeek <= DayOfWeek.FRIDAY
        is Repeat.Days -> Weekday.entries[date.dayOfWeek.value - 1] in repeat.days
        is Repeat.Monthly -> dayIn(repeat, YearMonth.from(date)) == date
        is Repeat.Unknown -> false
    }

    private fun dayIn(repeat: Repeat.Monthly, month: YearMonth): LocalDate =
        month.atDay(minOf((repeat.day ?: 31).coerceAtLeast(1), month.lengthOfMonth()))

    private fun none(note: String?) = Next(null, null, note)

    private fun supported(rule: Rule): Boolean {
        val whenPart = rule.`when` ?: return false
        val how = rule.how ?: return false
        return whenPart.usable() && rule.repeat.usable() && how !is How.Unknown && (whenPart is When.Window) == (how is How.Mute)
    }

    /** Neither skipped nor dealt with. */
    private fun open(rule: Rule, date: LocalDate, world: World) =
        dateOf(rule.skipDate) != date && date !in world.done[rule.id].orEmpty()

    /** Whether an active rule still has its turn on [date]. */
    private fun due(rule: Rule, date: LocalDate, world: World) =
        rule.status == RuleStatus.ACTIVE && rule.enabled && supported(rule) && applies(rule.repeat, date) && open(rule, date, world)

    private fun today(world: World) = localDate(world.now, world.zone)

    /** For a moment that has just passed and still counts: at once, which is after now. */
    private fun atOnce(world: World, limit: Long) = minOf(world.now + SECOND, limit)

    private fun fireOrWait(at: Long, date: LocalDate, world: World): Decision =
        if (at - world.now > SAME_MINUTE) Decision.Later(at, date) else Decision.Fire(date)

    private fun quiet(decision: Decision, rule: Rule, world: World, phoneLocked: Boolean): Decision {
        val notify = rule.how as? How.Notify
        return when {
            decision !is Decision.Fire || notify == null -> decision
            mutedBy(world) != null -> Decision.Silent(decision.date, "muted")
            notify.until == Until.PHONE_LOCKED && phoneLocked -> Decision.Silent(decision.date, "phone_locked")
            else -> decision
        }
    }

    // time

    private fun nextTime(time: When.Time, rule: Rule, world: World): Next {
        val clock = clockOf(time.at)!!
        return dates(rule.repeat, today(world)).filter { open(rule, it, world) }
            .map { Next(instantOf(it, clock, world.zone), it) }
            .firstOrNull { it.at!! > world.now } ?: none("finished")
    }

    // sleep

    private fun nextSleep(sleep: When.Sleep, rule: Rule, world: World): Next {
        val last = clockOf(sleep.notAfter)!!
        // Without usage access nobody knows when sleep began. Ringing late is better than not at all
        val note = if (world.phone == null) "no_usage_access" else null
        val date = dates(rule.repeat, today(world)).filter { open(rule, it, world) }
            .firstOrNull { instantOf(it, last, world.zone) > world.now } ?: return none("finished")
        val fire = sleepFire(sleep, date, world)
        return Next(if (fire > world.now) fire else atOnce(world, instantOf(date, last, world.zone)), date, note)
    }

    private fun sleepFire(sleep: When.Sleep, date: LocalDate, world: World): Long {
        val first = instantOf(date, clockOf(sleep.notBefore)!!, world.zone)
        val last = instantOf(date, clockOf(sleep.notAfter)!!, world.zone)
        val start = world.phone?.let { sleepStart(world.now, it, world.laptop) } ?: return last
        return (start + sleep.afterMin * MINUTE).coerceIn(first, last)
    }

    /** The alarm rings only because it reached its latest time, and the owner has slept and is using a device. */
    private fun alreadyUp(sleep: When.Sleep, date: LocalDate, world: World): Boolean {
        val phone = world.phone ?: return false
        val start = sleepStart(world.now, phone, world.laptop) ?: return false
        if (start + sleep.afterMin * MINUTE <= instantOf(date, clockOf(sleep.notAfter)!!, world.zone)) return false
        val evening = startOf(date, world.zone) - 6 * HOUR
        val uses = merge(world.now, phone, world.laptop).filter { it.to > evening }
        return uses.isNotEmpty() && world.now - uses.last().to < 60 * MINUTE &&
            uses.zipWithNext().any { (a, b) -> b.from - a.to >= 3 * HOUR }
    }

    // event

    /** The start of the first event that counts, by the day it starts on. */
    private fun firstEvents(events: List<CalendarEvent>, zone: ZoneId): Map<LocalDate, Long> =
        events.filter { !it.allDay && !it.declined }.groupBy({ localDate(it.start, zone) }, { it.start }).mapValues { it.value.min() }

    private fun eventFire(event: When.Event, date: LocalDate, start: Long, zone: ZoneId): Long {
        val floor = clockOf(event.notBefore)?.let { instantOf(date, it, zone) } ?: Long.MIN_VALUE
        return minOf(maxOf(start - event.beforeMin * MINUTE, floor), start)
    }

    private fun nextEvent(event: When.Event, rule: Rule, world: World): Next {
        val once = (rule.repeat as? Repeat.Once)?.let { dateOf(it.date) }
        if (once != null && (once < today(world) || !open(rule, once, world))) return none("finished")
        val starts = firstEvents(world.events ?: return none("no_calendar"), world.zone)
        for ((date, start) in starts.toSortedMap()) {
            if (start <= world.now || !applies(rule.repeat, date) || !open(rule, date, world)) continue
            val fire = eventFire(event, date, start, world.zone)
            if (fire > world.now) return Next(fire, date)
            // The time has passed while the rule was on, so the calendar changed. The event is still ahead: ring now
            if (rule.updatedAt <= fire) return Next(atOnce(world, start), date)
        }
        return none(if (once != null && once == today(world) && once in starts) "finished" else "no_events")
    }

    private fun decideEvent(event: When.Event, rule: Rule, date: LocalDate, world: World): Decision {
        // The permission is gone since the alarm was armed. It rings on what was known then
        val events = world.events ?: return Decision.Fire(date)
        val start = firstEvents(events, world.zone)[date] ?: return Decision.Silent(date, "no_events")
        val fire = eventFire(event, date, start, world.zone)
        val decision = fireOrWait(fire, date, world)
        if (decision !is Decision.Fire || rule.how !is How.Alarm) return decision
        val beaten = world.rules.any { other ->
            val sleep = other.`when`
            sleep is When.Sleep && other.id != rule.id && other.how is How.Alarm && due(other, date, world) &&
                // One that can no longer ring, or won't, wakes nobody
                instantOf(date, clockOf(sleep.notAfter)!!, world.zone) >= world.now - SAME_MINUTE &&
                !alreadyUp(sleep, date, world) &&
                sleepFire(sleep, date, world) <= fire
        }
        return if (beaten) Decision.Silent(date, "sleep_rule_earlier") else decision
    }

    // window

    /** A stretch of time that belongs to an occurrence date. */
    private class Span(val date: LocalDate, val from: Long, val to: Long)

    private fun span(date: LocalDate, from: LocalTime, to: LocalTime, zone: ZoneId) =
        Span(date, instantOf(date, from, zone), instantOf(if (to <= from) date.plusDays(1) else date, to, zone))

    private fun inForce(window: When.Window, rule: Rule, world: World): Span? {
        val today = today(world)
        return listOf(today.minusDays(1), today).filter { applies(rule.repeat, it) && dateOf(rule.skipDate) != it }
            .map { span(it, clockOf(window.from)!!, clockOf(window.to)!!, world.zone) }
            .firstOrNull { world.now >= it.from && world.now < it.to }
    }

    /** The next time it starts. A one-time window that is in force has no next start and isn't finished either. */
    private fun nextWindow(window: When.Window, rule: Rule, world: World): Next {
        val from = clockOf(window.from)!!
        dates(rule.repeat, today(world)).filter { dateOf(rule.skipDate) != it }
            .map { Next(instantOf(it, from, world.zone), it) }
            .firstOrNull { it.at!! > world.now }?.let { return it }
        return inForce(window, rule, world)?.let { Next(null, it.date) } ?: none("finished")
    }

    // interval, always

    /** The stretch in which an interval rule counts on [date]: between its two times, or the whole day. */
    private fun counting(interval: When.Interval, date: LocalDate, zone: ZoneId): Span {
        val from = clockOf(interval.from)
        val to = clockOf(interval.to)
        return if (from == null || to == null) Span(date, startOf(date, zone), startOf(date.plusDays(1), zone))
        else span(date, from, to, zone)
    }

    /** The first time after [after] that a multiple of `every_min` has passed since the start of a day's stretch. */
    private fun tickAfter(interval: When.Interval, rule: Rule, after: Long, zone: ZoneId): Next? {
        val every = interval.everyMin * MINUTE
        val wholeDay = interval.from == null
        // 00:00 belongs to the new day, and only counts when the interval comes out even
        val first = if (wholeDay && 24 * HOUR % every == 0L) 0L else 1L
        return dates(rule.repeat, localDate(after, zone).minusDays(1)).filter { dateOf(rule.skipDate) != it }
            // Every 10 hours between 09:00 and 18:00 never comes
            .take(100)
            .firstNotNullOfOrNull { date ->
                val span = counting(interval, date, zone)
                val turn = maxOf(first, Math.floorDiv(after - span.from, every) + 1)
                val at = span.from + turn * every
                if (if (wholeDay) at < span.to else at <= span.to) Next(at, date) else null
            }
    }

    private fun nextTick(interval: When.Interval, rule: Rule, world: World): Next =
        tickAfter(interval, rule, world.now, world.zone) ?: none(if (over(interval, rule, world)) "finished" else "unsupported")

    private fun over(interval: When.Interval, rule: Rule, world: World): Boolean {
        val once = (rule.repeat as? Repeat.Once)?.let { dateOf(it.date) } ?: return false
        return dateOf(rule.skipDate) == once || counting(interval, once, world.zone).to <= world.now ||
            interval.during == During.ALWAYS
    }

    // interval, on a device

    private class Use(val inUse: Boolean, val missing: Long, val counting: Span?, val ahead: List<Span>)

    private fun use(interval: When.Interval, rule: Rule, world: World, device: List<Interval>): Use {
        val today = today(world)
        val spans = (-3L..1L).map { today.plusDays(it) }
            .filter { applies(rule.repeat, it) && dateOf(rule.skipDate) != it }
            .map { counting(interval, it, world.zone) }
        val used = merge(world.now, device)
        val last = used.lastOrNull()
        val stretch = used.indices.reversed().firstOrNull { it == 0 || used[it].from - used[it - 1].to >= BREAK }?.let { used[it].from } ?: world.now
        val since = maxOf(stretch, world.countFrom[rule.id] ?: Long.MIN_VALUE)
        val counted = spans.sumOf { span ->
            used.sumOf { overlap(it, maxOf(since, span.from), minOf(span.to, world.now)) }
        }
        val idle = if (last == null) Long.MAX_VALUE else world.now - last.to
        val lag = if (interval.during == During.LAPTOP) LAPTOP_LAG else 0
        // The count may be reached at the very end of a stretch
        val counting = spans.lastOrNull { it.from <= world.now && it.to > world.now - SAME_MINUTE }
        return Use(idle <= lag, interval.everyMin * MINUTE - counted, counting, spans.filter { it.to > world.now })
    }

    private fun device(interval: When.Interval, world: World) = if (interval.during == During.PHONE) world.phone else world.laptop

    /** An estimate: when the count is reached if the device stays in use. */
    private fun nextUse(interval: When.Interval, rule: Rule, world: World): Next {
        if (over(interval, rule, world)) return none("finished")
        val use = use(interval, rule, world, device(interval, world) ?: return none("no_usage_access"))
        if (!use.inUse) return none("needs_use")
        var missing = use.missing
        var end: Long? = null
        for (span in use.ahead) {
            val from = maxOf(span.from, world.now)
            // Later today, or straight on from the stretch before. Beyond that, it isn't an estimate any more
            if (if (end == null) localDate(from, world.zone) != today(world) else from != end) break
            if (missing <= span.to - from) {
                return Next(maxOf(from + missing, world.now + SECOND), span.date)
            }
            missing -= span.to - from
            end = span.to
        }
        return none("needs_use")
    }

    private fun decideInterval(interval: When.Interval, rule: Rule, date: LocalDate, world: World): Decision {
        if (interval.during == During.ALWAYS) {
            val tick = tickAfter(interval, rule, world.now - LATE - 1, world.zone)
            return when {
                tick == null -> Decision.Silent(date, if (dateOf(rule.skipDate) == date) "skipped" else "off")
                tick.at!! <= world.now + SAME_MINUTE -> Decision.Fire(tick.date!!)
                else -> Decision.Later(tick.at, tick.date!!)
            }
        }
        if (dateOf(rule.skipDate) == date && date == today(world)) return Decision.Silent(date, "skipped")
        val use = use(interval, rule, world, device(interval, world) ?: return Decision.Silent(date, "needs_use"))
        if (use.inUse && use.counting != null && use.missing <= SAME_MINUTE) return Decision.Fire(use.counting.date)
        val next = nextUse(interval, rule, world)
        return if (next.at != null) Decision.Later(next.at, next.date!!) else Decision.Silent(date, "needs_use")
    }
}
