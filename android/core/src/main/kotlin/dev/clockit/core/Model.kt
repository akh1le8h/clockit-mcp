package dev.clockit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Shapes from docs/RULES.md and docs/PROTOCOL.md. Clock times are "HH:MM", dates "YYYY-MM-DD", instants epoch milliseconds. */

@Serializable
enum class RuleStatus { @SerialName("active") ACTIVE, @SerialName("waiting") WAITING }

@Serializable
enum class Weekday {
    @SerialName("mon") MON, @SerialName("tue") TUE, @SerialName("wed") WED, @SerialName("thu") THU,
    @SerialName("fri") FRI, @SerialName("sat") SAT, @SerialName("sun") SUN,
}

@Serializable
enum class During { @SerialName("always") ALWAYS, @SerialName("phone") PHONE, @SerialName("laptop") LAPTOP }

@Serializable
enum class Until { @SerialName("phone_locked") PHONE_LOCKED, @SerialName("dismissed") DISMISSED }

@Serializable(with = WhenSerializer::class)
sealed interface When {
    @Serializable @SerialName("time")
    data class Time(val at: String) : When

    @Serializable @SerialName("sleep")
    data class Sleep(
        @SerialName("after_min") val afterMin: Int,
        @SerialName("not_before") val notBefore: String = "04:00",
        @SerialName("not_after") val notAfter: String = "12:00",
    ) : When

    @Serializable @SerialName("event")
    data class Event(
        @SerialName("before_min") val beforeMin: Int,
        @SerialName("not_before") val notBefore: String? = null,
    ) : When

    @Serializable @SerialName("interval")
    data class Interval(
        @SerialName("every_min") val everyMin: Int,
        val during: During = During.ALWAYS,
        val from: String? = null,
        val to: String? = null,
    ) : When

    @Serializable @SerialName("window")
    data class Window(val from: String, val to: String) : When

    /** A type this version doesn't know. Kept as it came, never fired. */
    data class Unknown(val raw: JsonElement) : When
}

@Serializable(with = HowSerializer::class)
sealed interface How {
    @Serializable @SerialName("alarm")
    data class Alarm(
        @SerialName("snooze_min") val snoozeMin: Int = 10,
        @SerialName("stop_after_min") val stopAfterMin: Int = 10,
    ) : How

    @Serializable @SerialName("notify")
    data class Notify(
        val message: String? = null,
        @SerialName("again_every_min") val againEveryMin: Int? = null,
        val until: Until? = null,
    ) : How

    @Serializable @SerialName("mute")
    data object Mute : How

    data class Unknown(val raw: JsonElement) : How
}

@Serializable(with = RepeatSerializer::class)
sealed interface Repeat {
    @Serializable @SerialName("once")
    data class Once(val date: String) : Repeat

    @Serializable @SerialName("daily")
    data object Daily : Repeat

    @Serializable @SerialName("weekdays")
    data object Weekdays : Repeat

    @Serializable @SerialName("days")
    data class Days(val days: List<Weekday>) : Repeat

    /** [day] is 1 to 31, or null for the last day of the month ("last" on the wire). */
    data class Monthly(val day: Int?) : Repeat

    data class Unknown(val raw: JsonElement) : Repeat
}

@Serializable(with = RuleSerializer::class)
data class Rule(
    val id: String,
    val version: Int = 0,
    val status: RuleStatus = RuleStatus.ACTIVE,
    val title: String,
    val enabled: Boolean = true,
    val `when`: When? = null,
    val how: How? = null,
    val repeat: Repeat = Repeat.Daily,
    val skipDate: String? = null,
    val prompt: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

/** A stretch of use, `from` to `to`. */
data class Interval(val from: Long, val to: Long)

@Serializable
data class CalendarEvent(
    val id: String,
    val title: String,
    val start: Long,
    val end: Long,
    @SerialName("all_day") val allDay: Boolean = false,
    val declined: Boolean = false,
    val calendar: String? = null,
)

@Serializable
data class Settings(
    /** "HH:MM", or null when the nightly check is off. */
    @SerialName("calendar_check") val calendarCheck: String? = "22:00",
    @SerialName("daily_summary") val dailySummary: Boolean = true,
    @SerialName("sync_problems") val syncProblems: Boolean = true,
    @SerialName("weekly_report") val weeklyReport: Boolean = false,
)

@Serializable
data class DayFacts(
    val final: Boolean = false,
    @SerialName("screen_ms") val screenMs: Long = 0,
    @SerialName("hours_ms") val hoursMs: List<Long> = List(24) { 0L },
    val unlocks: Int = 0,
    @SerialName("first_unlock") val firstUnlock: Long? = null,
    @SerialName("last_lock") val lastLock: Long? = null,
    @SerialName("first_30_min_ms") val first30MinMs: Long = 0,
    val apps: List<AppDay> = emptyList(),
    val sessions: List<Session> = emptyList(),
) {
    @Serializable
    data class AppDay(
        val pkg: String,
        val name: String,
        val ms: Long,
        val opens: Int = 0,
        @SerialName("last_used") val lastUsed: Long? = null,
        @SerialName("hours_ms") val hoursMs: List<Long> = List(24) { 0L },
    )

    @Serializable
    data class Session(val from: Long, val to: Long, val apps: List<SessionApp> = emptyList())

    @Serializable
    data class SessionApp(val pkg: String, val ms: Long)
}

@Serializable
enum class Category { @SerialName("productive") PRODUCTIVE, @SerialName("personal") PERSONAL, @SerialName("wasted") WASTED }

@Serializable
enum class BlockKind {
    @SerialName("phone") PHONE, @SerialName("work") WORK, @SerialName("body") BODY, @SerialName("meal") MEAL,
    @SerialName("errand") ERRAND, @SerialName("rest") REST, @SerialName("other") OTHER, @SerialName("unlogged") UNLOGGED,
}

/** Minutes per category. */
@Serializable
data class Split(val productive: Int = 0, val personal: Int = 0, val wasted: Int = 0)

@Serializable
data class Routine(
    @SerialName("sorted_at") val sortedAt: Long,
    val blocks: List<Block>,
    /** Worked out by the server. The app works out its own, see [Totals]. */
    val totals: Split = Split(),
    val corrections: List<Correction> = emptyList(),
) {
    @Serializable
    data class Block(
        val id: String,
        val from: Long,
        val to: Long,
        val title: String,
        val detail: String? = null,
        val kind: BlockKind = BlockKind.OTHER,
        val split: Split = Split(),
        val apps: List<App> = emptyList(),
        val plan: Plan? = null,
        val habit: String? = null,
        val by: By = By.AGENT,
    )

    @Serializable data class App(val name: String, val min: Int, val wasted: Int = 0)
    @Serializable data class Plan(val title: String, val result: Result)
    @Serializable enum class Result { @SerialName("done") DONE, @SerialName("moved") MOVED, @SerialName("missed") MISSED }
    @Serializable enum class By { @SerialName("agent") AGENT, @SerialName("user") USER }

    @Serializable
    data class Correction(
        val id: String,
        val from: Long,
        val to: Long,
        val title: String,
        val category: Category,
        val at: Long,
    )
}
