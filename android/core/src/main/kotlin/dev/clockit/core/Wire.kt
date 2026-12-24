package dev.clockit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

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
    data class Ack(val opId: String, val ok: Boolean, val error: String?, val message: String?) : ToPhone
    data class Request(val what: String, val date: String?) : ToPhone
    data class Failed(val error: String, val message: String) : ToPhone
    data object Ignored : ToPhone
}

object Wire {
    val json: Json get() = TODO()
    fun encode(message: ToServer): String = TODO()
    /** Never throws. Anything unknown or broken is [ToPhone.Ignored]. */
    fun decode(text: String): ToPhone = TODO()
    /** For storing rules, and for `ops`. */
    fun ruleToJson(rule: Rule): JsonObject = TODO()
    fun ruleFromJson(json: JsonObject): Rule = TODO()
    fun repeatToJson(repeat: Repeat): JsonObject = TODO()
    fun op(opId: String, at: Long, op: String, data: JsonObject): ToServer.Op = ToServer.Op(opId, at, op, data)

    /** The snapshot with the owner's pending ops laid on top. */
    fun applyPending(rules: List<Rule>, pending: List<ToServer.Op>): List<Rule> = TODO()
}

/** `clockit://pair?v=1&u=…&s=…` */
data class PairLink(val server: String, val secret: String) {
    companion object {
        /** Null when it isn't one of ours. */
        fun parse(text: String): PairLink? = TODO()
        /** What the owner typed, turned into an origin like "https://clockit.example.workers.dev". Null when it can't be one. */
        fun origin(typed: String): String? = TODO()
    }
}
