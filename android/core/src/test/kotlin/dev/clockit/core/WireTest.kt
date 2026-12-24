package dev.clockit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun sent(message: ToServer) = obj(Wire.encode(message))

    private val wire = """{"id":"r_8f3k2m","version":4,"status":"active","title":"Wake after 8h of sleep","enabled":true,
        "when":{"type":"sleep","after_min":480,"not_before":"06:00","not_after":"09:00"},"how":{"type":"alarm","snooze_min":10,"stop_after_min":10},
        "repeat":{"type":"daily"},"skip_date":"2026-12-14","prompt":"Wake me","created_at":1797000000000,"updated_at":1797000000001}"""

    @Test fun ruleFromTheContract() {
        val rule = Wire.ruleFromJson(obj(wire))
        assertEquals(Rule("r_8f3k2m", 4, RuleStatus.ACTIVE, "Wake after 8h of sleep", true, When.Sleep(480, "06:00", "09:00"), How.Alarm(), Repeat.Daily, "2026-12-14", "Wake me", 1797000000000, 1797000000001), rule)
        assertEquals(obj(wire), Wire.ruleToJson(rule))
        assertEquals(rule, Wire.json.decodeFromString(Rule.serializer(), wire))
    }

    @Test fun lastDayOfTheMonth() {
        assertEquals(obj("""{"type":"monthly","day":"last"}"""), Wire.repeatToJson(Repeat.Monthly(null)))
        assertEquals(obj("""{"type":"monthly","day":31}"""), Wire.repeatToJson(Repeat.Monthly(31)))
        fun read(text: String) = Wire.json.decodeFromString(Repeat.serializer(), text)
        assertEquals(Repeat.Monthly(null), read("""{"type":"monthly","day":"last"}"""))
        assertEquals(Repeat.Monthly(5), read("""{"type":"monthly","day":5}"""))
        for (odd in listOf("""{"type":"monthly","day":0}""", """{"type":"monthly","day":"first"}""", """{"type":"monthly"}""", """{"type":"monthly","day":"5"}""")) {
            assertTrue(odd, read(odd) is Repeat.Unknown)
        }
    }

    @Test fun unknownTypesSurvive() {
        val json = obj("""{"id":"r","version":1,"status":"active","title":"t","enabled":true,"when":{"type":"sunrise","offset":-5,"deep":{"a":[1,null]}},
            "how":{"type":"light","color":"red"},"repeat":{"type":"lunar"},"skip_date":null,"prompt":null,"created_at":1,"updated_at":2}""")
        val rule = Wire.ruleFromJson(json)
        assertTrue(rule.`when` is When.Unknown && rule.how is How.Unknown && rule.repeat is Repeat.Unknown)
        assertEquals(json, Wire.ruleToJson(rule))
    }

    @Test fun knownTypesThatMakeNoSenseAreKeptAndNotGuessed() {
        for (odd in listOf("""{"type":"time","at":"24:00"}""", """{"type":"time"}""", """{"type":"interval","every_min":60,"during":"watch"}""",
            """{"type":"sleep","after_min":480,"not_before":"09:00","not_after":"06:00"}""", """{"type":"interval","every_min":0}""", """{"type":5}""", """[1]""", """"time"""")) {
            val json = JsonObject(obj(wire) + ("when" to Json.parseToJsonElement(odd)))
            val rule = Wire.ruleFromJson(json)
            assertEquals(odd, When.Unknown(json.getValue("when")), rule.`when`)
            assertEquals(json, Wire.ruleToJson(rule))
        }
    }

    @Test fun oneOddFieldDoesNotCostTheRule() {
        val rule = Wire.ruleFromJson(obj("""{"id":"r","version":"four","title":7,"enabled":"yes","when":{"type":"time","at":"06:30","sound":"loud"},"how":{"type":"alarm"},"repeat":{"type":"daily"},"skip_date":"tomorrow","new":{}}"""))
        assertEquals(Rule("r", title = "", `when` = When.Time("06:30"), how = How.Alarm()), rule)
        val waiting = Wire.ruleFromJson(obj("""{"id":"r","status":"waiting","title":"Wake me","when":null,"how":null,"repeat":{"type":"weekdays"},"prompt":"Wake me"}"""))
        assertEquals(RuleStatus.WAITING, waiting.status)
        assertNull(waiting.`when`)
    }

    // Phone to server

    @Test fun encodes() {
        assertEquals(obj("""{"type":"hello","proto":1,"app":"0.1.0","rev":41,"tz":"Asia/Kolkata","permissions":{"usage":true,"calendar":false}}"""),
            sent(ToServer.Hello("0.1.0", 41, "Asia/Kolkata", mapOf("usage" to true, "calendar" to false))))
        assertEquals(obj("""{"type":"op","op_id":"o_1","at":5,"op":"rule.create","data":{"id":"r","prompt":"p","repeat":{"type":"daily"}}}"""),
            sent(Wire.op("o_1", 5, "rule.create", buildJsonObject { put("id", "r"); put("prompt", "p"); put("repeat", Wire.repeatToJson(Repeat.Daily)) })))
        assertEquals(obj("""{"type":"armed","rev":42,"sleep_start":null,"rules":[{"id":"r","version":4,"next_at":7,"date":"2026-12-14","note":null},{"id":"s","version":1,"next_at":null,"date":null,"note":"off"}]}"""),
            sent(ToServer.Armed(42, null, listOf(ToServer.Armed.Rule("r", 4, Next(7, day("2026-12-14"))), ToServer.Armed.Rule("s", 1, Next(null, null, "off"))))))
        assertEquals(obj("""{"type":"fired","id":"f_1","rule_id":"r","at":9,"date":"2026-12-14","result":"suppressed","reason":"already_up"}"""),
            sent(ToServer.Fired("f_1", "r", 9, "2026-12-14", "suppressed", "already_up")))
        assertEquals(obj("""{"type":"calendar","read_at":1,"from":"2026-12-13","to":"2026-12-20","events":[{"id":"e","title":"Ü","start":2,"end":3,"all_day":true,"declined":false,"calendar":null}]}"""),
            sent(ToServer.Calendar(1, "2026-12-13", "2026-12-20", listOf(CalendarEvent("e", "Ü", 2, 3, allDay = true)))))
        val facts = DayFacts(true, 5, unlocks = 2, firstUnlock = 1, apps = listOf(DayFacts.AppDay("p", "P", 5, 1, 4)), sessions = listOf(DayFacts.Session(1, 2, listOf(DayFacts.SessionApp("p", 1)))))
        val data = sent(ToServer.Day("2026-12-13", facts)).getValue("data").jsonObject
        assertEquals(setOf("final", "screen_ms", "hours_ms", "unlocks", "first_unlock", "last_lock", "first_30_min_ms", "apps", "sessions"), data.keys)
        assertEquals(JsonNull, data["last_lock"])
        assertEquals(facts, Wire.json.decodeFromJsonElement(DayFacts.serializer(), data))
    }

    // Server to phone

    @Test fun decodes() {
        assertEquals(ToPhone.Welcome(1, 5, "Pixel 9"), Wire.decode("""{"type":"welcome","proto":1,"now":5,"device":{"id":"d_1","name":"Pixel 9"},"extra":1}"""))
        assertEquals(ToPhone.Status(true, "Claude", 5, listOf(ToPhone.Status.Laptop("d", "My laptop", null))),
            Wire.decode("""{"type":"status","agent":{"connected":true,"name":"Claude","last_seen":5},"laptops":[{"id":"d","name":"My laptop","last_seen":null},7]}"""))
        assertEquals(ToPhone.Laptop(listOf(Interval(1, 2), Interval(4, 4))), Wire.decode("""{"type":"laptop","intervals":[[1,2],[3],[4,4],[6,5],"x",[7,"8"]]}"""))
        assertEquals(ToPhone.RoutineChanged("2026-12-13", null), Wire.decode("""{"type":"routine","date":"2026-12-13","routine":null}"""))
        assertEquals(ToPhone.Ack("o", false, "gone", "It was deleted"), Wire.decode("""{"type":"ack","op_id":"o","ok":false,"error":"gone","message":"It was deleted"}"""))
        assertEquals(ToPhone.Ack("o", true, null, null), Wire.decode("""{"type":"ack","op_id":"o","ok":true}"""))
        assertEquals(ToPhone.Request("day", "2026-12-13"), Wire.decode("""{"type":"request","what":"day","date":"2026-12-13"}"""))
        assertEquals(ToPhone.Request("calendar", null), Wire.decode("""{"type":"request","what":"calendar"}"""))
        assertEquals(ToPhone.Failed("too_big", "Too big"), Wire.decode("""{"type":"error","error":"too_big","message":"Too big"}"""))
    }

    @Test fun decodesSettings() {
        assertEquals(ToPhone.SettingsChanged(Settings(null, false, true, true)), Wire.decode("""{"type":"settings","settings":{"calendar_check":null,"daily_summary":false,"sync_problems":true,"weekly_report":true}}"""))
        assertEquals(ToPhone.SettingsChanged(Settings()), Wire.decode("""{"type":"settings","settings":{"calendar_check":"later","daily_summary":3}}"""))
    }

    @Test fun decodesRulesAndLeavesOutWhatIsNone() {
        val message = Wire.decode("""{"type":"rules","rev":42,"rules":[$wire,{"title":"no id"},7,{"id":"x","when":{"type":"sunrise"},"how":{"type":"alarm"},"repeat":{"type":"daily"},"status":"active"}]}""")
        assertEquals(42L, (message as ToPhone.Rules).rev)
        assertEquals(listOf("r_8f3k2m", "x"), message.rules.map { it.id })
        assertEquals("no list isn't an empty list", ToPhone.Ignored, Wire.decode("""{"type":"rules","rev":42}"""))
        assertEquals(ToPhone.Rules(1, emptyList()), Wire.decode("""{"type":"rules","rev":1,"rules":[]}"""))
    }

    @Test fun decodesARoutine() {
        val message = Wire.decode("""{"type":"routine","date":"2026-12-13","routine":{"sorted_at":1,"blocks":[
            {"id":"b","from":1,"to":2,"title":"Gym","detail":null,"kind":"teleport","split":{"productive":0,"personal":15,"wasted":9},"apps":null,"plan":{"title":"Gym","result":"moved"},"habit":"Gym","by":"user"}],
            "totals":{"productive":275,"personal":240,"wasted":126},"corrections":[{"id":"c","from":1,"to":2,"title":"Lunch","category":"personal","at":3}]}}""") as ToPhone.RoutineChanged
        val block = message.routine!!.blocks.single()
        assertEquals("a kind from the future", BlockKind.OTHER, block.kind)
        assertEquals(Routine.Plan("Gym", Routine.Result.MOVED), block.plan)
        assertEquals(Routine.By.USER, block.by)
        assertEquals(Category.PERSONAL, message.routine.corrections.single().category)
        val bare = Wire.decode("""{"type":"routine","date":"2026-12-13","routine":{"sorted_at":1,"blocks":[]}}""")
        assertEquals("totals aren't needed", ToPhone.RoutineChanged("2026-12-13", Routine(1, emptyList())), bare)
    }

    @Test fun nonsenseIsIgnored() {
        val deep = "[".repeat(200_000)
        for (text in listOf("", "pong", "null", "7", "[]", "{", "{}", """{"type":null}""", """{"type":"later"}""", """{"type":"welcome"}""", """{"type":"ack","op_id":"o"}""", """{"type":"rules","rev":"1","rules":[]}""",
            """{"type":"routine","date":"2026-13-01","routine":null}""", """{"type":"routine","date":"2026-12-01","routine":{"blocks":7}}""", "\u0000", deep, """{"type":"rules","rev":1,"rules":$deep""")) {
            assertEquals(text.take(60), ToPhone.Ignored, Wire.decode(text))
        }
    }

    @Test fun appChoices() {
        assertEquals("unknown words are left out", ToPhone.Apps(mapOf("yt" to Category.WASTED, "doc" to Category.PRODUCTIVE)),
            Wire.decode("""{"type":"apps","categories":{"yt":"wasted","doc":"productive","a":"depends","b":"educational","c":7,"d":null,"e":"Wasted"}}"""))
        assertEquals(ToPhone.Apps(emptyMap()), Wire.decode("""{"type":"apps","categories":{}}"""))
        assertEquals("no choices isn't the same as none known", ToPhone.Ignored, Wire.decode("""{"type":"apps"}"""))
        assertEquals(ToPhone.Ignored, Wire.decode("""{"type":"apps","categories":["yt"]}"""))
        assertEquals(obj("""{"type":"op","op_id":"o_1","at":5,"op":"app.category","data":{"pkg":"yt","name":"YouTube","category":"wasted"}}"""), sent(Wire.appCategory("o_1", 5, "yt", "YouTube", Category.WASTED)))
        assertEquals(JsonPrimitive("depends"), Wire.appCategory("o_1", 5, "yt", "YouTube", null).data["category"])
    }

    @Test fun pendingAppChoicesOnTop() {
        val known = mapOf("yt" to Category.WASTED, "wa" to Category.PERSONAL)
        fun choose(pkg: String, category: Category?) = Wire.appCategory("o", 5, pkg, "App", category)
        assertEquals(known, Wire.applyPendingApps(known, emptyList()))
        assertEquals(mapOf("yt" to Category.PRODUCTIVE, "doc" to Category.PRODUCTIVE), Wire.applyPendingApps(known, listOf(choose("yt", null), choose("wa", null), choose("doc", Category.PRODUCTIVE), choose("yt", Category.PRODUCTIVE))))
        val odd = listOf(op("app.category"), op("app.category", "pkg" to JsonPrimitive("yt")), op("app.category", "pkg" to JsonPrimitive("yt"), "category" to JsonPrimitive("fun")),
            op("rule.delete", "id" to JsonPrimitive("yt"), "pkg" to JsonPrimitive("yt"), "category" to JsonPrimitive("depends")))
        assertEquals("broken ones and others do nothing", known, Wire.applyPendingApps(known, odd))
        val rules = listOf(rule(When.Time("06:30")))
        assertEquals(rules, Wire.applyPending(rules, listOf(choose("r", null))))
    }

    // Pending

    private fun op(name: String, vararg data: Pair<String, kotlinx.serialization.json.JsonElement>) = Wire.op("o", 50, name, JsonObject(data.toMap()))
    private val id = "id" to JsonPrimitive("r")

    @Test fun pendingOpsOnTop() {
        val rules = listOf(rule(When.Time("06:30"), skip = "2026-12-14"), rule(When.Time("08:00"), id = "other"))
        fun apply(vararg ops: ToServer.Op) = Wire.applyPending(rules, ops.toList())
        assertEquals(rules, apply())
        assertEquals(false, apply(op("rule.enable", id, "enabled" to JsonPrimitive(false)))[0].enabled)
        val repeated = apply(op("rule.repeat", id, "repeat" to Wire.repeatToJson(Repeat.Weekdays)))[0]
        assertEquals(Repeat.Weekdays, repeated.repeat)
        assertNull("changing the days clears the skip", repeated.skipDate)
        assertNull(apply(op("rule.skip", id, "skip_date" to JsonNull))[0].skipDate)
        assertEquals("2026-12-15", apply(op("rule.skip", id, "skip_date" to JsonPrimitive("2026-12-15")))[0].skipDate)
        assertEquals(listOf("other"), apply(op("rule.delete", id)).map { it.id })
        assertEquals("the order counts", listOf("other"), apply(op("rule.enable", id, "enabled" to JsonPrimitive(false)), op("rule.delete", id), op("rule.enable", id, "enabled" to JsonPrimitive(true))).map { it.id })
        assertEquals("the rest is left alone", rules[1], apply(op("rule.enable", id, "enabled" to JsonPrimitive(false)))[1])
    }

    @Test fun pendingRuleThatTheServerDoesNotHaveYet() {
        val create = op("rule.create", "id" to JsonPrimitive("new"), "prompt" to JsonPrimitive("Wake me\nat 7"), "repeat" to Wire.repeatToJson(Repeat.Weekdays))
        val made = Wire.applyPending(emptyList(), listOf(create)).single()
        assertEquals(Rule("new", status = RuleStatus.WAITING, title = "Wake me at 7", repeat = Repeat.Weekdays, prompt = "Wake me\nat 7", createdAt = 50, updatedAt = 50), made)
        val answered = rule(When.Time("07:00"), id = "new")
        assertEquals("the server already has it", listOf(answered), Wire.applyPending(listOf(answered), listOf(create)))
        val long = op("rule.create", "id" to JsonPrimitive("new"), "prompt" to JsonPrimitive("a".repeat(500)))
        assertEquals("a".repeat(79) + "…", Wire.applyPending(emptyList(), listOf(long)).single().title)
    }

    @Test fun brokenPendingOpsDoNothing() {
        val rules = listOf(rule(When.Time("06:30"), skip = "2026-12-14"))
        val ops = listOf(op("rule.enable"), op("rule.enable", id), op("rule.enable", id, "enabled" to JsonPrimitive("maybe")), op("rule.repeat", id), op("rule.skip", id), op("rule.skip", id, "skip_date" to JsonPrimitive("soon")),
            op("rule.explode", id), op("settings.set", "daily_summary" to JsonPrimitive(true)), op("rule.enable", "id" to JsonPrimitive("gone"), "enabled" to JsonPrimitive(true)))
        assertEquals(rules, Wire.applyPending(rules, ops))
    }

    // Pairing

    @Test fun pairLink() {
        assertEquals(PairLink("https://clockit.example.workers.dev", "aB3_-"), PairLink.parse("clockit://pair?v=1&u=https%3A%2F%2Fclockit.example.workers.dev&s=aB3_-"))
        assertEquals("an unescaped address, and any order", PairLink("https://a.dev", "x"), PairLink.parse(" clockit://pair?s=x&u=https://a.dev/&v=1&new=1\n"))
        for (bad in listOf("", "https://a.dev", "clockit://pair", "clockit://pair?v=2&u=https%3A%2F%2Fa.dev&s=x", "clockit://pair?v=1&u=http%3A%2F%2Fa.dev&s=x", "clockit://pair?v=1&u=a.dev&s=x",
            "clockit://pair?v=1&u=https%3A%2F%2Fa.dev", "clockit://pair?v=1&u=https%3A%2F%2Fa.dev&s=", "clockit://pair?v=1&u=https%3A%2F%2Fa.dev&s=a%20b", "clockit://pair?v=1&u=%zz&s=x",
            "clockit://pair?v=1&u=https%3A%2F%2Fa.dev&u=https%3A%2F%2Fb.dev&s=x", "clockit://other?v=1&u=https%3A%2F%2Fa.dev&s=x")) assertNull(bad, PairLink.parse(bad))
        val local = "clockit://pair?v=1&u=http%3A%2F%2F10.0.2.2%3A8787&s=x"
        assertNull(PairLink.parse(local))
        assertEquals("http://10.0.2.2:8787", PairLink.parse(local, allowLocal = true)?.server)
    }

    @Test fun origins() {
        val server = "https://clockit.example.workers.dev"
        for (typed in listOf("clockit.example.workers.dev", " https://clockit.example.workers.dev/ ", "HTTPS://Clockit.Example.workers.dev/setup?x=1#y", "clockit.example.workers.dev:443", "clockit.example.workers.dev/mcp")) assertEquals(typed, server, PairLink.origin(typed))
        assertEquals("https://a.dev:8443", PairLink.origin("a.dev:8443"))
        assertEquals("https://192.168.1.5:8443", PairLink.origin("192.168.1.5:8443"))
        for (bad in listOf("", " ", "clockit", "localhost", "http://a.dev", "http://localhost:8787", "ftp://a.dev", "https://", "https://a b.dev", "https://user:pass@a.dev", "https://user@a.dev", "a..dev", "-a.dev", "a.dev:0", "a.dev:99999", "a.dev:x", "a.dev:", "1.2.3", "1.2.3.400", "https://[::1]", "javascript:alert(1)", "ünicode.dev")) {
            assertNull(bad, PairLink.origin(bad))
        }
        assertEquals("http://localhost:8787", PairLink.origin("localhost:8787", allowLocal = true))
        assertEquals("http://10.0.2.2:8787", PairLink.origin("http://10.0.2.2:8787/", allowLocal = true))
        assertNull("only this machine", PairLink.origin("http://192.168.1.5:8787", allowLocal = true))
    }

    // Validator

    private fun problems(whenPart: String = """{"type":"time","at":"07:00"}""", how: String = """{"type":"alarm"}""", repeat: String = """{"type":"daily"}""") =
        (Validate.rule(obj("""{"when":$whenPart,"how":$how,"repeat":$repeat}""")) as? Validate.Result.Bad)?.problems.orEmpty()

    @Test fun saysWhatIsWrong() {
        assertEquals(emptyList<String>(), problems())
        assertEquals(listOf("when.at must be a 24-hour clock time with two digits each, like 07:00."), problems("""{"type":"time","at":"7:00"}"""))
        assertEquals(listOf("when.after_min must be a whole number from 60 to 960."), problems("""{"type":"sleep","after_min":961}"""))
        assertEquals(listOf("when.type must be one of time, sleep, event, interval, window."), problems("""{"type":"sunrise"}"""))
        assertEquals(listOf("when is missing.", "how.snooze_min must be a whole number from 1 to 60.", "repeat.days needs at least one day."),
            problems("null", """{"type":"alarm","snooze_min":0}""", """{"type":"days","days":[]}"""))
        assertEquals(listOf("Mute only goes with a window."), problems(how = """{"type":"mute"}"""))
        assertEquals(listOf("how.message can have at most 200 characters."), problems(how = """{"type":"notify","message":"${"a".repeat(201)}"}"""))
        assertEquals("exactly the limits", emptyList<String>(), problems("""{"type":"interval","every_min":1440,"during":"phone"}""", """{"type":"notify","message":"${"a".repeat(200)}","again_every_min":240,"until":"dismissed"}"""))
    }

    @Test fun validatesRulesInKotlin() {
        assertTrue(Validate.rule(rule(When.Time("06:30"))) is Validate.Result.Good)
        assertTrue(Validate.rule(rule(When.Time("06:3"))) is Validate.Result.Bad)
        assertNull(Validate.repeat(Repeat.Monthly(null)))
        assertEquals("repeat.date must be a real date like 2026-12-14.", Validate.repeat(Repeat.Once("2027-02-30")))
        assertEquals("Write what you want first.", Validate.prompt("  "))
        assertNull(Validate.prompt("a".repeat(1000)))
        assertEquals("That is too long. 1000 characters is the most.", Validate.prompt("a".repeat(1001)))
    }
}
