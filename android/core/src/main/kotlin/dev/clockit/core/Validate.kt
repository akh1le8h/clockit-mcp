package dev.clockit.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The limits of docs/RULES.md. The server checks the same way when it stores a rule, so both accept the same rules. */
object Validate {
    const val MAX_RULES = 200
    const val MAX_TITLE = 80
    const val MAX_PROMPT = 1000

    sealed interface Result {
        /** With defaults filled in and days in order. */
        data class Good(val `when`: When, val how: How, val repeat: Repeat) : Result
        /** What is wrong, one sentence each. */
        data class Bad(val problems: List<String>) : Result
    }

    /** [json] holds `when`, `how` and `repeat`, as on the wire. */
    fun rule(json: JsonObject): Result {
        val problems = ArrayList<String>()
        val whenPart = checkWhen(Fields("when", json["when"], problems))
        val how = checkHow(Fields("how", json["how"], problems))
        val repeat = checkRepeat(Fields("repeat", json["repeat"], problems))
        if (whenPart is When.Window && how != null && how != How.Mute) {
            problems += "A window only goes with mute. For a reminder, use a time or an interval."
        }
        if (how == How.Mute && whenPart != null && whenPart !is When.Window) problems += "Mute only goes with a window."
        return if (problems.isEmpty() && whenPart != null && how != null && repeat != null) Result.Good(whenPart, how, repeat)
        else Result.Bad(problems.ifEmpty { listOf("The rule isn't complete.") })
    }

    /** The same for a rule that is already in Kotlin. A waiting rule has only its repeat to check. */
    fun rule(rule: Rule): Result {
        val json = RuleSerializer.toJson(rule)
        if (rule.status != RuleStatus.WAITING) return rule(json)
        val problems = ArrayList<String>()
        checkRepeat(Fields("repeat", json["repeat"], problems))
        prompt(rule.prompt ?: "")?.let { problems += it }
        return Result.Bad(problems.ifEmpty { listOf("The rule is waiting for the agent.") })
    }

    /** What is wrong with a repeat, or null. */
    fun repeat(repeat: Repeat): String? {
        val problems = ArrayList<String>()
        checkRepeat(Fields("repeat", RepeatSerializer.write(repeat), problems))
        return problems.firstOrNull()
    }

    /** What is wrong with a prompt, or null. */
    fun prompt(text: String): String? = when {
        text.isBlank() -> "Write what you want first."
        text.trim().length > MAX_PROMPT -> "That is too long. $MAX_PROMPT characters is the most."
        else -> null
    }

    private fun checkWhen(fields: Fields): When? = when (fields.type("time", "sleep", "event", "interval", "window")) {
        "time" -> fields.clock("at")?.let { When.Time(it) }
        "sleep" -> {
            val after = fields.number("after_min", 60..960)
            val from = fields.clock("not_before", "04:00")
            val to = fields.clock("not_after", "12:00")
            when {
                after == null || from == null || to == null -> null
                from >= to -> fields.wrong("when.not_before ($from) must be earlier than when.not_after ($to).")
                else -> When.Sleep(after, from, to)
            }
        }
        "event" -> {
            val before = fields.number("before_min", 0..720)
            val floor = if (fields.has("not_before")) fields.clock("not_before") ?: return null else null
            before?.let { When.Event(it, floor) }
        }
        "interval" -> {
            val every = fields.number("every_min", 5..1440)
            val during = when (fields.word("during", "always", "phone", "laptop")) {
                "always" -> During.ALWAYS
                "phone" -> During.PHONE
                "laptop" -> During.LAPTOP
                else -> null
            }
            val from = if (fields.has("from")) fields.clock("from") ?: return null else null
            val to = if (fields.has("to")) fields.clock("to") ?: return null else null
            when {
                (from == null) != (to == null) -> fields.wrong("when.from and when.to go together: give both or neither.")
                from != null && from >= to!! -> fields.wrong("when.from must be earlier than when.to. For an interval over midnight, make two rules.")
                every == null || during == null -> null
                from != null && every > minutes(from, to!!) ->
                    fields.wrong("when.every_min ($every) must fit between when.from ($from) and when.to ($to), or it never goes off.")
                else -> When.Interval(every, during, from, to)
            }
        }
        "window" -> {
            val from = fields.clock("from")
            val to = fields.clock("to")
            if (from == null || to == null) null else When.Window(from, to)
        }
        else -> null
    }

    private fun checkHow(fields: Fields): How? = when (fields.type("alarm", "notify", "mute")) {
        "alarm" -> {
            val snooze = fields.number("snooze_min", 1..60, 10)
            val stop = fields.number("stop_after_min", 1..60, 10)
            if (snooze == null || stop == null) null else How.Alarm(snooze, stop)
        }
        "notify" -> {
            val message = if (fields.has("message")) fields.string("message") ?: return null else null
            val again = if (fields.has("again_every_min")) fields.number("again_every_min", 1..240) ?: return null else null
            val until = when (if (fields.has("until")) fields.word("until", "phone_locked", "dismissed") ?: return null else null) {
                "phone_locked" -> Until.PHONE_LOCKED
                "dismissed" -> Until.DISMISSED
                else -> null
            }
            when {
                message != null && message.length > 200 -> fields.wrong("how.message can have at most 200 characters.")
                (again == null) != (until == null) -> fields.wrong("how.again_every_min and how.until go together: give both or neither.")
                else -> How.Notify(message?.let { oneLine(it, 200) }?.ifEmpty { null }, again, until)
            }
        }
        "mute" -> How.Mute
        else -> null
    }

    private fun checkRepeat(fields: Fields): Repeat? = when (fields.type("once", "daily", "weekdays", "days", "monthly")) {
        "once" -> fields.string("date")?.let {
            if (dateOf(it) != null) Repeat.Once(it) else fields.wrong("repeat.date must be a real date like 2026-12-14.")
        }
        "daily" -> Repeat.Daily
        "weekdays" -> Repeat.Weekdays
        "days" -> {
            val names = (fields["days"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            val days = names?.map { name -> Weekday.entries.firstOrNull { it.name.lowercase() == name } }
            when {
                days == null -> fields.wrong("repeat.days must be a list of days like \"mon\" and \"thu\".")
                days.isEmpty() -> fields.wrong("repeat.days needs at least one day.")
                null in days -> fields.wrong("repeat.days knows mon, tue, wed, thu, fri, sat and sun.")
                days.toSet().size != days.size -> fields.wrong("repeat.days must not name a day twice.")
                else -> Repeat.Days(days.filterNotNull().sorted())
            }
        }
        "monthly" -> {
            val day = fields["day"] as? JsonPrimitive
            val number = day?.whole()
            when {
                day != null && day.isString && day.content == "last" -> Repeat.Monthly(null)
                number != null && number in 1..31 -> Repeat.Monthly(number.toInt())
                else -> fields.wrong("repeat.day must be 1 to 31, or \"last\".")
            }
        }
        else -> null
    }

    private fun minutes(from: String, to: String): Int = clockOf(to)!!.toSecondOfDay() / 60 - clockOf(from)!!.toSecondOfDay() / 60

    /** One of the three parts, and where to write down what is wrong with it. A null field is the same as a missing one. */
    private class Fields(private val part: String, json: JsonElement?, private val problems: MutableList<String>) {
        private val json = json as? JsonObject

        operator fun get(name: String): JsonElement? = json?.get(name)?.takeIf { it != JsonNull }
        fun has(name: String) = get(name) != null

        fun wrong(problem: String): Nothing? {
            problems += problem
            return null
        }

        fun type(vararg known: String): String? =
            if (json == null) wrong("$part is missing.") else word("type", *known)

        fun word(name: String, vararg known: String): String? {
            val value = get(name) ?: return wrong("$part.$name is missing. It is one of ${known.joinToString()}.")
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            return if (text in known) text else wrong("$part.$name must be one of ${known.joinToString()}.")
        }

        fun string(name: String): String? {
            val value = get(name) ?: return wrong("$part.$name is missing.")
            return (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: wrong("$part.$name must be text.")
        }

        fun clock(name: String, default: String? = null): String? {
            if (!has(name) && default != null) return default
            val text = string(name) ?: return null
            return if (clockOf(text) != null) text
            else wrong("$part.$name must be a 24-hour clock time with two digits each, like 07:00.")
        }

        fun number(name: String, range: IntRange, default: Int? = null): Int? {
            val value = get(name) ?: return default ?: wrong("$part.$name is missing.")
            val number = (value as? JsonPrimitive)?.whole()
            return if (number != null && number >= range.first && number <= range.last) number.toInt()
            else wrong("$part.$name must be a whole number from ${range.first} to ${range.last}.")
        }
    }

    private val BREAKS = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]+")
    private val INVISIBLE = Regex("[\\u200b\\u200e\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]")
    private val SPACES = Regex("[\\s\\p{Z}]+")

    /** Text from outside made safe for one line, the way the server does it: at most [max] characters, "…" when cut. */
    fun oneLine(text: String, max: Int): String {
        val clean = text.replace(BREAKS, " ").replace(INVISIBLE, "").replace(SPACES, " ").trim()
        if (clean.length <= max) return clean
        val head = clean.take(max - 1)
        return (if (head.last().isHighSurrogate()) head.dropLast(1) else head).trimEnd() + "…"
    }
}
