package dev.clockit.app.alarm

import dev.clockit.app.Device
import dev.clockit.app.Log
import dev.clockit.app.attempt
import dev.clockit.app.data.Armed
import dev.clockit.app.data.CountFrom
import dev.clockit.app.data.Done
import dev.clockit.app.data.Nag
import dev.clockit.app.data.Ring
import dev.clockit.app.data.Store
import dev.clockit.core.Decision
import dev.clockit.core.During
import dev.clockit.core.Engine
import dev.clockit.core.How
import dev.clockit.core.Interval
import dev.clockit.core.Next
import dev.clockit.core.Repeat
import dev.clockit.core.Rule
import dev.clockit.core.RuleStatus
import dev.clockit.core.ToServer
import dev.clockit.core.Until
import dev.clockit.core.When
import dev.clockit.core.World
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.LocalTime

/** Where the scheduler gets fresh facts from. */
interface Sources {
    /** Unlock to lock, for the last two days up to [now]. Null without usage access. */
    suspend fun phoneUse(now: Long): List<Interval>?
    /** Whether the phone was locked at some time after [since], even if it's unlocked again. Null when that isn't known. */
    suspend fun lockedSince(since: Long, now: Long): Boolean?
    /** Asks the server for the laptop's activity. May fail or take long, the scheduler stops waiting after 5 seconds. */
    suspend fun refreshLaptop()
    suspend fun refreshCalendar()
}

/**
 * Sets the system's alarms and decides what happens when they go off.
 *
 * One idea keeps this safe: an occurrence stays in `armed` until it has been dealt with. Whatever happens in between
 * (the process dies, the phone reboots, the time changes), [rearm] sets its system alarm again, and a time in the past
 * goes off at once. And if anything throws while an alarm is being dealt with, it rings.
 */
class Scheduler(
    private val store: Store,
    private val device: Device,
    private val alarms: Alarms,
    private val ringer: Ringer,
    private val notices: Notices,
    private val sources: Sources,
    private val scope: CoroutineScope,
    private val brain: Brain = CoreBrain,
    private val patience: Long = 12_000,
) {
    private val dao = store.dao
    private val lock = Mutex()

    /** Rules whose alarm is being dealt with right now. */
    private val busy = HashSet<String>()
    /** Rings the owner has just answered, while the database doesn't know yet. */
    private val answered = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()
    /** What the system alarms are set to, so that they aren't set again for nothing. */
    private val set = HashMap<Slot, Pair<Long, Payload?>>()

    private val _asleepSince = MutableStateFlow<Long?>(null)
    val asleepSince: StateFlow<Long?> = _asleepSince

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Something may have to be told to the server. */
    val changes: SharedFlow<Unit> = _changes
    fun changed() { _changes.tryEmit(Unit) }

    // Working out the times

    /** [arrived] are rules the server has just sent. If one of them is already over, the owner hears about it. */
    suspend fun rearm(arrived: Set<String> = emptySet()) {
        lock.withLock { rearmLocked(arrived) }
        changed()
    }

    private suspend fun rearmLocked(arrived: Set<String> = emptySet()) {
        val now = device.now()
        dao.pruneDone(device.today().minusDays(14).toString())
        val world = world(now)
        _asleepSince.value = attempt("Sleep start") { world.phone?.let { brain.asleepSince(now, it, world.laptop) } }
        val before = dao.armed().associateBy { it.ruleId }
        val rows = world.rules.map { rule -> row(rule, before[rule.id], world, rule.id in arrived) }
        store.transaction {
            dao.clearArmed()
            dao.putArmed(rows)
        }

        val wanted = HashMap<Slot, Pair<Long, Payload?>>()
        val rules = world.rules.associateBy { it.id }
        for (row in rows) {
            val rule = rules.getValue(row.ruleId)
            if (row.at != null && row.date != null && rule.how !is How.Mute && row.ruleId !in busy) {
                wanted[Slot.Rule(row.ruleId)] = row.at to Payload.of(rule, row.date)
            }
        }
        rows.mapNotNull { it.checkAt }.minOrNull()?.let { wanted[Slot.Check] = it to null }
        // Whatever goes wrong with these, the alarms above are noted as set, so they have to be.
        attempt("Chores") {
            for ((name, at) in Chores.times(now, device.zone(), store.settings())) wanted[Slot.Chore(name)] = at to null
        } ?: keep(wanted) { it is Slot.Chore }
        attempt("Repeating reminders") { nags(rules, wanted) } ?: keep(wanted) { it is Slot.Nag }
        attempt("Ringing and snoozed alarms") { rings(now, rules, wanted) } ?: keep(wanted) { it is Slot.Snooze }
        apply(now, wanted)
    }

    /** Leaves system alarms as they are. */
    private fun keep(wanted: MutableMap<Slot, Pair<Long, Payload?>>, which: (Slot) -> Boolean) {
        for ((slot, value) in set) if (which(slot) && value.first > 0) wanted.putIfAbsent(slot, value)
    }

    private suspend fun row(rule: Rule, before: Armed?, world: World, arrived: Boolean): Armed {
        val now = world.now
        val on = rule.enabled && rule.status == RuleStatus.ACTIVE
        // Went off, or should have, and hasn't been dealt with yet. Quiet times don't go off.
        if (on && rule.how !is How.Mute && before?.at != null && (before.at <= now || rule.id in busy)) return before.copy(version = rule.version)

        if (rule.`when` is When.Interval) {
            if (!on) dao.deleteCount(rule.id) else if (rule.id !in world.countFrom) dao.putCount(CountFrom(rule.id, now))
        }
        return try {
            val next = brain.next(rule, world)
            if (on) passed(rule, before, next, world)?.let { time ->
                if (now - time <= LATE) return before!!.copy(at = time)
                tellMissed(rule, before!!.date!!, time)
            }
            if (on && arrived && next.note == FINISHED) tellIfTooLate(rule, world)
            forgetSkip(rule)
            // Never in a circle: something that would go off now, although it has just been dealt with, waits a minute.
            val at = next.at?.let { if (it <= now) now + 60_000 else it }
            val note = next.note ?: NO_EXACT.takeIf { at != null && rule.how !is How.Mute && !alarms.exactAllowed() }
            Armed(rule.id, rule.version, at, next.date?.toString(), note, if (at == null) check(rule, next, world) else null)
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            broken(rule, before, now, e)
        }
    }

    /**
     * A change of time zone can carry the phone past an alarm that was still ahead. This is the time it had here. It isn't
     * noted as done, because the zone may jump back, and then the alarm is ahead again.
     */
    private fun passed(rule: Rule, before: Armed?, next: Next, world: World): Long? {
        val date = before?.takeIf { it.at != null && it.version == rule.version }?.date?.let(LocalDate::parse) ?: return null
        val open = date != next.date && rule.skipDate != date.toString() && date !in world.done[rule.id].orEmpty() && Engine.applies(rule.repeat, date)
        return if (open) brain.time(rule, date, world)?.takeIf { it <= world.now } else null
    }

    private suspend fun tellMissed(rule: Rule, date: String, at: Long) {
        store.queueFired(rule.id, at, date, "missed")
        notices.missed(rule.title, at)
    }

    private fun broken(rule: Rule, before: Armed?, now: Long, error: Throwable): Armed {
        Log.e("Can't work out when a rule fires", error)
        return before?.takeIf { it.at != null && it.at > now }?.copy(version = rule.version)
            ?: Armed(rule.id, rule.version, null, null, null, now + 15 * 60_000)
    }

    /** The server has just sent a one-time rule whose time is already over. The phone never had a chance to ring. */
    private suspend fun tellIfTooLate(rule: Rule, world: World) {
        val date = (rule.repeat as? Repeat.Once)?.date?.let(LocalDate::parse) ?: return
        val time = rule.`when` as? When.Time ?: return
        if (rule.skipDate == date.toString() || date in world.done[rule.id].orEmpty()) return
        val at = date.atTime(LocalTime.parse(time.at)).atZone(world.zone).toInstant().toEpochMilli()
        if (at > world.now) return
        dao.putDone(listOf(Done(rule.id, date.toString())))
        store.queueFired(rule.id, at, date.toString(), "missed", "too_late")
        if (store.settings().syncProblems) notices.tooLate(rule.title, at)
    }

    private suspend fun forgetSkip(rule: Rule) {
        val date = rule.skipDate ?: return
        if (LocalDate.parse(date).isBefore(device.today())) {
            store.queueOp("rule.skip", buildJsonObject { put("id", rule.id); put("skip_date", JsonNull) })
        }
    }

    /**
     * A rule that counts phone use has no time while the phone is locked. Nothing watches the screen, so this is the
     * earliest moment at which it could be due if the phone were unlocked right now.
     */
    private fun check(rule: Rule, next: Next, world: World): Long? {
        val interval = rule.`when` as? When.Interval ?: return null
        if (next.note != NEEDS_USE || interval.during != During.PHONE || world.phone == null) return null
        val soon = world.now + 60_000
        val inUse = world.copy(now = soon, phone = world.phone.orEmpty() + Interval(world.now, soon))
        val at = brain.next(rule, inUse).at ?: (world.now + interval.everyMin * 60_000L)
        return at.coerceIn(world.now + 5 * 60_000, world.now + 6 * 3_600_000)
    }

    private suspend fun world(now: Long): World {
        val phone = if (device.storageOpen()) {
            try {
                sources.phoneUse(now).also { store.putPhoneUse(it) }
            } catch (e: Exception) {
                Log.w("Phone use can't be read, using what was last read", e)
                store.phoneUse()
            }
        } else {
            store.phoneUse()
        }
        return World(
            now = now,
            zone = device.zone(),
            rules = store.rules(),
            phone = phone,
            laptop = store.laptopUse(),
            events = store.events(),
            done = dao.done().groupBy({ it.ruleId }, { LocalDate.parse(it.date) }).mapValues { it.value.toSet() },
            countFrom = dao.counts().associate { it.ruleId to it.at },
        )
    }

    private fun apply(now: Long, wanted: Map<Slot, Pair<Long, Payload?>>) {
        for (slot in set.keys - wanted.keys) {
            alarms.cancel(slot)
            set.remove(slot)
        }
        for ((slot, value) in wanted) {
            val (at, payload) = value
            val current = set[slot]
            if (current == value) continue
            // A chore whose time has just come is on its way. Setting it to tomorrow now would lose it.
            if (slot is Slot.Chore && current != null && current.first in now - 120_000..now) continue
            if (payload?.rings == true) alarms.ring(slot, at, payload) else alarms.wake(slot, at, payload)
            set[slot] = value
        }
    }

    /** Sets everything again, for when the system has forgotten its alarms or changed its mind about them. */
    suspend fun startOver() {
        lock.withLock {
            // Also what an earlier process set and this one doesn't know about.
            for (row in dao.armed()) set.putIfAbsent(Slot.Rule(row.ruleId), 0L to null)
            set.replaceAll { _, value -> 0L to value.second }
            rearmLocked()
        }
        changed()
    }

    suspend fun choreDone(name: String) = lock.withLock { set.remove(Slot.Chore(name)); Unit }

    // Something goes off

    /** The system alarm of a rule. */
    suspend fun goOff(payload: Payload) = ringIfItFails(payload, forget = {
        val now = device.now()
        val counts = store.rules().find { it.id == payload.ruleId }?.`when` is When.Interval
        store.transaction {
            dao.deleteArmed(payload.ruleId)
            if (counts) dao.putCount(CountFrom(payload.ruleId, now)) else dao.putDone(listOf(Done(payload.ruleId, payload.date)))
            if (payload.rings) dao.putRings(listOf(ring(payload)))
            store.queueFired(payload.ruleId, now, payload.date, if (payload.rings) "rang" else "notified")
        }
    }) {
        val id = payload.ruleId
        val rule = lock.withLock {
            busy += id
            store.rules().find { it.id == id }
        }
        try {
            if (rule != null) refresh(rule)
        } finally {
            lock.withLock { busy -= id }
        }
        lock.withLock {
            set.remove(Slot.Rule(id))
            settle(id)
        }
    }

    private suspend fun refresh(rule: Rule) {
        val event = rule.`when` is When.Event
        if (event) withTimeoutOrNull(2_000) { attempt("Reading the calendar") { sources.refreshCalendar() } }
        val sleep = rule.`when` is When.Sleep ||
            event && rule.how is How.Alarm && store.rules().any { it.enabled && it.`when` is When.Sleep && it.how is How.Alarm }
        if (sleep && device.storageOpen()) withTimeoutOrNull(5_000) { attempt("Asking for laptop activity") { sources.refreshLaptop() } }
    }

    /** Deals with the occurrence a rule is armed for, if its time has come. Safe to call twice. */
    private suspend fun settle(ruleId: String) {
        val armed = dao.armed(ruleId) ?: return
        val at = armed.at ?: return
        val now = device.now()
        if (at > now + 1_000) return
        val rule = store.rules().find { it.id == ruleId }
        if (rule == null || rule.how is How.Mute) return dao.deleteArmed(ruleId)
        val date = LocalDate.parse(armed.date)
        val counts = rule.`when` is When.Interval

        if (now - at > LATE) {
            // It was set for what was known then. Since, the owner may have gone on using the phone, or the event has moved.
            val time = if (counts) null else attempt("When it should have rung") { brain.time(rule, date, world(now)) }
            if (time == null || now - time > LATE) {
                dao.deleteArmed(ruleId)
                if (counts) return
                dao.putDone(listOf(Done(ruleId, date.toString())))
                tellMissed(rule, date.toString(), time ?: at)
                return
            }
        }

        val world = world(now)
        when (val decision = brain.decide(rule, date, world, device.locked())) {
            is Decision.Later -> dao.putArmed(
                listOf(armed.copy(version = rule.version, at = decision.at.coerceAtLeast(now + 30_000), date = decision.date.toString())),
            )
            is Decision.Silent -> store.transaction {
                val day = decision.date.toString()
                dao.deleteArmed(ruleId)
                if (decision.reason !in NOTHING_HAPPENED) {
                    if (counts) dao.putCount(CountFrom(ruleId, now))
                    // An event can still turn up later that day.
                    else if (decision.reason != "no_events") dao.putDone(listOf(Done(ruleId, day)))
                    store.queueFired(ruleId, now, day, "suppressed", decision.reason)
                }
            }
            is Decision.Fire -> fire(rule, decision.date, world, counts)
        }
    }

    private suspend fun fire(rule: Rule, day: LocalDate, world: World, counts: Boolean) {
        val date = day.toString()
        val now = world.now
        val payload = Payload.of(rule, date)
        val asleep = attempt("Sleep start") { world.phone?.let { brain.asleepSince(now, it, world.laptop) } }
        // One wake per morning: when a sleep alarm rings, the event alarm of that day is done, and the other way round.
        val settled = attempt("The other wake alarm") { brain.settles(rule, day, world) }.orEmpty()
        store.transaction {
            dao.deleteArmed(rule.id)
            if (counts) dao.putCount(CountFrom(rule.id, now)) else dao.putDone((settled + rule.id).map { Done(it, date) })
            store.queueFired(rule.id, now, date, if (payload.rings) "rang" else "notified")
            if (payload.rings) dao.putRings(listOf(Ring(rule.id, date, rule.title, payload.snoozeMin, payload.stopAfterMin, false, now, asleep)))
            val how = rule.how
            if (how is How.Notify) {
                val every = how.againEveryMin
                if (every != null) {
                    val until = if (how.until == Until.PHONE_LOCKED) Nagging.PHONE_LOCKED else Nagging.DISMISSED
                    dao.putNag(Nagging.after(Nag(rule.id, date, rule.title, how.message, every, until, 0, now, null), now))
                } else {
                    dao.deleteNag(rule.id)
                }
            }
        }
        answered -= rule.id to date
        if (payload.rings) ringer.ring(loud()) else notices.remind(payload)
    }

    /** What should be ringing. An alarm the owner has just answered may still be in the database. */
    private suspend fun loud() = dao.rings().filter { !it.snoozed && it.key !in answered }

    // Repeating notifications

    private suspend fun nags(rules: Map<String, Rule>, wanted: MutableMap<Slot, Pair<Long, Payload?>>) {
        for (nag in dao.nags()) {
            val rule = rules[nag.ruleId]
            val over = rule == null || rule.how !is How.Notify || switchedOff(rule)
            if (over) endNag(nag.ruleId)
            else if (nag.nextAt != null) wanted[Slot.Nag(nag.ruleId)] = nag.nextAt to Payload.of(nag)
        }
    }

    /** A one-time rule turns itself off once it has gone off. That is no reason to end its snooze or its repetitions. */
    private fun switchedOff(rule: Rule) = !rule.enabled && rule.repeat !is Repeat.Once

    private suspend fun endNag(ruleId: String) {
        dao.deleteNag(ruleId)
        notices.clear(ruleId)
    }

    /** The time of a repeating notification to come back. */
    suspend fun nagAgain(payload: Payload) = ringIfItFails(payload, forget = {
        dao.nag(payload.ruleId)?.let { dao.putNag(Nagging.after(it, device.now())) }
    }) {
        lock.withLock {
            set.remove(Slot.Nag(payload.ruleId))
            val nag = dao.nag(payload.ruleId) ?: return@withLock
            val now = device.now()
            if (nag.nextAt == null || nag.nextAt > now + 1_000) return@withLock
            val world = world(now)
            val locked = device.locked() || attempt("Whether it was locked") { sources.lockedSince(nag.shownAt, now) } == true
            when (Nagging.step(nag, locked, brain.mutedBy(world) != null)) {
                Nagging.Step.END -> endNag(nag.ruleId)
                Nagging.Step.PASS -> dao.putNag(Nagging.after(nag, now))
                Nagging.Step.SHOW -> {
                    dao.putNag(Nagging.after(nag, now).copy(shownAt = now))
                    notices.remind(Payload.of(nag))
                }
            }
        }
    }

    /** The owner dismissed a notification. Until the phone is locked, "put the phone away" comes back all the same. */
    suspend fun notificationDismissed(payload: Payload) {
        lock.withLock {
            if (dao.nag(payload.ruleId)?.until == Nagging.DISMISSED) dao.deleteNag(payload.ruleId)
            store.queueFired(payload.ruleId, device.now(), payload.date, "dismissed")
            rearmLocked()
        }
        changed()
    }

    // Ringing, snoozing

    private suspend fun rings(now: Long, rules: Map<String, Rule>, wanted: MutableMap<Slot, Pair<Long, Payload?>>) {
        val all = dao.rings().filter { it.key !in answered }
        // Only a process that died, or a reboot, leaves a ring without a sound.
        val lost = all.filter { ring -> !ring.snoozed && ringer.ringing.none { it.key == ring.key } }
        val (over, on) = lost.partition { now >= it.at + it.stopAfterMin * 60_000L }
        over.forEach { unanswered(it) }
        if (on.isNotEmpty()) ringer.ring(all.filter { !it.snoozed && it !in over })

        // Deleting a rule or switching it off ends its snooze.
        val (gone, snoozed) = all.filter { it.snoozed }.partition { ring -> rules[ring.ruleId]?.let(::switchedOff) ?: true }
        gone.forEach { dao.deleteRing(it.ruleId, it.date) }
        snoozed.minByOrNull { it.at }?.let { wanted[Slot.Snooze] = it.at to Payload.of(it) }
        notices.snoozed(snoozed)
    }

    /** A snooze is over. */
    suspend fun snoozeOver(payload: Payload) = ringIfItFails(payload, forget = {
        dao.putRings(dao.rings().filter { it.snoozed }.map { it.copy(snoozed = false, at = device.now()) })
    }) {
        lock.withLock {
            set.remove(Slot.Snooze)
            val now = device.now()
            val due = dao.rings().filter { it.snoozed && it.at <= now + 1_000 }
            if (due.isEmpty()) {
                // The snooze couldn't be noted down, on a full phone for example. The alarm still has to come back.
                if (answered.remove(payload.ruleId to payload.date)) ringer.ring(ringer.ringing + ring(payload))
                return@withLock
            }
            val (late, ready) = due.partition { now - it.at > LATE }
            late.forEach { unanswered(it) }
            dao.putRings(ready.map { it.copy(snoozed = false, at = now) })
            answered -= ready.map { it.key }.toSet()
            if (ready.isNotEmpty()) ringer.ring(loud())
        }
    }

    private suspend fun unanswered(ring: Ring) {
        store.transaction {
            dao.deleteRing(ring.ruleId, ring.date)
            store.queueFired(ring.ruleId, ring.at, ring.date, "missed")
        }
        notices.missed(ring.title, ring.at)
    }

    suspend fun dismiss() = answer { ring ->
        dao.deleteRing(ring.ruleId, ring.date)
        store.queueFired(ring.ruleId, device.now(), ring.date, "dismissed")
    }

    /** Nobody answered within the time the alarm rings. */
    suspend fun nobodyAnswered() = answer { ring -> unanswered(ring) }

    suspend fun snooze() {
        val now = device.now()
        val until = now + (ringer.ringing.minOfOrNull { it.snoozeMin } ?: 10) * 60_000L
        // First of all the system alarm, so that it rings again even if the rest fails.
        ringer.ringing.firstOrNull()?.let { alarms.ring(Slot.Snooze, until, Payload.of(it)) }
        answer { ring ->
            // The system alarm just set may have taken the place of an earlier one, for another alarm that was snoozed before.
            set.remove(Slot.Snooze)
            dao.putRings(listOf(ring.copy(snoozed = true, at = until)))
            store.queueFired(ring.ruleId, now, ring.date, "snoozed")
        }
    }

    /** The owner doesn't want a snoozed alarm to ring again. */
    suspend fun dismissSnoozed() {
        lock.withLock {
            for (ring in dao.rings().filter { it.snoozed }) {
                dao.deleteRing(ring.ruleId, ring.date)
                store.queueFired(ring.ruleId, device.now(), ring.date, "dismissed")
            }
            rearmLocked()
        }
        changed()
    }

    /** Silence first, bookkeeping after. */
    private suspend fun answer(each: suspend (Ring) -> Unit) {
        val rings = ringer.ringing.ifEmpty { attempt("Reading what rings") { dao.rings().filter { !it.snoozed } }.orEmpty() }
        val keys = rings.map { it.key }
        answered += keys
        ringer.quiet()
        try {
            lock.withLock {
                store.transaction { rings.forEach { each(it) } }
                answered -= keys.toSet()
                rearmLocked()
            }
        } catch (e: Exception) {
            Log.e("An answered alarm can't be noted down", e)
        }
        changed()
    }

    // When things go wrong

    /** Does [work]. If that throws or hangs, rings with what [payload] says, and [forget]s the occurrence so it can't come back in a circle. */
    private suspend fun ringIfItFails(payload: Payload, forget: suspend () -> Unit, work: suspend () -> Unit) {
        val job = scope.async { work() }
        val done = try {
            withTimeoutOrNull(patience) { job.await(); true } ?: false.also { Log.e("Dealing with an alarm took too long") }
        } catch (e: Throwable) {
            Log.e("Dealing with an alarm failed", e)
            false
        }
        if (!done) {
            val ring = ring(payload)
            if (!payload.rings) notices.remind(payload)
            else if (ringer.ringing.none { it.key == ring.key }) ringer.ring(ringer.ringing + ring)
            withTimeoutOrNull(patience) { attempt("Noting down an alarm") { forget() } }
        }
        withTimeoutOrNull(patience) { attempt("Setting the alarms") { rearm() } }
    }

    private fun ring(payload: Payload) =
        Ring(payload.ruleId, payload.date, payload.title, payload.snoozeMin, payload.stopAfterMin, false, device.now())

    // For the server

    suspend fun armedMessage(): ToServer.Armed = ToServer.Armed(
        store.rev(),
        asleepSince.value,
        dao.armed().sortedBy { it.ruleId }.map {
            ToServer.Armed.Rule(it.ruleId, it.version, Next(it.at, it.date?.let(LocalDate::parse), it.note))
        },
    )

    private val Ring.key get() = ruleId to date

    companion object {
        /** Later than this, an alarm is missed instead of ringing. */
        const val LATE = 10 * 60_000L
        private val NOTHING_HAPPENED = setOf("off", "skipped", "done", "needs_use")
        private const val FINISHED = "finished"
        private const val NEEDS_USE = "needs_use"
        private const val NO_EXACT = "no_exact_alarms"
    }
}
