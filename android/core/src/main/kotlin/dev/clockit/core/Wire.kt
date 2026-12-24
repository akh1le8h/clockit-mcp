package dev.clockit.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Messages from docs/PROTOCOL.md. */
sealed interface ToServer {
    data class Hello(val app: String, val rev: Long, val tz: String, val permissions: Map<String, Boolean>) : ToServer
    data class Op(val opId: String, val at: Long, val op: String, val data: JsonObject) : ToServer
    data class Armed(val rev: Long, val sleepStart: Long?, val rules: List<Rule>) : ToServer {
        data class Rule(val id: String, val version: Int, val next: Next)
    }
    data class Fired(val id: String, val ruleId: String, val at: Long, val date: String, val result: String, val reason: String? = null) : ToServer
    data class Day(val date: String, val data: DayFacts) : ToServer
    data class Calendar(val readAt: Long, val from: String, val to: String, val events: List<CalendarEvent>) : ToServer
}

sealed interface ToPhone {
    data class Welcome(val proto: Int, val now: Long, val deviceName: String) : ToPhone
    data class Rules(val rev: Long, val rules: List<Rule>) : ToPhone
    data class SettingsChanged(val settings: Settings) : ToPhone
    data class Status(val agentConnected: Boolean, val agentName: String?, val agentLastSeen: Long?, val laptops: List<Laptop>) : ToPhone {
        data class Laptop(val id: String, val name: String, val lastSeen: Long?)
    }
    data class Laptop(val intervals: List<Interval>) : ToPhone
    data class RoutineChanged(val date: String, val routine: Routine?) : ToPhone
    /** Every choice the server knows, by package. */
    data class Apps(val categories: Map<String, Category>) : ToPhone
    data class Ack(val opId: String, val ok: Boolean, val error: String?, val message: String?) : ToPhone
    data class Request(val what: String, val date: String?) : ToPhone
    data class Failed(val error: String, val message: String) : ToPhone
    data object Ignored : ToPhone
}

object Wire {
    private const val PROTO = 1

    val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    fun encode(message: ToServer): String = buildJsonObject {
        when (message) {
            is ToServer.Hello -> {
                put("type", "hello")
                put("proto", PROTO)
                put("app", message.app)
                put("rev", message.rev)
                put("tz", message.tz)
                putJsonObject("permissions") { message.permissions.forEach { (name, granted) -> put(name, granted) } }
            }
            is ToServer.Op -> {
                put("type", "op")
                put("op_id", message.opId)
                put("at", message.at)
                put("op", message.op)
                put("data", message.data)
            }
            is ToServer.Armed -> {
                put("type", "armed")
                put("rev", message.rev)
                put("sleep_start", message.sleepStart)
                putJsonArray("rules") {
                    for (rule in message.rules) addJsonObject {
                        put("id", rule.id)
                        put("version", rule.version)
                        put("next_at", rule.next.at)
                        put("date", rule.next.date?.toString())
                        put("note", rule.next.note)
                    }
                }
            }
            is ToServer.Fired -> {
                put("type", "fired")
                put("id", message.id)
                put("rule_id", message.ruleId)
                put("at", message.at)
                put("date", message.date)
                put("result", message.result)
                put("reason", message.reason)
            }
            is ToServer.Day -> {
                put("type", "day")
                put("date", message.date)
                putValue("data", DayFacts.serializer(), message.data)
            }
            is ToServer.Calendar -> {
                put("type", "calendar")
                put("read_at", message.readAt)
                put("from", message.from)
                put("to", message.to)
                put("events", JsonArray(message.events.map { json.encodeToJsonElement(CalendarEvent.serializer(), it) }))
            }
        }
    }.toString()

    /** Never throws. Anything unknown or broken is [ToPhone.Ignored]. */
    fun decode(text: String): ToPhone = try {
        (json.parseToJsonElement(text) as? JsonObject)?.let(::message) ?: ToPhone.Ignored
    } catch (_: Exception) {
        ToPhone.Ignored
    } catch (_: StackOverflowError) {
        ToPhone.Ignored
    }

    /** Null when something it can't do without is missing. */
    private fun message(json: JsonObject): ToPhone? = when (json.text("type")) {
        "welcome" -> json.whole("proto")?.let { proto ->
            ToPhone.Welcome(proto.toInt(), json.whole("now") ?: return null, json.inner("device")?.text("name") ?: "")
        }
        // A rule without an id is left out. The others count
        "rules" -> json.whole("rev")?.let { rev ->
            ToPhone.Rules(rev, json.list("rules")?.mapNotNull(::ruleOrNull)?.distinctBy { it.id } ?: return null)
        }
        "settings" -> json.inner("settings")?.let { ToPhone.SettingsChanged(settings(it)) }
        "status" -> json.inner("agent").let { agent ->
            ToPhone.Status(
                agentConnected = (agent?.get("connected") as? JsonPrimitive)?.booleanOrNull ?: false,
                agentName = agent?.text("name"),
                agentLastSeen = agent?.whole("last_seen"),
                laptops = json.list("laptops").orEmpty().mapNotNull { it as? JsonObject }.mapNotNull {
                    ToPhone.Status.Laptop(it.text("id") ?: return@mapNotNull null, it.text("name") ?: "", it.whole("last_seen"))
                },
            )
        }
        "laptop" -> json.list("intervals")?.let { list ->
            ToPhone.Laptop(list.mapNotNull { pair ->
                val ends = (pair as? JsonArray)?.map { (it as? JsonPrimitive)?.whole() } ?: return@mapNotNull null
                val from = ends.getOrNull(0)
                val to = ends.getOrNull(1)
                if (from != null && to != null && from <= to) Interval(from, to) else null
            })
        }
        "routine" -> json.text("date")?.takeIf { dateOf(it) != null }?.let { date ->
            ToPhone.RoutineChanged(date, json.present("routine")?.let { this.json.decodeFromJsonElement(Routine.serializer(), it) })
        }
        // A category from the future is left out: the app depends, as before the choice
        "apps" -> json.inner("categories")?.let { all ->
            ToPhone.Apps(all.keys.mapNotNull { pkg -> all.text(pkg)?.let(::category)?.let { pkg to it } }.toMap())
        }
        "ack" -> json.text("op_id")?.let {
            ToPhone.Ack(it, (json["ok"] as? JsonPrimitive)?.booleanOrNull ?: return null, json.text("error"), json.text("message"))
        }
        "request" -> json.text("what")?.let { ToPhone.Request(it, json.text("date")) }
        "error" -> json.text("error")?.let { ToPhone.Failed(it, json.text("message") ?: "") }
        else -> null
    }

    private fun settings(json: JsonObject): Settings {
        val plain = Settings()
        val flag = { name: String, default: Boolean -> (json[name] as? JsonPrimitive)?.booleanOrNull ?: default }
        return Settings(
            calendarCheck = if (json["calendar_check"] == JsonNull) null else json.text("calendar_check")?.takeIf { clockOf(it) != null } ?: plain.calendarCheck,
            dailySummary = flag("daily_summary", plain.dailySummary),
            syncProblems = flag("sync_problems", plain.syncProblems),
            weeklyReport = flag("weekly_report", plain.weeklyReport),
        )
    }

    private fun ruleOrNull(json: JsonElement): Rule? = try { RuleSerializer.fromJson(json) } catch (_: IllegalArgumentException) { null }

    /** For storing rules, and for `ops`. */
    fun ruleToJson(rule: Rule): JsonObject = RuleSerializer.toJson(rule)

    /** Throws only when it isn't a rule at all, that is, has no id. */
    fun ruleFromJson(json: JsonObject): Rule = RuleSerializer.fromJson(json)

    fun repeatToJson(repeat: Repeat): JsonObject =
        RepeatSerializer.write(repeat) as? JsonObject ?: buildJsonObject { put("type", "daily") }

    fun op(opId: String, at: Long, op: String, data: JsonObject): ToServer.Op = ToServer.Op(opId, at, op, data)

    /** What the owner says an app counts as. Null means that it depends. */
    fun appCategory(opId: String, at: Long, pkg: String, name: String, category: Category?): ToServer.Op =
        op(opId, at, "app.category", buildJsonObject {
            put("pkg", pkg)
            put("name", name)
            put("category", category?.name?.lowercase() ?: DEPENDS)
        })

    /** The choices with the owner's pending ones laid on top. */
    fun applyPendingApps(categories: Map<String, Category>, pending: List<ToServer.Op>): Map<String, Category> = pending.fold(categories) { now, op ->
        val pkg = op.data.text("pkg")
        val word = op.data.text("category")
        val category = word?.let(::category)
        when {
            op.op != "app.category" || pkg == null -> now
            category != null -> now + (pkg to category)
            word == DEPENDS -> now - pkg
            else -> now
        }
    }

    private const val DEPENDS = "depends"
    private fun category(word: String): Category? = Category.entries.firstOrNull { it.name.lowercase() == word }

    /** The snapshot with the owner's pending ops laid on top. */
    fun applyPending(rules: List<Rule>, pending: List<ToServer.Op>): List<Rule> = pending.fold(rules) { now, op ->
        val id = op.data.text("id") ?: return@fold now
        fun change(edit: (Rule) -> Rule) = now.map { if (it.id == id) edit(it) else it }
        when (op.op) {
            // The server may have it already, when only the answer got lost. Then the server's is newer
            "rule.create" -> if (now.any { it.id == id }) now else now + waiting(id, op)
            "rule.enable" -> {
                val enabled = (op.data["enabled"] as? JsonPrimitive)?.booleanOrNull ?: return@fold now
                change { it.copy(enabled = enabled, updatedAt = maxOf(it.updatedAt, op.at)) }
            }
            "rule.repeat" -> {
                val repeat = op.data.present("repeat")?.let(RepeatSerializer::fromJson) ?: return@fold now
                change { it.copy(repeat = repeat, skipDate = null, updatedAt = maxOf(it.updatedAt, op.at)) }
            }
            "rule.skip" -> {
                val date = op.data.text("skip_date")
                if (date == null && op.data["skip_date"] != JsonNull || date != null && dateOf(date) == null) now
                else change { it.copy(skipDate = date, updatedAt = maxOf(it.updatedAt, op.at)) }
            }
            "rule.delete" -> now.filter { it.id != id }
            else -> now
        }
    }

    private fun waiting(id: String, op: ToServer.Op): Rule {
        val prompt = op.data.text("prompt") ?: ""
        return Rule(
            id = id,
            status = RuleStatus.WAITING,
            title = Validate.oneLine(prompt, Validate.MAX_TITLE),
            repeat = op.data.present("repeat")?.let(RepeatSerializer::fromJson) ?: Repeat.Daily,
            prompt = prompt,
            createdAt = op.at,
            updatedAt = op.at,
        )
    }

    private fun <T> JsonObjectBuilder.putValue(name: String, serializer: KSerializer<T>, value: T) {
        put(name, json.encodeToJsonElement(serializer, value))
    }

    private fun JsonObject.inner(name: String) = get(name) as? JsonObject
    private fun JsonObject.list(name: String) = get(name) as? JsonArray
}

/** `clockit://pair?v=1&u=…&s=…` */
data class PairLink(val server: String, val secret: String) {
    companion object {
        private const val START = "clockit://pair?"
        private val SECRET = Regex("[A-Za-z0-9_-]{1,200}")
        private val HOST = Regex("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
        private val IPV4 = Regex("((25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\\.|$)){4}")
        /** This machine, and the computer an emulator runs on. */
        private val LOCAL = setOf("localhost", "10.0.2.2")

        /** Null when it isn't one of ours. [allowLocal] is for debug builds: http:// to this machine. */
        fun parse(text: String, allowLocal: Boolean = false): PairLink? {
            val link = text.trim()
            if (!link.startsWith(START, ignoreCase = true)) return null
            val fields = link.substring(START.length).substringBefore('#').split('&')
                .groupBy({ it.substringBefore('=') }, { it.substringAfter('=', "") })
                .mapValues { it.value.singleOrNull() }
            if (fields["v"] != "1") return null
            val address = decoded(fields["u"] ?: return null) ?: return null
            if (!address.contains("://")) return null
            val server = origin(address, allowLocal) ?: return null
            val secret = decoded(fields["s"] ?: return null)?.takeIf(SECRET::matches) ?: return null
            return PairLink(server, secret)
        }

        /**
         * What the owner typed, turned into an origin like "https://clockit.example.workers.dev". Null when it can't be one.
         * Only https, unless [allowLocal] (debug builds) and the address is this machine.
         */
        fun origin(typed: String, allowLocal: Boolean = false): String? {
            val text = typed.trim()
            val scheme = if ("://" in text) text.substringBefore("://").lowercase() else null
            val rest = (if (scheme == null) text else text.substringAfter("://")).takeWhile { it != '/' && it != '?' && it != '#' }
            val host = rest.substringBefore(':').lowercase()
            val port = if (':' in rest) rest.substringAfter(':').takeIf { it.isNotEmpty() && it.length <= 5 && it.all { c -> c in '0'..'9' } }?.toInt() ?: return null else null
            if (port != null && port !in 1..65535) return null
            if (host in LOCAL && allowLocal) {
                val plain = scheme ?: "http"
                return if (plain == "http" || plain == "https") plain + "://" + host + portText(port, if (plain == "http") 80 else 443) else null
            }
            if (scheme != null && scheme != "https") return null
            if (host.length > 253 || !HOST.matches(host)) return null
            // Ends in a number: only right when all of it is an address
            if (host.substringAfterLast('.').all { it in '0'..'9' } && !IPV4.matches(host)) return null
            return "https://" + host + portText(port, 443)
        }

        private fun portText(port: Int?, usual: Int) = if (port == null || port == usual) "" else ":$port"

        private fun decoded(text: String): String? =
            try { java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { null }
    }
}
