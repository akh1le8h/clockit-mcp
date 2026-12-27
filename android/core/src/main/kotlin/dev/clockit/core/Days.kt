package dev.clockit.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One usage event, already freed from Android types. */
data class UsageEvent(val at: Long, val type: Type, val pkg: String? = null) {
    enum class Type { APP_FRONT, APP_BACK, SCREEN_ON, SCREEN_OFF, UNLOCK, LOCK, SHUTDOWN, STARTUP }
}

object Days {
    private const val OTHER = "other"
    private const val SESSION_GAP = 5 * MINUTE
    /** Unlocks belong to the evening before until then. */
    private val EARLY = LocalTime.of(4, 0)
    /** A night is a break of this long at least, counted between the two times. */
    private const val NIGHT = 3 * HOUR
    private val EVENING = LocalTime.of(22, 0)
    private val MORNING = LocalTime.of(10, 0)
    /** Then a day is over for good, whatever the night was like. */
    private val LATEST = LocalTime.NOON

    /**
     * From unlock to the screen going off, and on again from the screen coming back on with an app in front, as long as
     * it hasn't locked. Without a lock screen, from the screen going on with an app in front to the screen going off.
     */
    fun activity(events: List<UsageEvent>, now: Long): List<Interval> = stays(ordered(events, now), now).flatMap { it.lit }

    /** Whether the phone was locked at some time after [since], even if it is unlocked again. */
    fun lockedSince(since: Long, events: List<UsageEvent>, now: Long): Boolean = stays(ordered(events, now), now).any { !it.open && it.to > since }

    /**
     * Facts for [date] (docs/PROTOCOL.md, Day facts). [events] should reach from a day before to noon the day after.
     * [ignored] are packages that don't count: ClockIt, launchers, the system UI.
     */
    fun facts(date: LocalDate, zone: ZoneId, events: List<UsageEvent>, now: Long, ignored: Set<String>, label: (String) -> String): DayFacts {
        val known = ordered(events, now)
        val uses = Uses(ignored).apply { read(known, now) }
        val from = startOf(date, zone)
        val to = startOf(date.plusDays(1), zone)
        val today = uses.list.mapNotNull { it.within(from, to) }

        val small = today.groupBy { it.pkg }.filterValues { list -> list.sumOf { it.to - it.from } < MINUTE }.keys
        val apps = today.groupBy { if (it.pkg in small) OTHER else it.pkg }.map { (pkg, list) ->
            DayFacts.AppDay(
                pkg = pkg,
                name = if (pkg == OTHER) "Other" else label(pkg),
                ms = list.sumOf { it.to - it.from },
                opens = uses.opens.count { (opened, at) -> at in from until to && if (pkg == OTHER) opened in small else opened == pkg },
                lastUsed = list.maxOf { it.to },
                hoursMs = hours(list, zone),
            )
        }.sortedWith(compareBy<DayFacts.AppDay> { it.pkg == OTHER }.thenByDescending { it.ms }.thenBy { it.pkg })

        // Unlocks go from 04:00 to 04:00. Getting up and putting the phone down go by the nights, which may run past 04:00.
        val morning = instantOf(date, EARLY, zone)
        val night = instantOf(date.plusDays(1), EARLY, zone)
        val noon = instantOf(date.plusDays(1), LATEST, zone)
        val stays = stays(known, now)
        val unlocks = stays.filter { it.counted && it.from in morning until night }.map { it.from }
        val before = night(date, zone, stays, now)
        val after = night(date.plusDays(1), zone, stays, now)
        val firstUnlock = before?.let { slept -> stays.firstOrNull { it.counted && it.from >= slept.to }?.from }?.takeIf { it < (after?.from ?: night) }
        val over = now >= noon
        val lastLock = when {
            after != null -> after.from.takeIf { it >= (firstUnlock ?: morning) }
            !over && stays.lastOrNull()?.open == true -> null
            else -> stays.lastOrNull { !it.open && it.to >= morning && it.to < if (over) night else noon }?.to
        }

        return DayFacts(
            final = over || now >= night && after != null && settled(after, date.plusDays(1), zone, stays, now),
            screenMs = today.sumOf { it.to - it.from },
            hoursMs = hours(today, zone),
            unlocks = unlocks.size,
            firstUnlock = firstUnlock,
            lastLock = lastLock,
            first30MinMs = if (firstUnlock == null) 0 else uses.list.sumOf { overlap(Interval(it.from, it.to), firstUnlock, firstUnlock + 30 * MINUTE) },
            apps = apps,
            sessions = sessions(today, small),
        )
    }

    private fun ordered(events: List<UsageEvent>, now: Long) = events.filter { it.at <= now }.sortedBy { it.at }

    /** The app in front, whether it counts or not, and how long each counted one has been in front. */
    class Running(val front: String?, val since: Long, val ms: Map<String, Long>)

    /** What is going on [now], with the time in front since [from]. */
    fun running(events: List<UsageEvent>, from: Long, now: Long, ignored: Set<String>): Running {
        val uses = Uses(ignored).apply { read(ordered(events, now), now) }
        val ms = uses.list.mapNotNull { it.within(from, now) }.groupBy { it.pkg }.mapValues { (_, list) -> list.sumOf { it.to - it.from } }
        return Running(uses.shown, uses.shownSince, ms)
    }

    // Nights

    /**
     * The night before [date]: the break from the phone that has the most of 22:00 to 10:00 in it, 3 hours of that at
     * least. One that still lasts ends at [now]. Null when the phone wasn't put down that long.
     */
    private fun night(date: LocalDate, zone: ZoneId, stays: List<Stay>, now: Long): Interval? {
        val from = instantOf(date.minusDays(1), EVENING, zone)
        val to = instantOf(date, MORNING, zone)
        return breaks(stays, now).maxByOrNull { overlap(it, from, to) }?.takeIf { overlap(it, from, to) >= NIGHT }
    }

    /** Whether no break that lasts or is still to come can be more of a night than [night], the one before [date]. */
    private fun settled(night: Interval, date: LocalDate, zone: ZoneId, stays: List<Stay>, now: Long): Boolean {
        if (night.to == now) return true
        val from = instantOf(date.minusDays(1), EVENING, zone)
        val to = instantOf(date, MORNING, zone)
        val last = stays.lastOrNull()
        val since = if (last == null || last.open) now else last.to
        return overlap(night, from, to) >= to - maxOf(since, from)
    }

    /** The times between the unlocked stretches. Before the first one the phone counts as unused, if somebody saw it begin. */
    private fun breaks(stays: List<Stay>, now: Long): List<Interval> = buildList {
        var since = if (stays.firstOrNull()?.counted == false) stays.first().to else Long.MIN_VALUE
        for (stay in stays) {
            if (stay.from > since) add(Interval(since, stay.from))
            since = maxOf(since, stay.to)
        }
        if (stays.lastOrNull()?.open != true && now > since) add(Interval(since, now))
    }

    // Unlocked

    /**
     * [counted] is false when the phone was already in use at the first event, so nobody saw it being unlocked.
     * An [open] one ends at now for want of a better end. [lit] are the parts in which the phone was used: the screen goes
     * off some time before the phone locks, and may come on again before it does.
     */
    private class Stay(val from: Long, val to: Long, val counted: Boolean, val lit: List<Interval>, val open: Boolean = false)

    /** The longest a phone waits before it locks. Dark for longer without a lock event means there is no lock screen. */
    private const val LOCK_DELAY = 30 * MINUTE
    /** An app may come to the front a moment before the screen is reported to be on. */
    private const val WAKING = 2 * SECOND

    /**
     * From unlock to lock. On a phone without a lock screen, from the screen going on, if an app comes to the front, to
     * the screen going off. The lock screen can be turned on and off in between, so this is told from the events:
     * turning it on shows as a lock without an unlock before, turning it off as a long dark time without a lock.
     */
    private fun stays(events: List<UsageEvent>, now: Long): List<Stay> {
        val stays = ArrayList<Stay>()
        var since: Long? = null
        var counted = false
        // Before the first event about the lock: an unlock means it was locked, anything else that it wasn't
        var locked = events.firstOrNull { it.type == UsageEvent.Type.UNLOCK || it.type == UsageEvent.Type.LOCK }?.type == UsageEvent.Type.UNLOCK
        var noLockScreen = !locked
        var screenOn = true
        /** When the screen went on, if nothing has begun or ended since. */
        var on: Long? = null
        /** When the screen went off. Only the end if no lock follows, and nothing is used before. */
        var off: Long? = null
        /** Since when it has been used without the screen going off, and the parts before. */
        var bright: Long? = null
        var lit = ArrayList<Interval>()
        /** The last app that came to the front in the dark. */
        var inTheDark: Long? = null
        var seenDark = false
        var previous: Long? = null

        fun open(at: Long, count: Boolean) {
            since = at
            counted = count
            bright = at
        }
        fun dim(at: Long) {
            bright?.let { lit += Interval(it, at) }
            bright = null
        }
        fun close(at: Long) {
            dim(at)
            since?.let { stays += Stay(it, at, counted, lit) }
            lit = ArrayList()
            since = null
            off = null
            on = null
        }
        /** An app is in front and the screen is on. */
        fun used(at: Long) {
            if (locked) return
            val from = on ?: at
            val dark = off
            if (since != null && dark != null) {
                if (from - dark <= LOCK_DELAY) {
                    off = null
                    bright = from
                } else {
                    noLockScreen = true
                    close(dark)
                }
            }
            if (since == null) open(from, seenDark)
        }
        for (event in events) {
            val at = event.at
            when (event.type) {
                UsageEvent.Type.UNLOCK -> {
                    // A second unlock without a lock in between: the lock event got lost
                    off?.let(::close)
                    if (since == null) open(at, count = true)
                    locked = false
                    noLockScreen = false
                    screenOn = true
                }
                UsageEvent.Type.LOCK -> {
                    close(at)
                    locked = true
                    noLockScreen = false
                }
                UsageEvent.Type.SCREEN_OFF -> {
                    if (noLockScreen) close(at) else if (since != null && off == null) {
                        dim(at)
                        off = at
                    }
                    screenOn = false
                    seenDark = true
                }
                UsageEvent.Type.SCREEN_ON -> {
                    if (!screenOn || previous == null) on = at
                    screenOn = true
                    seenDark = true
                    if (inTheDark.let { it != null && at - it <= WAKING }) used(at)
                    inTheDark = null
                }
                UsageEvent.Type.APP_FRONT -> if (screenOn) used(at) else inTheDark = at
                // Only at the very beginning does this say something new: the app was in front before
                UsageEvent.Type.APP_BACK -> if (previous == null) used(at)
                UsageEvent.Type.SHUTDOWN, UsageEvent.Type.STARTUP -> {
                    // Without a shutdown event the power was lost, some time after the event before
                    val end = if (event.type == UsageEvent.Type.SHUTDOWN) at else previous ?: at
                    val dark = off
                    if (dark != null && end - dark > LOCK_DELAY) noLockScreen = true
                    close(dark ?: end)
                    // It starts locked if there is a lock screen
                    locked = !noLockScreen
                    screenOn = true
                    seenDark = true
                }
            }
            previous = at
        }
        since?.let { from ->
            val end = off
            dim(now)
            stays += if (end != null) Stay(from, end, counted, lit) else Stay(from, now, counted, lit, open = true)
        }
        return stays
    }

    // Apps

    private class Use(val pkg: String, val from: Long, val to: Long) {
        fun within(start: Long, end: Long): Use? =
            if (from >= start && to <= end) this
            else maxOf(from, start).let { a -> minOf(to, end).let { b -> if (b > a) Use(pkg, a, b) else null } }
    }

    /** Which app was in front, while the screen was on. */
    private class Uses(private val ignored: Set<String>) {
        val list = ArrayList<Use>()
        /** Each time an app came to the front from somewhere else. Moving around inside an app isn't one. */
        val opens = ArrayList<Pair<String, Long>>()
        /** The app in front at the end, counted or not. */
        var shown: String? = null
            private set
        /** When [shown] last came to the front. */
        var shownSince = 0L
            private set
        private var front: String? = null
        private var since: Long? = null
        private var last: String? = null
        private var screenOn = true

        fun read(events: List<UsageEvent>, now: Long) {
            var previous = 0L
            for (event in events) {
                val at = event.at
                when (event.type) {
                    UsageEvent.Type.APP_FRONT -> {
                        count(at)
                        val pkg = event.pkg
                        shown = pkg
                        shownSince = at
                        front = pkg?.takeIf { it !in ignored }
                        if (pkg != last && front != null) opens += front!! to at
                        last = pkg
                        if (screenOn) since = at
                    }
                    UsageEvent.Type.APP_BACK -> {
                        if (event.pkg == shown) shown = null
                        if (event.pkg == front) {
                            count(at)
                            front = null
                        }
                    }
                    UsageEvent.Type.SCREEN_ON, UsageEvent.Type.UNLOCK -> {
                        if (!screenOn && since == null) since = at
                        screenOn = true
                    }
                    UsageEvent.Type.SCREEN_OFF -> {
                        gone(at)
                        screenOn = false
                    }
                    UsageEvent.Type.LOCK, UsageEvent.Type.SHUTDOWN -> gone(at)
                    UsageEvent.Type.STARTUP -> {
                        gone(previous)
                        screenOn = true
                    }
                }
                previous = at
            }
            count(now)
        }

        private fun count(until: Long) {
            val pkg = front
            val from = since
            if (pkg != null && from != null && until > from) list += Use(pkg, from, until)
            since = null
        }

        private fun gone(at: Long) {
            count(at)
            shown = null
            front = null
            last = null
        }
    }

    /** By the hour on the clock. When an hour happens twice, both count for it. */
    private fun hours(uses: List<Use>, zone: ZoneId): List<Long> {
        val hours = LongArray(24)
        for (use in uses) {
            var at = use.from
            while (at < use.to) {
                val local = Instant.ofEpochMilli(at).atZone(zone)
                val hourEnd = at + HOUR - (local.minute * MINUTE + local.second * SECOND + local.nano / 1_000_000)
                val end = minOf(use.to, hourEnd)
                hours[local.hour] += end - at
                at = end
            }
        }
        return hours.toList()
    }

    private fun sessions(uses: List<Use>, small: Set<String>): List<DayFacts.Session> {
        val groups = ArrayList<MutableList<Use>>()
        for (use in uses) {
            val group = groups.lastOrNull()
            if (group != null && use.from - group.last().to < SESSION_GAP) group += use else groups += mutableListOf(use)
        }
        return groups.map { group ->
            val apps = group.groupBy { if (it.pkg in small) OTHER else it.pkg }
                .map { (pkg, list) -> DayFacts.SessionApp(pkg, list.sumOf { it.to - it.from }) }
                .sortedWith(compareByDescending<DayFacts.SessionApp> { it.ms }.thenBy { it.pkg })
            DayFacts.Session(group.first().from, group.last().to, apps)
        }
    }
}
