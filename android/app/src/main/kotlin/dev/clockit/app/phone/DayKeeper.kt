package dev.clockit.app.phone

import dev.clockit.app.Device
import dev.clockit.app.Log
import dev.clockit.app.data.DayRecord
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.Store
import dev.clockit.core.DayFacts
import dev.clockit.core.Days
import dev.clockit.core.UsageEvent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.time.LocalDate

/** Turns Android's usage events into day facts and keeps them, because Android forgets the events after some days. */
class DayKeeper(
    private val history: HistoryDb,
    private val store: Store,
    private val device: Device,
    private val events: (from: Long, to: Long) -> List<UsageEvent>?,
    private val ignored: () -> Set<String>,
    private val label: (String) -> String,
    private val facts: (LocalDate, List<UsageEvent>, Long, Set<String>, (String) -> String) -> DayFacts =
        { date, list, now, skip, name -> Days.facts(date, device.zone(), list, now, skip, name) },
) {
    private val lock = Mutex()

    /** Brings the stored days up to date. A day that is over for good is written once more and queued for the server. */
    suspend fun collect() = lock.withLock {
        val now = device.now()
        val today = device.today()
        val dao = history.dao()
        val last = dao.lastFinal()?.let(LocalDate::parse)
        val from = maxOf(last?.plusDays(1) ?: today.minusDays(REACH), today.minusDays(REACH))
        val all = events(start(from.minusDays(1)), now)
        if (all != null && all.isNotEmpty()) {
            val first = all.first().at
            val skip = ignored()
            var date = from
            while (!date.isAfter(today)) {
                // Android has forgotten the beginning of this day. Half a day would look like a quiet one.
                if (last != null || start(date) >= first || date == today) save(date, all, now, skip)
                date = date.plusDays(1)
            }
        }
        prune(today)
    }

    private suspend fun save(date: LocalDate, all: List<UsageEvent>, now: Long, skip: Set<String>) {
        // As far as the day's last lock may lie: it can be a night that ran late
        val end = date.plusDays(1).atTime(12, 0).atZone(device.zone()).toInstant().toEpochMilli()
        val list = all.filter { it.at >= start(date.minusDays(1)) && it.at < end }
        val day = facts(date, list, now, skip, label)
        history.dao().putDay(DayRecord(date.toString(), JSON.encodeToString(DayFacts.serializer(), day), day.final))
        if (day.final) store.queueDay(date.toString())
    }

    private suspend fun prune(today: LocalDate) {
        val oldest = today.minusDays(KEPT).toString()
        history.dao().pruneDays(oldest)
        history.dao().pruneRoutines(oldest)
    }

    suspend fun day(date: String): DayFacts? = history.dao().day(date)?.let(::read)

    private fun start(date: LocalDate) = date.atStartOfDay(device.zone()).toInstant().toEpochMilli()

    companion object {
        /** Android keeps events for about a week. */
        private const val REACH = 7L
        const val KEPT = 365L
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun read(record: DayRecord): DayFacts? = try {
            JSON.decodeFromString(DayFacts.serializer(), record.json)
        } catch (e: Exception) {
            Log.e("A stored day can't be read", e)
            null
        }
    }
}
