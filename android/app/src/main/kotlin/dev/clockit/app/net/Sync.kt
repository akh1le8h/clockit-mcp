package dev.clockit.app.net

import dev.clockit.app.Device
import dev.clockit.app.Log
import dev.clockit.app.alarm.Scheduler
import dev.clockit.app.attempt
import dev.clockit.app.data.AppChoices
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.Prefs
import dev.clockit.app.data.RoutineRecord
import dev.clockit.app.data.ServerStatus
import dev.clockit.app.data.Store
import dev.clockit.app.phone.DayKeeper
import dev.clockit.app.phone.PhoneCalendar
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Routine
import dev.clockit.core.ToPhone
import dev.clockit.core.ToServer
import dev.clockit.core.Wire
import kotlinx.serialization.json.Json

/**
 * What is said to the server and what its answers do. The socket and `/api/sync` carry the same messages and both use this.
 */
class Sync(
    private val store: Store,
    private val history: HistoryDb,
    private val prefs: Prefs,
    private val scheduler: Scheduler,
    private val days: DayKeeper,
    private val choices: AppChoices,
    private val calendar: suspend () -> PhoneCalendar.Reading?,
    private val permissions: () -> Map<String, Boolean>,
    private val device: Device,
    private val appVersion: String,
    private val build: Int,
    private val onSettings: suspend () -> Unit = {},
) {
    /** What one connection has already carried. */
    class Session {
        internal val sent = HashSet<String>()
        internal var armed: ToServer.Armed? = null
        internal var todaySentAt = 0L
        /** The reading of the calendar this connection has carried. */
        internal var calendar: Long? = null
        /** What our last hello said about permissions. */
        internal var permissions: Map<String, Boolean>? = null
        /** There is more waiting than fitted into one round. It follows when this round is acknowledged. */
        var more = false
            internal set
        /** The server has answered our hello. */
        var greeted = false
            internal set
    }

    suspend fun hello(session: Session = Session()): String {
        val allowed = permissions()
        session.permissions = allowed
        return Wire.encode(ToServer.Hello(appVersion, store.revFor(build), device.zone().id, allowed))
    }

    /** What waits and hasn't been sent on this connection yet, as much as goes into one round. */
    suspend fun waiting(session: Session): List<String> = buildList {
        session.more = false
        // Another hello on the same connection, before anything that depends on it.
        if (session.permissions != null && session.permissions != permissions()) add(hello(session))
        var room = ROUND
        for (outgoing in store.dao.outbox()) {
            if (outgoing.opId in session.sent) continue
            if (room <= 0 || size >= ROUND_MESSAGES) {
                session.more = true
                break
            }
            val text = if (outgoing.kind != "day") outgoing.payload else days.day(outgoing.payload)?.let { Wire.encode(ToServer.Day(outgoing.payload, it)) }
            if (text == null) store.dao.deleteOutgoing(outgoing.opId) else add(text)
            room -= text?.length ?: 0
            session.sent += outgoing.opId
        }
        prefs.calendarWaits()?.takeIf { it != session.calendar }?.let { at ->
            add(calendarMessage(at))
            session.calendar = at
        }
        val now = device.now()
        if (now - session.todaySentAt >= TODAY_EVERY) {
            val today = device.today().toString()
            days.day(today)?.let { add(Wire.encode(ToServer.Day(today, it))) }
            session.todaySentAt = now
        }
        val armed = scheduler.armedMessage()
        if (armed != session.armed) {
            add(Wire.encode(armed))
            session.armed = armed
        }
    }

    private suspend fun calendarMessage(at: Long): String {
        val today = java.time.Instant.ofEpochMilli(at).atZone(device.zone()).toLocalDate()
        val events = history.dao().events().mapNotNull(PhoneCalendar::stored)
        return calendarMessage(PhoneCalendar.Reading.of(at, today, events))
    }

    private fun calendarMessage(reading: PhoneCalendar.Reading): String =
        Wire.encode(ToServer.Calendar(reading.at, reading.from, reading.to, reading.events.takeLast(MOST_EVENTS).map(::shortened)))

    private fun shortened(event: CalendarEvent) = event.copy(title = event.title.take(200), calendar = event.calendar?.take(100))

    /** Works through what the server sent, sets the alarms once at the end, and gives back direct answers. */
    suspend fun receive(messages: List<ToPhone>, session: Session): List<String> {
        val replies = ArrayList<String>()
        val arrived = HashSet<String>()
        var rearm = false
        for (message in messages) {
            attempt("A message from the server") {
                when (message) {
                    is ToPhone.Welcome -> session.greeted = true
                    is ToPhone.Rules -> {
                        arrived += store.replaceRules(message.rev, message.rules, build)
                        rearm = true
                    }
                    is ToPhone.SettingsChanged -> {
                        store.putSettings(message.settings)
                        rearm = true
                        onSettings()
                    }
                    is ToPhone.Status -> prefs.setStatus(
                        ServerStatus(message.agentConnected, message.agentLastSeen, message.laptops.map { ServerStatus.Laptop(it.name, it.lastSeen) }),
                    )
                    is ToPhone.Laptop -> {
                        store.putLaptopUse(message.intervals)
                        rearm = true
                    }
                    is ToPhone.RoutineChanged -> routine(message.date, message.routine)
                    is ToPhone.Apps -> choices.received(message.categories)
                    is ToPhone.Ack -> {
                        if (!message.ok) choices.refused(store.dao.outgoing(message.opId)?.let(store::op), message.error)
                        store.acknowledged(message.opId)
                        if (!message.ok) {
                            Log.w("The server refused a message: ${message.error}")
                            rearm = true
                        }
                    }
                    is ToPhone.Request -> answer(message)?.let(replies::add)
                    is ToPhone.Failed -> Log.w("The server reports: ${message.error}")
                    ToPhone.Ignored -> Unit
                }
            }
        }
        if (rearm) attempt("Setting the alarms after a change") { scheduler.rearm(arrived) }
        if (session.greeted && messages.isNotEmpty()) heard(session)
        return replies
    }

    /** A sign of life from the server. What was sent before it has arrived. */
    suspend fun heard(session: Session) {
        prefs.synced(device.now())
        if (session.calendar != null && prefs.calendarWaits() == session.calendar) prefs.setCalendarWaits(null)
    }

    private suspend fun routine(date: String, routine: Routine?) {
        if (routine == null) history.dao().deleteRoutine(date)
        else history.dao().putRoutine(RoutineRecord(date, JSON.encodeToString(Routine.serializer(), routine)))
    }

    private suspend fun answer(request: ToPhone.Request): String? = when (request.what) {
        "calendar" -> calendar()?.let {
            prefs.setCalendarWaits(null)
            scheduler.rearm()
            calendarMessage(it)
        }
        "day" -> {
            days.collect()
            val date = request.date ?: device.today().toString()
            days.day(date)?.let { Wire.encode(ToServer.Day(date, it)) }
        }
        else -> null
    }

    companion object {
        /** Characters. The server takes at most 1 MB at once. After a long time offline there can be more. */
        private const val ROUND = 250_000
        /** The server takes no more. */
        private const val MOST_EVENTS = 1000
        /** The server takes at most 1000 messages at once. */
        private const val ROUND_MESSAGES = 900
        private const val TODAY_EVERY = 15 * 60_000L
        internal val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun routine(record: RoutineRecord): Routine? = try {
            JSON.decodeFromString(Routine.serializer(), record.json)
        } catch (e: Exception) {
            Log.e("A stored routine can't be read", e)
            null
        }
    }
}
