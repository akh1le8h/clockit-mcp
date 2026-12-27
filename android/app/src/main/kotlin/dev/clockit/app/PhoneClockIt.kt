package dev.clockit.app

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import dev.clockit.app.data.Corrections
import dev.clockit.app.data.Store
import dev.clockit.app.net.Sync
import dev.clockit.app.net.Work
import dev.clockit.app.phone.DayKeeper
import dev.clockit.app.phone.PhoneCalendar
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Interval
import dev.clockit.core.Limits
import dev.clockit.core.Repeat
import dev.clockit.core.Routine
import dev.clockit.core.Settings
import dev.clockit.core.Wire
import dev.clockit.ui.ClockIt
import dev.clockit.ui.Connection
import dev.clockit.ui.Look
import dev.clockit.ui.PairResult
import dev.clockit.ui.Permission
import dev.clockit.ui.RoutineDay
import dev.clockit.ui.RuleRow
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

/** What an activity does for us, because only an activity can. */
interface Screen {
    fun askPermission(permission: Permission)
    /** Keep the rules after unpairing? */
    suspend fun askToKeepRules(): Boolean
}

/** The screens' view of the phone. */
class PhoneClockIt(private val context: Context, private val graph: Graph) : ClockIt {
    private val scope = graph.scope
    private val store = graph.store
    private val device = graph.device
    private val watched = SharingStarted.WhileSubscribed(5_000)

    /** The activity in front, if any. */
    @Volatile var screen: Screen? = null

    override val now: StateFlow<Long> = flow {
        while (true) {
            val now = device.now()
            emit(now)
            delay(60_000 - now % 60_000)
        }
    }.stateIn(scope, watched, device.now())

    override val look: StateFlow<Look> = graph.prefs.look.stateIn(scope, SharingStarted.Eagerly, Look())

    override val welcomed: StateFlow<Boolean> = graph.prefs.welcomed.stateIn(scope, SharingStarted.Eagerly, false)

    override val appCategories: StateFlow<Map<String, Category>> = graph.choices.flow.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override val limits: StateFlow<Limits> = graph.prefs.limits.stateIn(scope, SharingStarted.Eagerly, Limits())

    override val connection: StateFlow<Connection> = combine(graph.prefs.link, graph.connector.connected) { link, connected ->
        Connection(
            state = when {
                link.server == null -> Connection.State.NOT_PAIRED
                link.rejected -> Connection.State.REJECTED
                connected -> Connection.State.CONNECTED
                else -> Connection.State.OFFLINE
            },
            server = link.server,
            lastSync = link.lastSync,
            agentConnected = link.status.agentConnected,
            agentLastSeen = link.status.agentLastSeen,
            laptops = link.status.laptops.map { Connection.Laptop(it.name, it.lastSeen) },
        )
    }.stateIn(scope, SharingStarted.Eagerly, Connection())

    /** Suspends until the stored pairing has been read, so that the app doesn't open on the wrong screen. */
    suspend fun ready() {
        val paired = graph.prefs.link.first().server != null
        connection.first { (it.server != null) == paired }
        val past = graph.prefs.welcomed.first()
        welcomed.first { it || !past }
        look.first()
    }

    override val rules: StateFlow<List<RuleRow>> = combine(store.rulesFlow, store.dao.armedFlow()) { rules, armed ->
        val times = armed.associateBy { it.ruleId }
        rules.map { rule ->
            val row = times[rule.id]
            // A one-time rule that is over turns itself off. The server does that when it hears of it, the owner sees it now.
            val shown = if (row?.note == "finished" && rule.repeat is Repeat.Once) rule.copy(enabled = false) else rule
            RuleRow(shown, row?.at, row?.date?.let(LocalDate::parse), row?.note)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override fun rule(id: String): Flow<RuleRow?> = rules.map { rows -> rows.find { it.rule.id == id } }

    override val asleepSince: StateFlow<Long?> = graph.scheduler.asleepSince

    override val permissions: StateFlow<Map<Permission, Boolean>> = graph.permissions.state

    override val calendar: StateFlow<List<CalendarEvent>?> =
        combine(graph.history.dao().eventsFlow(0, Long.MAX_VALUE), permissions, now) { records, allowed, now ->
            if (allowed[Permission.CALENDAR] != true) null
            else records.mapNotNull(PhoneCalendar::stored).filter { it.end > now }.sortedBy { it.start }
        }.stateIn(scope, watched, null)

    override val settings: StateFlow<Settings> = store.settingsFlow.stateIn(scope, SharingStarted.Eagerly, Settings())

    override fun days(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, DayFacts>> =
        graph.history.dao().daysFlow(from.toString(), to.toString()).map { records ->
            records.mapNotNull { record -> DayKeeper.read(record)?.let { LocalDate.parse(record.date) to it } }.toMap()
        }

    override fun routines(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, Routine>> =
        combine(graph.history.dao().routinesFlow(from.toString(), to.toString()), corrections()) { records, corrections ->
            records.mapNotNull { record ->
                Sync.routine(record)?.let { LocalDate.parse(record.date) to Corrections.lay(it, corrections[record.date].orEmpty()) }
            }.toMap()
        }

    override fun routine(date: LocalDate): Flow<RoutineDay> {
        val from = start(date)
        val to = start(date.plusDays(1))
        val laptop = flow { emit(store.laptopUse().filter { it.to > from && it.from < to }.map { Interval(maxOf(it.from, from), minOf(it.to, to)) }) }
        return combine(routines(date, date), days(date, date), laptop, graph.history.dao().eventsFlow(0, to)) { routines, days, use, events ->
            RoutineDay(date, routines[date], days[date], use, PhoneCalendar.onDay(events.mapNotNull(PhoneCalendar::stored), from, to))
        }
    }

    private fun start(date: LocalDate) = date.atStartOfDay(device.zone()).toInstant().toEpochMilli()

    /** The owner's corrections that the server hasn't confirmed, by date. */
    private fun corrections(): Flow<Map<String, List<Routine.Correction>>> = store.dao.opsFlow().map { ops ->
        ops.mapNotNull(store::op).filter { it.op == "routine.correct" }.mapNotNull { op ->
            try {
                val date = op.data["date"].toString().trim('"')
                date to Wire.json.decodeFromJsonElement<Routine.Correction>(op.data)
            } catch (_: Exception) {
                null
            }
        }.groupBy({ it.first }, { it.second })
    }

    // Changes. They count at once here, and reach the server when they can.

    private suspend fun change(op: String, data: JsonObject) = finish {
        store.queueOp(op, data)
        attempt("Setting the alarms after a change") { graph.scheduler.rearm() }
        Unit
    }

    /** Goes through with [work] even when the screen that asked for it closes. */
    private suspend fun <T> finish(work: suspend () -> T): T = scope.async { work() }.await()

    override suspend fun createRule(prompt: String, repeat: Repeat): String {
        val id = Store.newId("r_")
        change("rule.create", buildJsonObject { put("id", id); put("prompt", prompt.trim()); put("repeat", Wire.repeatToJson(repeat)) })
        return id
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) =
        change("rule.enable", buildJsonObject { put("id", id); put("enabled", enabled) })

    override suspend fun setRepeat(id: String, repeat: Repeat) =
        change("rule.repeat", buildJsonObject { put("id", id); put("repeat", Wire.repeatToJson(repeat)) })

    override suspend fun setSkipNext(id: String, skip: Boolean) {
        val date = if (skip) (store.dao.armed(id)?.date ?: return) else null
        change("rule.skip", buildJsonObject { put("id", id); put("skip_date", date) })
    }

    override suspend fun deleteRule(id: String) = change("rule.delete", buildJsonObject { put("id", id) })

    /** Only what changed goes to the server, so that it doesn't undo what the agent changed in the meantime. */
    override suspend fun setSettings(settings: Settings) {
        val before = Wire.json.encodeToJsonElement(Settings.serializer(), store.settings()).jsonObject
        val after = Wire.json.encodeToJsonElement(Settings.serializer(), settings).jsonObject
        val changed = after.filter { (name, value) -> before[name] != value }
        if (changed.isNotEmpty()) change("settings.set", JsonObject(changed))
    }

    override suspend fun setLook(look: Look) = graph.prefs.setLook(look)
    override suspend fun setWelcomed() = graph.prefs.setWelcomed()

    override suspend fun setAppCategory(pkg: String, name: String, category: Category?) = finish {
        graph.choices.set(pkg, name, category)
        graph.scheduler.changed()
    }

    override suspend fun setAppLimit(pkg: String, minutes: Int?) =
        limit { it.copy(apps = if (minutes == null) it.apps - pkg else it.apps + (pkg to minutes)) }

    override suspend fun setDayLimit(minutes: Int?) = limit { it.copy(day = minutes) }

    private suspend fun limit(change: (Limits) -> Limits) = finish {
        graph.prefs.setLimits(change)
        graph.watchLimits()
    }

    override suspend fun correctRoutine(date: LocalDate, from: Long, to: Long, title: String, category: Category) {
        val correction = Routine.Correction(Store.newId("c_"), from, to, title.trim(), category, device.now())
        val fields = Wire.json.encodeToJsonElement(Routine.Correction.serializer(), correction).jsonObject
        store.queueOp("routine.correct", buildJsonObject {
            put("date", date.toString())
            fields.forEach { (name, value) -> put(name, value) }
        })
        graph.scheduler.changed()
    }

    private val refreshing = Mutex()

    override suspend fun refresh() = refreshing.withLock {
        graph.permissions.refresh()
        attempt("Reading the calendar") { graph.readCalendar() }
        graph.upkeep()
        attempt("Planning the work") { Work.schedule(context) }
        attempt("Connecting") { graph.connect() }
        graph.connector.poke()
    }

    // Pairing

    private val pairing = Mutex()

    override suspend fun pair(address: String, secretOrCode: String): PairResult = finish { pairing.withLock { swapServer(address, secretOrCode) } }

    private suspend fun swapServer(address: String, secretOrCode: String): PairResult =
        try {
            val outcome = graph.pairing.pair(address, secretOrCode)
            val account = outcome.account ?: return outcome.result
            graph.connector.stop()
            val before = graph.prefs.link.first().server
            // Rules, reports and changes that belong to another server are nothing to this one.
            if (before != null && before != account.server) forgetServer(keepRules = false)
            graph.prefs.pair(account)
            store.setPaired()
            // A new server knows nothing yet. Days from before the pairing count as well.
            if (before != account.server) store.transaction { graph.history.dao().finalDays().forEach { store.queueDay(it) } }
            attempt("Reading the calendar") { graph.readCalendar() }
            graph.connect()
            graph.connector.start()
            PairResult.OK
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Pairing failed", e)
            PairResult.UNREACHABLE
        }

    override suspend fun unpair() {
        // Without anybody to ask, nothing that may still have to ring is thrown away.
        val keep = if (store.rules().isEmpty()) false else screen?.askToKeepRules() ?: true
        finish {
            graph.disconnect()
            graph.prefs.unpair()
            forgetServer(keep)
            graph.scheduler.rearm()
        }
    }

    private suspend fun forgetServer(keepRules: Boolean) {
        store.forgetServer(keepRules)
        graph.history.dao().clearRoutines()
    }

    // The way out of the app

    override fun ask(permission: Permission) {
        screen?.askPermission(permission) ?: Log.w("Nobody to ask for a permission")
    }

    override fun openCalendarEvent(event: CalendarEvent) {
        val id = event.id.substringBefore('_').toLongOrNull() ?: return
        open(
            Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end),
        )
    }

    override fun openUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme == "https" || uri.scheme == "http") open(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    private fun open(intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w("No app can open this", e)
        }
    }
}
