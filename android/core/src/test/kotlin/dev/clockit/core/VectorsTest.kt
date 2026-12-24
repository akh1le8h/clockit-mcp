package dev.clockit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/** The cases of docs/vectors, shared with the server. */
class VectorsTest {
    private fun cases(file: String): List<JsonObject> =
        Json.parseToJsonElement(File(System.getProperty("vectors"), file).readText()).jsonArray.map { it.jsonObject }
            .also { assertTrue("$file is empty", it.isNotEmpty()) }

    private fun JsonObject.name() = getValue("name").jsonPrimitive.content
    private fun JsonObject.string(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.uses(name: String, zone: ZoneId) = (get(name) as? JsonArray)?.map { pair ->
        val (from, to) = pair.jsonArray.map { at(it.jsonPrimitive.content, zone) }
        Interval(from, to)
    }

    private fun rule(json: JsonObject, id: String = "r"): Rule =
        Wire.ruleFromJson(JsonObject(mapOf("id" to JsonPrimitive(id), "title" to JsonPrimitive("Title")) + json))

    @Test fun explain() = cases("explain.json").forEach {
        val rule = rule(it.getValue("rule").jsonObject)
        assertEquals(it.name(), it.string("explanation"), Words.explanation(rule))
        assertEquals(it.name(), it.string("subtitle"), Words.subtitle(rule))
    }

    @Test fun validate() = cases("validate.json").forEach {
        val result = Validate.rule(it.getValue("rule").jsonObject)
        if (it.getValue("ok") == JsonPrimitive(true)) {
            assertTrue("${it.name()}: $result", result is Validate.Result.Good)
            result as Validate.Result.Good
            val json = Wire.ruleToJson(Rule(id = "r", title = "", `when` = result.`when`, how = result.how, repeat = result.repeat))
            val expected = it.getValue("normalized").jsonObject
            assertEquals(it.name(), expected, JsonObject(json.filterKeys(expected::containsKey)))
        } else {
            assertTrue(it.name(), result is Validate.Result.Bad && result.problems.isNotEmpty())
        }
    }

    @Test fun sleepStart() = cases("sleep_start.json").forEach {
        val zone = ZoneId.of(it.string("tz"))
        val start = Engine.sleepStart(at(it.string("now")!!, zone), it.uses("phone", zone)!!, it.uses("laptop", zone)!!)
        assertEquals(it.name(), it.string("start"), local(start, zone))
    }

    @Test fun next() = cases("next.json").forEach {
        val zone = ZoneId.of(it.string("tz"))
        val rule = rule(it.getValue("rule").jsonObject)
        val others = (it["other_rules"] as? JsonArray).orEmpty().mapIndexed { i, other -> rule(other.jsonObject, "other$i") }
        val events = (it["events"] as? JsonArray)?.map { event ->
            val fields = event.jsonObject.toMutableMap()
            for (name in listOf("start", "end")) fields[name] = JsonPrimitive(at(fields.getValue(name).jsonPrimitive.content, zone))
            Wire.json.decodeFromJsonElement(CalendarEvent.serializer(), JsonObject(fields))
        }
        val world = World(at(it.string("now")!!, zone), zone, listOf(rule) + others, it.uses("phone", zone) ?: emptyList(), it.uses("laptop", zone) ?: emptyList(), events)
        val next = Engine.next(rule, world)
        assertEquals(it.name(), it.string("fire"), local(next.at, zone))
        assertEquals(it.name(), it.string("date"), next.date?.toString())
        if ("note" in it) assertEquals(it.name(), it.getValue("note").takeIf { note -> note != JsonNull }?.jsonPrimitive?.content, next.note)
        assertTrue(it.name(), next.at == null || next.at > world.now)
    }
}
