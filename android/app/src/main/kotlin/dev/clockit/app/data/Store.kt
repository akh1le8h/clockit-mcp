package dev.clockit.app.data

import androidx.room.withTransaction
import dev.clockit.app.Log
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.Interval
import dev.clockit.core.Rule
import dev.clockit.core.Settings
import dev.clockit.core.ToServer
import dev.clockit.core.When
import dev.clockit.core.Wire
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.security.SecureRandom

/** Reading and writing what [RingDb] holds. The rules are the server's last list with the owner's unsent changes on top. */
class Store(private val db: RingDb, private val now: () -> Long) {
    val dao = db.dao()

    // Rules

    suspend fun rules(): List<Rule> = lay(dao.rules(), dao.ops())
    val rulesFlow: Flow<List<Rule>> = combine(dao.rulesFlow(), dao.opsFlow(), ::lay).distinctUntilChanged()

    private fun lay(records: List<RuleRecord>, ops: List<Outgoing>): List<Rule> {
        val rules = records.mapNotNull(::read)
        val pending = ops.mapNotNull(::op).filter { it.op.startsWith("rule.") }
        return if (pending.isEmpty()) rules else Wire.applyPending(rules, pending)
    }

    private fun read(record: RuleRecord): Rule? = try {
        Wire.ruleFromJson(parse(record.json))
    } catch (e: Exception) {
        Log.e("A stored rule can't be read", e)
        null
    }

    /** -1 without a list from the server: a new server is at 0 and wouldn't send its empty one. */
    suspend fun rev(): Long = dao.meta(REV)?.toLongOrNull() ?: -1

    /** For hello. An older app may have dropped fields it didn't know, so after an update the rules are fetched anew. */
    suspend fun revFor(build: Int): Long = if (dao.meta(RULES_BY) == build.toString()) rev() else -1

    /**
     * Takes a new list from the server. Gives back the ids of the rules that are new or changed. An older list than the
     * one that is here is left out: it was on its way over HTTPS when the newer one came through the socket.
     */
    suspend fun replaceRules(rev: Long, rules: List<Rule>, build: Int = 0): Set<String> = db.withTransaction {
        if (rev < rev()) return@withTransaction emptySet()
        val before = dao.rules().mapNotNull(::read).associateBy { it.id }
        write(rules)
        dao.putMeta(Meta(REV, rev.toString()))
        dao.putMeta(Meta(RULES_BY, build.toString()))
        for (rule in rules) {
            // Moved from 07:00 to 21:00 after it rang: it rings tonight as well. A sleep or event rule wakes once a day, however often it's changed.
            val old = before[rule.id] ?: continue
            if (rule.`when` is When.Time && rule.`when` != old.`when`) dao.deleteDone(rule.id)
        }
        rules.filter { before[it.id]?.version != it.version }.map { it.id }.toSet()
    }

    private suspend fun write(rules: List<Rule>) {
        dao.clearRules()
        dao.putRules(rules.mapIndexed { i, rule -> RuleRecord(rule.id, i, Wire.ruleToJson(rule).toString()) })
    }

    // Outbox

    suspend fun queueOp(op: String, data: JsonObject): String {
        val id = newId("o_")
        dao.putOutgoing(Outgoing(opId = id, kind = "op", payload = Wire.encode(Wire.op(id, now(), op, data))))
        return id
    }

    /** What the owner has just said an app counts as, null when it depends. It takes the place of what still waits for the same app. */
    suspend fun queueAppCategory(pkg: String, name: String, category: Category?) = db.withTransaction {
        for (waiting in dao.ops()) if (op(waiting)?.takeIf { it.op == APP_CATEGORY }?.data?.get("pkg") == JsonPrimitive(pkg)) dao.deleteOutgoing(waiting.opId)
        queueOp(APP_CATEGORY, buildJsonObject { put("pkg", pkg); put("name", name); put("category", category?.name?.lowercase() ?: "depends") })
        Unit
    }

    /** The owner's choices for apps that the server hasn't confirmed. */
    suspend fun waitingAppCategories(): List<ToServer.Op> = dao.ops().mapNotNull(::op).filter { it.op == APP_CATEGORY }

    /** Whether the server has the choices of this phone, so that its list is the right one from now on. */
    suspend fun appCategoriesShared() = dao.meta(APPS_SHARED) == "yes"
    suspend fun setAppCategoriesShared(shared: Boolean) =
        if (shared) dao.putMeta(Meta(APPS_SHARED, "yes")) else dao.deleteMeta(APPS_SHARED)

    suspend fun queueFired(ruleId: String, at: Long, date: String, result: String, reason: String? = null) {
        if (!paired()) return
        val id = newId("f_")
        dao.putOutgoing(Outgoing(opId = id, kind = "fired", payload = Wire.encode(ToServer.Fired(id, ruleId, at, date, result, reason))))
    }

    suspend fun queueDay(date: String) {
        if (paired()) dao.putOutgoing(Outgoing(opId = "day:$date", kind = "day", payload = date))
    }

    /** Without a server, nobody needs reports. The owner's own changes are kept all the same. */
    suspend fun paired() = dao.meta(PAIRED) == "yes"

    /** The server counts its lists. After pairing, whichever list it has is the right one, even if it began to count anew. */
    suspend fun setPaired() {
        dao.putMeta(Meta(PAIRED, "yes"))
        dao.deleteMeta(REV)
        dao.deleteMeta(APPS_SHARED)
    }

    /**
     * The server has dealt with a message, or refused it. The list that includes a change always arrives before its
     * acknowledgement, so there is nothing to work in here. It would even be wrong: after a resend, the agent may have
     * changed the same rule since, and the old change would undo that on this phone only.
     */
    suspend fun acknowledged(opId: String) = dao.deleteOutgoing(opId)

    fun op(outgoing: Outgoing): ToServer.Op? {
        if (outgoing.kind != "op") return null
        return try {
            val json = parse(outgoing.payload)
            Wire.op(outgoing.opId, json.getValue("at").jsonPrimitive.long, json.getValue("op").jsonPrimitive.content, json.getValue("data").jsonObject)
        } catch (e: Exception) {
            Log.e("A stored change can't be read", e)
            null
        }
    }

    // Settings

    suspend fun settings(): Settings = settings(dao.meta(SETTINGS), dao.ops())
    val settingsFlow: Flow<Settings> = combine(dao.metaFlow(SETTINGS), dao.opsFlow(), ::settings).distinctUntilChanged()

    suspend fun putSettings(settings: Settings) = writeSettings(settings)

    private fun settings(stored: String?, ops: List<Outgoing>): Settings =
        ops.mapNotNull(::op).filter { it.op == "settings.set" }.fold(settings(stored)) { all, op -> merge(all, op.data) }

    private fun settings(stored: String?) = stored?.let {
        try { PLAIN.decodeFromString(Settings.serializer(), it) } catch (e: Exception) { null }
    } ?: Settings()

    private suspend fun writeSettings(settings: Settings) =
        dao.putMeta(Meta(SETTINGS, PLAIN.encodeToString(Settings.serializer(), settings)))

    private fun merge(settings: Settings, change: JsonObject): Settings {
        val whole = PLAIN.encodeToJsonElement(Settings.serializer(), settings).jsonObject
        return try { PLAIN.decodeFromJsonElement(Settings.serializer(), JsonObject(whole + change)) } catch (e: Exception) { settings }
    }

    // Activity and calendar

    /** Null means that there was no access when it was last read. */
    suspend fun phoneUse(): List<Interval>? =
        if (dao.meta(USAGE) != "yes") null else dao.activity(UseRecord.PHONE).map { Interval(it.start, it.end) }

    suspend fun putPhoneUse(use: List<Interval>?) = db.withTransaction {
        dao.putMeta(Meta(USAGE, if (use == null) "no" else "yes"))
        replaceUse(UseRecord.PHONE, use.orEmpty())
    }

    suspend fun laptopUse(): List<Interval> = dao.activity(UseRecord.LAPTOP).map { Interval(it.start, it.end) }
    suspend fun putLaptopUse(use: List<Interval>) = db.withTransaction { replaceUse(UseRecord.LAPTOP, use) }

    private suspend fun replaceUse(source: String, use: List<Interval>) {
        dao.clearActivity(source)
        dao.putActivity(use.map { UseRecord(source, it.from, it.to) })
    }

    /** Null means that there was no permission when it was last read. */
    suspend fun events(): List<CalendarEvent>? =
        if (dao.meta(CALENDAR) != "yes") null
        else dao.events().map { CalendarEvent(it.id, "", it.start, it.end, it.allDay, it.declined) }

    suspend fun putEvents(events: List<CalendarEvent>?) = db.withTransaction {
        dao.putMeta(Meta(CALENDAR, if (events == null) "no" else "yes"))
        dao.clearEvents()
        dao.putEvents(events.orEmpty().map { EventTime(it.id, it.start, it.end, it.allDay, it.declined) })
    }

    /** Forgets the server. The rules stay when [keepRules], with the owner's own changes worked in. */
    suspend fun forgetServer(keepRules: Boolean) = db.withTransaction {
        write(if (keepRules) rules() else emptyList())
        if (!keepRules) dao.clearArmed()
        dao.clearOutbox()
        dao.clearActivity(UseRecord.LAPTOP)
        dao.deleteMeta(PAIRED)
        dao.deleteMeta(REV)
        dao.deleteMeta(SETTINGS)
        dao.deleteMeta(APPS_SHARED)
    }

    suspend fun <T> transaction(block: suspend () -> T): T = db.withTransaction(block)

    companion object {
        const val APP_CATEGORY = "app.category"
        private const val APPS_SHARED = "apps_shared"
        private const val PAIRED = "paired"
        private const val REV = "rev"
        private const val RULES_BY = "rules_by"
        private const val SETTINGS = "settings"
        private const val USAGE = "usage"
        private const val CALENDAR = "calendar"
        private val PLAIN = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val random = SecureRandom()

        fun parse(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

        fun newId(prefix: String): String {
            val letters = "abcdefghijkmnpqrstuvwxyz23456789"
            return prefix + String(CharArray(12) { letters[random.nextInt(letters.length)] })
        }
    }
}
