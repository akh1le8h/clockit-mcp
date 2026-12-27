package dev.clockit.app.limit

import dev.clockit.core.Cover
import dev.clockit.core.Days
import dev.clockit.core.Limiting
import dev.clockit.core.Limits
import dev.clockit.core.UsageEvent
import java.time.ZoneId

/** What the sound of the phone says about calls. */
enum class Call { NONE, RINGING, ON }

/** Says what has to be covered right now. It keeps the events of the limit day and reads only what is new. */
class Watcher(
    private val events: (from: Long, to: Long) -> List<UsageEvent>?,
    private val now: () -> Long,
    private val zone: () -> ZoneId,
    private val ignored: () -> Set<String>,
    /** The phone and the clock. */
    private val free: () -> Set<String>,
) {
    private val kept = ArrayList<UsageEvent>()
    private var day = Long.MIN_VALUE
    private var read = 0L
    /** The app a call is held in. */
    private var talking: String? = null
    /** The last look without a call, the app that was covered then, and when the call was first held. */
    private var quiet = 0L
    private var covered: String? = null
    private var held: Long? = null

    fun look(limits: Limits, freeUntil: Long, call: Call): Cover? {
        val time = now()
        val start = Limiting.dayStart(time, zone())
        if (start != day) {
            kept.clear()
            day = start
            read = start - BEFORE
        }
        // Android may note an event a little after it happened
        val since = maxOf(start - BEFORE, read - LATE)
        val fresh = events(since, time + 1) ?: return null
        kept.removeAll { it.at >= since }
        kept.addAll(fresh)
        read = time
        val running = Days.running(kept, start, time, ignored())
        val front = running.front
        val cover = Limiting.cover(limits, front, running.ms, free(), freeUntil, time)
        if (call == Call.NONE) {
            talking = null
            held = null
            quiet = time
            covered = front.takeIf { cover != null }
            return cover
        }
        if (call == Call.ON) {
            val since = held ?: time.also { held = it }
            // A call is held in the app that shows as it is answered. One that lay under the cover only counts if it has
            // come up since, so that answering a call doesn't open whatever was covered.
            val answering = time - since <= ANSWERING
            if (talking == null && answering && front != null && (front != covered || running.since > quiet)) talking = front
        }
        return cover.takeUnless { call == Call.RINGING || front != null && front == talking }
    }

    private companion object {
        /** What was in front when the day began shows in the events before. */
        const val BEFORE = 6 * 3_600_000L
        const val LATE = 10_000L
        /** How long after a call is answered its screen may take to show. */
        const val ANSWERING = 5_000L
    }
}
