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
    /** Unlocks, first unlock and last lock belong to the evening before until then. */
    private val EARLY = LocalTime.of(4, 0)

    /** Unlock to lock. Closes intervals at shutdown, and at screen off when no lock event follows. */
    fun activity(events: List<UsageEvent>, now: Long): List<Interval> = stays(ordered(events, now), now).map { Interval(it.from, it.to) }

    /**
     * Facts for [date] (docs/PROTOCOL.md, Day facts). [events] should reach from a day before to 04:00 the day after.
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

        // 04:00 to 04:00
        val morning = instantOf(date, EARLY, zone)
        val night = instantOf(date.plusDays(1), EARLY, zone)
        val stays = stays(known, now)
        val unlocks = stays.filter { it.unlocked && it.from in morning until night }.map { it.from }
        val firstUnlock = unlocks.firstOrNull()
        val unlockedNow = now < night && stays.lastOrNull()?.open == true

        return DayFacts(
            final = now >= night,
            screenMs = today.sumOf { it.to - it.from },
            hoursMs = hours(today, zone),
            unlocks = unlocks.size,
            firstUnlock = firstUnlock,
            lastLock = if (unlockedNow) null else stays.lastOrNull { !it.open && it.to in morning until night }?.to,
            first30MinMs = if (firstUnlock == null) 0 else uses.list.sumOf { overlap(Interval(it.from, it.to), firstUnlock, firstUnlock + 30 * MINUTE) },
            apps = apps,
            sessions = sessions(today, small),
        )
    }

    private fun ordered(events: List<UsageEvent>, now: Long) = events.filter { it.at <= now }.sortedBy { it.at }

    // Unlocked

    /** [unlocked] is false when the phone was already unlocked at the first event. An [open] one ends at now for want of a better end. */
    private class Stay(val from: Long, val to: Long, val unlocked: Boolean, val open: Boolean = false)

    private fun stays(events: List<UsageEvent>, now: Long): List<Stay> {
        val stays = ArrayList<Stay>()
        var since: Long? = null
        /** Whether anything so far said if the phone is locked. */
        var known = false
        var screenOn = true
        /** When the screen went off. Only the end if no lock follows, and nothing is used before. */
        var off: Long? = null
        var previous = 0L

        fun close(at: Long) {
            since?.let { stays += Stay(it, at, unlocked = true) }
            since = null
            off = null
        }
        for (event in events) {
            val at = event.at
            when (event.type) {
                UsageEvent.Type.UNLOCK -> {
                    // A second unlock without a lock in between: the lock event got lost
                    off?.let(::close)
                    if (since == null) since = at
                    known = true
                    screenOn = true
                }
                UsageEvent.Type.LOCK -> {
                    if (!known && at > events.first().at) stays += Stay(events.first().at, at, unlocked = false)
                    close(at)
                    known = true
                }
                UsageEvent.Type.SCREEN_OFF -> {
                    if (since != null && off == null) off = at
                    screenOn = false
                }
                UsageEvent.Type.SCREEN_ON -> screenOn = true
                UsageEvent.Type.APP_FRONT -> if (screenOn) off = null
                UsageEvent.Type.APP_BACK -> {}
                UsageEvent.Type.SHUTDOWN -> {
                    close(off ?: at)
                    known = true
                }
                UsageEvent.Type.STARTUP -> {
                    // Without a shutdown event the power was lost, some time after the event before
                    close(off ?: previous)
                    known = true
                    screenOn = true
                }
            }
            previous = at
        }
        val open = since
        if (open != null) {
            val end = off
            stays += if (end != null) Stay(open, end, unlocked = true) else Stay(open, now, unlocked = true, open = true)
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
                        front = pkg?.takeIf { it !in ignored }
                        if (pkg != last && front != null) opens += front!! to at
                        last = pkg
                        if (screenOn) since = at
                    }
                    UsageEvent.Type.APP_BACK -> if (event.pkg == front) {
                        count(at)
                        front = null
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
                val change = zone.rules.nextTransition(local.toInstant())?.instant?.toEpochMilli() ?: Long.MAX_VALUE
                val end = minOf(use.to, hourEnd, change)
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
