package dev.clockit.ui

import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Interval
import dev.clockit.core.Limits
import dev.clockit.core.Repeat
import dev.clockit.core.Routine
import dev.clockit.core.Rule
import dev.clockit.core.Settings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

/**
 * Everything the screens need from the rest of the app. `:app` implements it, the screens and their
 * tests use a fake. Data is raw here. Wording and formatting belong to the screens and to `:core`.
 */
interface ClockIt {
    /** Ticks at least once a minute, so "2 min ago" and "Tomorrow" stay right. */
    val now: StateFlow<Long>
    val look: StateFlow<Look>
    val connection: StateFlow<Connection>
    /** Whether the owner has been past the welcome page. From then on the app opens on Home, connected or not. */
    val welcomed: StateFlow<Boolean>
    val rules: StateFlow<List<RuleRow>>
    /** End of the last activity, only while the owner counts as asleep. */
    val asleepSince: StateFlow<Long?>
    /** Upcoming events, soonest first. Null without permission. */
    val calendar: StateFlow<List<CalendarEvent>?>
    val settings: StateFlow<Settings>
    val permissions: StateFlow<Map<Permission, Boolean>>
    /** What the owner says apps count as, by package. An app that isn't in it depends. */
    val appCategories: StateFlow<Map<String, Category>>
    /** How long the owner allows themself in a day. */
    val limits: StateFlow<Limits>

    fun rule(id: String): Flow<RuleRow?>
    /** Stored days between the two dates, both included. Missing days are missing. */
    fun days(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, DayFacts>>
    fun routine(date: LocalDate): Flow<RoutineDay>
    fun routines(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, Routine>>

    /** Returns the id of the new waiting rule. */
    suspend fun createRule(prompt: String, repeat: Repeat): String
    suspend fun setEnabled(id: String, enabled: Boolean)
    suspend fun setRepeat(id: String, repeat: Repeat)
    /** Skips the next occurrence, or takes that back. */
    suspend fun setSkipNext(id: String, skip: Boolean)
    suspend fun deleteRule(id: String)
    suspend fun setSettings(settings: Settings)
    suspend fun setLook(look: Look)
    suspend fun setWelcomed()
    /** Null means that it depends. */
    suspend fun setAppCategory(pkg: String, name: String, category: Category?)
    /** Null takes the limit away. */
    suspend fun setAppLimit(pkg: String, minutes: Int?)
    suspend fun setDayLimit(minutes: Int?)
    suspend fun correctRoutine(date: LocalDate, from: Long, to: Long, title: String, category: Category)
    suspend fun refresh()

    /**
     * [address] is what the owner typed or what the QR code held. Never throws.
     * For a QR code, [address] is its whole text (`clockit://pair?…`) and [secretOrCode] is empty.
     */
    suspend fun pair(address: String, secretOrCode: String): PairResult
    suspend fun unpair()

    /** Opens the system screen or dialog for a permission. */
    fun ask(permission: Permission)
    fun openCalendarEvent(event: CalendarEvent)
    fun openUrl(url: String)
}

data class RuleRow(
    val rule: Rule,
    /** The next time it fires, or for a window starts. */
    val nextAt: Long? = null,
    val nextDate: LocalDate? = null,
    /** An `armed` note from docs/PROTOCOL.md. */
    val note: String? = null,
)

data class Look(val theme: Theme = Theme.LIGHT, val accent: Accent = Accent.EMBER)
enum class Theme { LIGHT, DARK, SYSTEM }
enum class Accent { EMBER, OCEAN, IRIS, TEAL, ROSE, GRAPHITE }

data class Connection(
    val state: State = State.NOT_PAIRED,
    /** "https://clockit.example.workers.dev" */
    val server: String? = null,
    val lastSync: Long? = null,
    val agentConnected: Boolean = false,
    val agentLastSeen: Long? = null,
    val laptops: List<Laptop> = emptyList(),
) {
    /** REJECTED: the server no longer knows this phone. Alarms go on, pairing is needed. */
    enum class State { NOT_PAIRED, CONNECTED, OFFLINE, REJECTED }
    data class Laptop(val name: String, val lastSeen: Long?)
}

/**
 * What the app needs from the phone. OVERLAY is "Display over other apps". For the last two: the alarm volume isn't 0,
 * and Do Not Disturb lets alarms through.
 */
enum class Permission { NOTIFICATIONS, FULL_SCREEN, EXACT_ALARMS, USAGE, OVERLAY, CALENDAR, BATTERY, CAMERA, ALARM_VOLUME, DO_NOT_DISTURB }

/** [routine] is null until the agent has sorted the day. */
data class RoutineDay(
    val date: LocalDate,
    val routine: Routine?,
    val facts: DayFacts?,
    val laptop: List<Interval> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
)

enum class PairResult { OK, BAD_ADDRESS, NOT_HTTPS, UNREACHABLE, NOT_CLOCKIT, BAD_CODE, LOCKED, SERVER_TOO_NEW }

/** What the ringing screen shows. */
data class Ringing(
    val titles: List<String>,
    val asleepSince: Long?,
    val snoozeMin: Int,
    val stopAfterMin: Int,
)
