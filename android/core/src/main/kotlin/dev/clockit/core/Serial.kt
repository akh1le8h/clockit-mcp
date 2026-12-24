package dev.clockit.core

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private val parts = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

/** A type this version doesn't know, or a known one it can't make sense of, becomes `Unknown` and is written back as it came. */
sealed class PartSerializer<T : Any> : KSerializer<T> {
    override val descriptor: SerialDescriptor get() = JsonElement.serializer().descriptor

    internal abstract fun read(type: String, json: JsonObject): T?
    internal abstract fun unknown(raw: JsonElement): T
    internal abstract fun write(value: T): JsonElement

    internal fun fromJson(json: JsonElement): T {
        val type = ((json as? JsonObject)?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return unknown(json)
        // null means the same as leaving a field out
        val fields = JsonObject(json.filterValues { it != JsonNull })
        return try { read(type, fields) } catch (_: IllegalArgumentException) { null } ?: unknown(json)
    }

    override fun deserialize(decoder: Decoder): T =
        fromJson((decoder as? JsonDecoder ?: throw SerializationException("Rules are JSON only")).decodeJsonElement())

    override fun serialize(encoder: Encoder, value: T) =
        (encoder as? JsonEncoder ?: throw SerializationException("Rules are JSON only")).encodeJsonElement(write(value))

    internal fun <P> JsonObject.to(strategy: DeserializationStrategy<P>): P = parts.decodeFromJsonElement(strategy, this)

    internal fun <P> typed(type: String, strategy: SerializationStrategy<P>, value: P): JsonObject =
        JsonObject(mapOf<String, JsonElement>("type" to JsonPrimitive(type)) + (parts.encodeToJsonElement(strategy, value) as JsonObject))
}

object WhenSerializer : PartSerializer<When>() {
    override fun read(type: String, json: JsonObject): When? = when (type) {
        "time" -> json.to(When.Time.serializer())
        "sleep" -> json.to(When.Sleep.serializer())
        "event" -> json.to(When.Event.serializer())
        "interval" -> json.to(When.Interval.serializer())
        "window" -> json.to(When.Window.serializer())
        else -> null
    }?.takeIf { it.usable() }

    override fun unknown(raw: JsonElement) = When.Unknown(raw)

    override fun write(value: When): JsonElement = when (value) {
        is When.Time -> typed("time", When.Time.serializer(), value)
        is When.Sleep -> typed("sleep", When.Sleep.serializer(), value)
        is When.Event -> JsonObject(typed("event", When.Event.serializer(), value) + ("not_before" to JsonPrimitive(value.notBefore)))
        is When.Interval -> typed("interval", When.Interval.serializer(), value)
        is When.Window -> typed("window", When.Window.serializer(), value)
        is When.Unknown -> value.raw
    }
}

object HowSerializer : PartSerializer<How>() {
    override fun read(type: String, json: JsonObject): How? = when (type) {
        "alarm" -> json.to(How.Alarm.serializer())
        "notify" -> json.to(How.Notify.serializer())
        "mute" -> How.Mute
        else -> null
    }

    override fun unknown(raw: JsonElement) = How.Unknown(raw)

    override fun write(value: How): JsonElement = when (value) {
        is How.Alarm -> typed("alarm", How.Alarm.serializer(), value)
        is How.Notify -> typed("notify", How.Notify.serializer(), value)
        How.Mute -> buildJsonObject { put("type", "mute") }
        is How.Unknown -> value.raw
    }
}

object RepeatSerializer : PartSerializer<Repeat>() {
    override fun read(type: String, json: JsonObject): Repeat? = when (type) {
        "once" -> json.to(Repeat.Once.serializer())
        "daily" -> Repeat.Daily
        "weekdays" -> Repeat.Weekdays
        "days" -> json.to(Repeat.Days.serializer()).let { Repeat.Days(it.days.distinct().sorted()) }
        "monthly" -> {
            val day = json["day"] as? JsonPrimitive
            when {
                day == null -> null
                day.isString -> if (day.content == "last") Repeat.Monthly(null) else null
                else -> day.whole()?.let { Repeat.Monthly(it.toInt()) }
            }
        }
        else -> null
    }?.takeIf { it.usable() }

    override fun unknown(raw: JsonElement) = Repeat.Unknown(raw)

    override fun write(value: Repeat): JsonElement = when (value) {
        is Repeat.Once -> typed("once", Repeat.Once.serializer(), value)
        Repeat.Daily -> buildJsonObject { put("type", "daily") }
        Repeat.Weekdays -> buildJsonObject { put("type", "weekdays") }
        is Repeat.Days -> typed("days", Repeat.Days.serializer(), value)
        is Repeat.Monthly -> buildJsonObject {
            put("type", "monthly")
            if (value.day == null) put("day", "last") else put("day", value.day)
        }
        is Repeat.Unknown -> value.raw
    }
}

/** Reads whatever it can: a rule with one odd field must not cost the owner an alarm. Only the id is indispensable. */
object RuleSerializer : KSerializer<Rule> {
    override val descriptor: SerialDescriptor get() = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): Rule =
        fromJson((decoder as? JsonDecoder ?: throw SerializationException("Rules are JSON only")).decodeJsonElement())

    override fun serialize(encoder: Encoder, value: Rule) =
        (encoder as? JsonEncoder ?: throw SerializationException("Rules are JSON only")).encodeJsonElement(toJson(value))

    internal fun fromJson(json: JsonElement): Rule {
        if (json !is JsonObject) throw SerializationException("A rule is an object")
        val id = json.text("id")?.takeIf { it.isNotEmpty() } ?: throw SerializationException("A rule needs an id")
        val whenPart = json.present("when")?.let(WhenSerializer::fromJson)
        val howPart = json.present("how")?.let(HowSerializer::fromJson)
        val prompt = json.text("prompt")
        return Rule(
            id = id,
            version = json.whole("version")?.toInt() ?: 0,
            status = when (json.text("status")) {
                "active" -> RuleStatus.ACTIVE
                "waiting" -> RuleStatus.WAITING
                else -> if (whenPart == null || howPart == null) RuleStatus.WAITING else RuleStatus.ACTIVE
            },
            title = json.text("title") ?: prompt ?: "",
            enabled = (json["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
            `when` = whenPart,
            how = howPart,
            repeat = json.present("repeat")?.let(RepeatSerializer::fromJson) ?: Repeat.Daily,
            skipDate = json.text("skip_date")?.takeIf { dateOf(it) != null },
            prompt = prompt,
            createdAt = json.whole("created_at") ?: 0,
            updatedAt = json.whole("updated_at") ?: 0,
        )
    }

    internal fun toJson(rule: Rule): JsonObject = buildJsonObject {
        put("id", rule.id)
        put("version", rule.version)
        put("status", if (rule.status == RuleStatus.WAITING) "waiting" else "active")
        put("title", rule.title)
        put("enabled", rule.enabled)
        put("when", rule.`when`?.let(WhenSerializer::write) ?: JsonNull)
        put("how", rule.how?.let(HowSerializer::write) ?: JsonNull)
        put("repeat", RepeatSerializer.write(rule.repeat))
        put("skip_date", rule.skipDate)
        put("prompt", rule.prompt)
        put("created_at", rule.createdAt)
        put("updated_at", rule.updatedAt)
    }
}

internal fun JsonObject.present(name: String): JsonElement? = get(name)?.takeIf { it != JsonNull }
internal fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.whole(name: String): Long? = (get(name) as? JsonPrimitive)?.whole()

/** A whole number, also when written as 480.0. Not a number in quotes. */
internal fun JsonPrimitive.whole(): Long? =
    if (isString) null else longOrNull ?: doubleOrNull?.takeIf { it % 1.0 == 0.0 && it > -9e15 && it < 9e15 }?.toLong()

/** Whether the engine can work with it. Limits like "60 to 960 minutes" are for [Validate], not for here. */
internal fun When.usable(): Boolean = when (this) {
    is When.Time -> clockOf(at) != null
    is When.Sleep -> {
        val from = clockOf(notBefore)
        val to = clockOf(notAfter)
        afterMin >= 0 && from != null && to != null && from < to
    }
    is When.Event -> beforeMin >= 0 && (notBefore == null || clockOf(notBefore) != null)
    is When.Interval -> everyMin >= 1 && (from == null) == (to == null) &&
        (from == null || clockOf(from) != null) && (to == null || clockOf(to) != null)
    is When.Window -> clockOf(from) != null && clockOf(to) != null
    is When.Unknown -> false
}

internal fun Repeat.usable(): Boolean = when (this) {
    is Repeat.Once -> dateOf(date) != null
    Repeat.Daily, Repeat.Weekdays -> true
    is Repeat.Days -> days.isNotEmpty()
    is Repeat.Monthly -> day == null || day in 1..31
    is Repeat.Unknown -> false
}
