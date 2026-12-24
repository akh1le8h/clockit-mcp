package dev.clockit.app.alarm

import dev.clockit.app.data.Nag
import dev.clockit.app.data.Ring
import dev.clockit.core.Decision
import dev.clockit.core.Engine
import dev.clockit.core.How
import dev.clockit.core.Interval
import dev.clockit.core.Next
import dev.clockit.core.Rule
import dev.clockit.core.World
import java.time.LocalDate

/** The rule engine, so tests can put in one that says or throws what they need. */
interface Brain {
    fun next(rule: Rule, world: World): Next = Engine.next(rule, world)
    fun decide(rule: Rule, date: LocalDate, world: World, phoneLocked: Boolean): Decision = Engine.decide(rule, date, world, phoneLocked)
    fun time(rule: Rule, date: LocalDate, world: World): Long? = Engine.time(rule, date, world)
    fun settles(rule: Rule, date: LocalDate, world: World): Set<String> = Engine.settles(rule, date, world)
    fun mutedBy(world: World): Rule? = Engine.mutedBy(world)
    fun asleepSince(now: Long, phone: List<Interval>, laptop: List<Interval>): Long? = Engine.asleepSince(now, phone, laptop)
}

object CoreBrain : Brain

/**
 * Travels inside the system alarm, so that there is something to ring with even when nothing can be read any more.
 */
data class Payload(
    val ruleId: String,
    val date: String,
    val title: String,
    /** An alarm rings, anything else is a notification. */
    val rings: Boolean,
    val message: String? = null,
    val snoozeMin: Int = 10,
    val stopAfterMin: Int = 10,
) {
    companion object {
        fun of(rule: Rule, date: String): Payload = when (val how = rule.how) {
            is How.Alarm -> Payload(rule.id, date, rule.title, true, null, how.snoozeMin, how.stopAfterMin)
            is How.Notify -> Payload(rule.id, date, rule.title, false, how.message)
            else -> Payload(rule.id, date, rule.title, false)
        }

        fun of(ring: Ring) = Payload(ring.ruleId, ring.date, ring.title, true, null, ring.snoozeMin, ring.stopAfterMin)
        fun of(nag: Nag) = Payload(nag.ruleId, nag.date, nag.title, false, nag.message)
    }
}

/** What a system alarm is for. */
sealed interface Slot {
    data class Rule(val id: String) : Slot
    /** All snoozed alarms ring again together. */
    data object Snooze : Slot
    data class Nag(val id: String) : Slot
    /** Only work out the times again. */
    data object Check : Slot
    data class Chore(val name: String) : Slot
}

/** The system's alarms. */
interface Alarms {
    /** Rings on time even in Doze, and shows in the status bar and on the lock screen. */
    fun ring(slot: Slot, at: Long, payload: Payload)
    /** On time where Android allows it, without showing anywhere. */
    fun wake(slot: Slot, at: Long, payload: Payload? = null)
    fun cancel(slot: Slot)
    fun exactAllowed(): Boolean
}

/** Makes the noise. All calls may repeat. */
interface Ringer {
    val ringing: List<Ring>
    fun ring(rings: List<Ring>)
    fun quiet()
}

/** Sound and vibration. All calls may repeat. */
interface Noise {
    fun shake()
    fun play()
    /** Ends both. */
    fun stop()
}

/** Shows the notifications that rules lead to. */
interface Notices {
    fun remind(payload: Payload)
    fun clear(ruleId: String)
    fun snoozed(rings: List<Ring>)
    fun missed(title: String, at: Long)
    fun tooLate(title: String, at: Long)
}
