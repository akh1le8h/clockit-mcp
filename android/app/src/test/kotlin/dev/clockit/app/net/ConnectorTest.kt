package dev.clockit.app.net

import dev.clockit.app.Phone
import dev.clockit.app.alarm
import dev.clockit.app.at
import dev.clockit.app.data.Account
import dev.clockit.app.data.AppChoices
import dev.clockit.app.data.Store
import dev.clockit.app.eventually
import dev.clockit.app.history
import dev.clockit.app.phone.DayKeeper
import dev.clockit.app.phone.PhoneCalendar
import dev.clockit.app.prefs
import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
class ConnectorTest {
    private val server = MockWebServer()
    private val phone = Phone()
    private val prefs = prefs()
    private val history = history()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tooOld = 0
    private var reading: PhoneCalendar.Reading? = null
    private var allowed = mapOf("usage" to true)
    private val days = DayKeeper(history, phone.store, phone.device, { _, _ -> null }, { emptySet() }, { it })
    private val choices = AppChoices(history, phone.store) { "Name of $it" }
    private val sync = Sync(phone.store, history, prefs, phone.scheduler, days, choices, { reading }, { allowed }, phone.device, "0.1.0", 5)
    private val connector = Connector(Http.client(), prefs, sync, phone.scheduler.changes, scope, onTooOld = { tooOld++ }, pongWithin = 300)

    @Before fun start() = runBlocking {
        server.start()
        prefs.pair(Account("http://localhost:${server.port}", "ckd_key"))
        phone.store.setPaired()
    }

    @After fun stop() {
        connector.stop()
        scope.cancel()
        server.close()
    }

    /** The server's end of a socket. */
    private inner class Line(private val hello: List<String> = listOf(WELCOME), private val acks: Boolean = true, private val pongs: Boolean = true, private val news: String? = null) : WebSocketListener() {
        val heard = CopyOnWriteArrayList<JsonObject>()
        @Volatile var socket: WebSocket? = null
        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text == "ping") { if (pongs) webSocket.send("pong"); return }
            val message = Store.parse(text)
            heard += message
            if (type(message) == "hello") hello.forEach(webSocket::send)
            val id = when (type(message)) { "op" -> message.text("op_id"); "fired" -> message.text("id"); "day" -> "day:" + message.text("date"); else -> return }
            // Like the server: first the new list, then the acknowledgement.
            if (type(message) == "op") news?.let(webSocket::send)
            if (acks) webSocket.send("""{"type":"ack","op_id":"$id","ok":true}""")
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
        fun types() = heard.map(::type)
        fun last(kind: String) = heard.last { type(it) == kind }
    }

    private fun type(message: JsonObject) = message.text("type")
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun expect(line: Line) = line.also { server.enqueue(MockResponse.Builder().webSocketUpgrade(it).build()) }
    private fun rules(rev: Int, vararg ids: String, version: Int = 1, enabled: Boolean = true) = buildJsonObject {
        put("type", "rules")
        put("rev", rev)
        put("rules", JsonArray(ids.map { Wire.ruleToJson(alarm(it, version = version, enabled = enabled)) }))
    }.toString()

    @Test fun `hello, rules, and what will ring`() = runBlocking {
        val line = expect(Line(listOf(WELCOME, rules(7, "a"), """{"type":"laptop","intervals":[[1000,2000]]}""")))
        connector.start()
        eventually("armed") { line.heard.any { type(it) == "armed" && it.text("rev") == "7" } }
        assertEquals("hello", line.types().first())
        val request = server.takeRequest()
        assertEquals("/api/ws", request.target)
        assertEquals("Bearer ckd_key", request.headers["Authorization"])
        val hello = line.heard.first()
        assertEquals("Asia/Kolkata", hello.text("tz"))
        assertEquals("-1", hello.text("rev"))
        val rule = line.last("armed").getValue("rules").jsonArray.single().jsonObject
        assertEquals("a", rule.text("id"))
        assertEquals(at("2026-12-14T07:00").toString(), rule.text("next_at"))
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        eventually("connected") { connector.connected.value }
        assertEquals(phone.device.now, prefs.link.first().lastSync)
    }

    @Test fun `ops go out once and disappear when acknowledged`() = runBlocking {
        phone.store.replaceRules(7, listOf(alarm("a")))
        val line = expect(Line(news = rules(8, "a", version = 2, enabled = false)))
        connector.start()
        eventually("connected") { connector.connected.value }
        phone.store.queueOp("rule.enable", buildJsonObject { put("id", "a"); put("enabled", false) })
        phone.scheduler.rearm()
        eventually("acknowledged") { phone.store.dao.outbox().isEmpty() }
        assertEquals(1, line.types().count { it == "op" })
        assertFalse(phone.store.rules()[0].enabled)
        eventually("armed says off") { line.last("armed").getValue("rules").jsonArray[0].jsonObject.text("note") == "off" }
    }

    @Test fun `a permission that changes is told on the same connection`() = runBlocking {
        val line = expect(Line())
        connector.start()
        eventually("connected") { connector.connected.value }
        allowed = mapOf("usage" to true, "alarm_sound" to false)
        phone.scheduler.rearm()
        eventually("told") { line.types().count { it == "hello" } == 2 }
        assertEquals("false", line.last("hello").getValue("permissions").jsonObject.text("alarm_sound"))
        phone.scheduler.rearm()
        kotlinx.coroutines.delay(300)
        assertEquals("only once", 2, line.types().count { it == "hello" })
        assertEquals(1, server.requestCount)
    }

    @Test fun `what wasn't acknowledged is sent again on the next connection`() = runBlocking {
        phone.store.queueFired("a", 5, "2026-12-14", "rang")
        phone.store.queueDay("2026-12-13")
        history.dao().putDay(dev.clockit.app.data.DayRecord("2026-12-13", Wire.json.encodeToString(DayFacts.serializer(), DayFacts(final = true)), true))
        val deaf = expect(Line(acks = false))
        val good = expect(Line())
        connector.start()
        eventually("first try") { "day" in deaf.types() && "fired" in deaf.types() }
        assertEquals(2, phone.store.dao.outbox().size)
        deaf.socket!!.close(1001, "going away")
        eventually("second try") { phone.store.dao.outbox().isEmpty() }
        assertEquals(deaf.last("fired").text("id"), good.last("fired").text("id"))
    }

    @Test fun `it comes back after the connection broke`() = runBlocking {
        val first = expect(Line())
        val second = expect(Line())
        connector.start()
        eventually("connected") { connector.connected.value }
        first.socket!!.close(1011, "broke")
        eventually("connected again") { second.types().contains("armed") && connector.connected.value }
    }

    @Test fun `a socket that no longer answers is given up`() = runBlocking {
        expect(Line(pongs = false))
        val second = expect(Line())
        connector.start()
        eventually("connected") { connector.connected.value }
        // The network has changed, for example.
        connector.poke()
        eventually("connected again") { "armed" in second.types() && connector.connected.value }
        connector.poke()
        kotlinx.coroutines.delay(600)
        assertTrue("this one answers", connector.connected.value)
    }

    @Test fun `a phone the server no longer knows keeps its alarms and stops asking`() = runBlocking {
        val line = expect(Line(listOf(WELCOME, rules(7, "a"))))
        connector.start()
        eventually("armed") { phone.alarms.rule("a") != null }
        line.socket!!.close(4401, "gone")
        eventually("rejected") { prefs.rejected() && !connector.connected.value }
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("a")!!.at)
        assertEquals(1, phone.store.rules().size)
        phone.until("2026-12-14T07:00")
        assertEquals(1, phone.ringer.ringing.size)
        val asked = server.requestCount
        connector.start()
        assertFalse(connector.syncOnce())
        assertEquals(asked, server.requestCount)
    }

    @Test fun `an old app is told so`() = runBlocking {
        val line = expect(Line(emptyList()))
        connector.start()
        eventually("hello") { "hello" in line.types() }
        line.socket!!.close(4426, "too old")
        eventually("told") { tooOld == 1 }
        assertFalse(prefs.rejected())
        server.enqueue(MockResponse.Builder().code(426).build())
        assertFalse(connector.syncOnce())
        assertEquals("not again and again", 1, tooOld)
    }

    @Test fun `the calendar is read when the server asks`() = runBlocking {
        val line = expect(Line())
        connector.start()
        eventually("connected") { connector.connected.value }
        reading = PhoneCalendar.Reading(5, "2026-12-14", "2026-12-27", listOf(CalendarEvent("1", "Standup", 10, 20)))
        line.socket!!.send("""{"type":"request","what":"calendar"}""")
        eventually("calendar") { "calendar" in line.types() }
        assertEquals("Standup", line.last("calendar").getValue("events").jsonArray[0].jsonObject.text("title"))
        reading = null
    }

    @Test fun `routines, settings and status are kept`() = runBlocking {
        val routine = """{"sorted_at":1,"blocks":[],"totals":{"productive":1,"personal":2,"wasted":3}}"""
        expect(Line(listOf(
            WELCOME, """{"type":"routine","date":"2026-12-13","routine":$routine}""",
            """{"type":"settings","settings":{"calendar_check":null,"daily_summary":false,"sync_problems":true,"weekly_report":true}}""",
            """{"type":"status","agent":{"connected":true,"name":"x","last_seen":5},"laptops":[{"id":"d_1","name":"My laptop","last_seen":6}]}""",
            """{"type":"something new"}""",
        )))
        connector.start()
        eventually("status") { prefs.link.first().status.laptops.isNotEmpty() }
        assertTrue(prefs.link.first().status.agentConnected)
        assertNull(phone.store.settings().calendarCheck)
        assertEquals(3, Sync.routine(history.dao().routine("2026-12-13")!!)!!.totals.wasted)
    }

    @Test fun `after an update of the app the rules are fetched anew`() = runBlocking {
        phone.store.replaceRules(7, listOf(alarm("a")), build = 5)
        assertEquals("7", Store.parse(sync.hello()).text("rev"))
        phone.store.replaceRules(7, listOf(alarm("a")), build = 4)
        assertEquals("-1", Store.parse(sync.hello()).text("rev"))
    }

    @Test fun `late laptop activity can make a sleep alarm earlier`() = runBlocking {
        phone.device.now = at("2026-12-13T23:59")
        phone.sources.phone = emptyList()
        phone.rules(alarm("s", whenPart = dev.clockit.core.When.Sleep(480, "06:00", "09:00")))
        assertEquals(at("2026-12-14T09:00"), phone.alarms.rule("s")!!.at)
        sync.receive(listOf(Wire.decode("""{"type":"laptop","intervals":[[${at("2026-12-13T20:00")},${at("2026-12-13T22:30")}]]}""")), Sync.Session())
        assertEquals(at("2026-12-14T06:30"), phone.alarms.rule("s")!!.at)
    }

    // What apps count as

    private fun apps(vararg choices: Pair<String, String>) = """{"type":"apps","categories":{${choices.joinToString(",") { (pkg, category) -> "\"$pkg\":\"$category\"" }}}}"""
    private suspend fun said() = phone.store.waitingAppCategories().associate { op -> op.data.text("pkg") to op.data.text("category") }
    private suspend fun hear(message: String) = sync.receive(listOf(Wire.decode(message)), Sync.Session())

    @Test fun `a new server gets the choices, and the phone's wins`() = runBlocking {
        // Made without any server.
        choices.set("video", "Video", Category.WASTED)
        choices.set("chat", "Chat", Category.PERSONAL)
        phone.store.forgetServer(keepRules = false)
        assertEquals("unpairing keeps them", 2, choices.all().size)
        phone.store.setPaired()

        hear(apps("video" to "personal", "docs" to "productive"))
        assertEquals(mapOf("video" to Category.WASTED, "chat" to Category.PERSONAL, "docs" to Category.PRODUCTIVE), choices.all())
        assertEquals(mapOf("video" to "wasted", "chat" to "personal"), said())
        assertEquals("Name of video", phone.store.waitingAppCategories().first { it.data.text("pkg") == "video" }.data.text("name"))

        // From now on the server's list counts, with what it hasn't confirmed on top.
        hear(apps("docs" to "personal", "chat" to "personal"))
        assertEquals(mapOf("video" to Category.WASTED, "chat" to Category.PERSONAL, "docs" to Category.PERSONAL), choices.all())
        phone.store.waitingAppCategories().forEach { phone.store.acknowledged(it.opId) }
        hear(apps("docs" to "personal"))
        assertEquals(mapOf("docs" to Category.PERSONAL), choices.all())
        assertTrue(said().isEmpty())
    }

    @Test fun `a reinstalled phone gets the server's choices`() = runBlocking {
        hear(apps("video" to "wasted"))
        assertEquals(mapOf("video" to Category.WASTED), choices.all())
        assertTrue(said().isEmpty())
    }

    @Test fun `only the last choice for an app waits, and depends takes it away`() = runBlocking {
        hear(apps("video" to "wasted"))
        choices.set("video", "Video", Category.PRODUCTIVE)
        choices.set("video", "Video", null)
        choices.set("other", "Other", Category.WASTED)
        assertTrue(choices.all().isEmpty())
        assertEquals(mapOf("video" to "depends"), said())
        hear(apps("video" to "wasted"))
        assertTrue(choices.all().isEmpty())
    }

    @Test fun `a server that doesn't know choices leaves them on the phone, and gets them after its update`() = runBlocking {
        hear(apps())
        choices.set("video", "Video", Category.WASTED)
        val op = phone.store.waitingAppCategories().single().opId
        hear("""{"type":"ack","op_id":"$op","ok":false,"error":"unknown_op","message":"This server doesn't know that op."}""")
        assertTrue(said().isEmpty())
        assertEquals(mapOf("video" to Category.WASTED), choices.all())
        hear(apps())
        assertEquals(mapOf("video" to Category.WASTED), choices.all())
        assertEquals(mapOf("video" to "wasted"), said())
    }

    // Over HTTPS

    private fun answer(vararg messages: String) =
        server.enqueue(MockResponse.Builder().code(200).body(messages.joinToString(",", """{"messages":[""", "]}")).build())

    private fun posted(): List<JsonObject> = Store.parse(server.takeRequest().body!!.utf8()).getValue("messages").jsonArray.map { it.jsonObject }

    @Test fun `one round over HTTPS tells the server about new rules at once`() = runBlocking {
        phone.store.queueFired("a", 5, "2026-12-14", "rang")
        val id = phone.store.dao.outbox()[0].opId
        answer(WELCOME, rules(8, "b"), """{"type":"ack","op_id":"$id","ok":true}""")
        answer(WELCOME)
        assertTrue(connector.syncOnce())
        val first = posted()
        assertEquals("hello", type(first[0]))
        assertTrue(first.any { type(it) == "fired" })
        val second = posted()
        assertEquals("hello", type(second[0]))
        assertEquals("8", second.last { type(it) == "armed" }.text("rev"))
        assertTrue(second.none { type(it) == "fired" })
        assertTrue(phone.store.dao.outbox().isEmpty())
        assertEquals(at("2026-12-14T07:00"), phone.alarms.rule("b")!!.at)
    }

    @Test fun `after a long time offline, what waits goes out in several rounds`() = runBlocking {
        val apps = List(300) { DayFacts.AppDay("com.example.app$it", "App number $it", 1_000) }
        // 45 kB each, so together more than the server takes at once.
        val dates = List(25) { "2026-11-%02d".format(it + 1) }
        for (date in dates) {
            history.dao().putDay(dev.clockit.app.data.DayRecord(date, Wire.json.encodeToString(DayFacts.serializer(), DayFacts(final = true, apps = apps)), true))
            phone.store.queueDay(date)
        }
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                val body = request.body!!.utf8()
                if (body.length > 1_000_000) return MockResponse.Builder().code(413).build()
                val acks = Store.parse(body).getValue("messages").jsonArray.map { it.jsonObject }.filter { type(it) == "day" }
                    .map { """{"type":"ack","op_id":"day:${it.text("date")}","ok":true}""" }
                return MockResponse.Builder().code(200).body((listOf(WELCOME) + acks).joinToString(",", """{"messages":[""", "]}")).build()
            }
        }
        assertTrue(connector.syncOnce())
        assertTrue(phone.store.dao.outbox().isEmpty())
        assertEquals("six days in a round", 5, server.requestCount)
    }

    @Test fun `what piled up offline goes out in portions`() = runBlocking {
        repeat(1000) { phone.store.queueFired("a", it.toLong(), "2026-12-14", "notified") }
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                val heard = Store.parse(request.body!!.utf8()).getValue("messages").jsonArray.map { it.jsonObject }
                if (heard.size > 1000) return MockResponse.Builder().code(400).build()
                val acks = heard.filter { type(it) == "fired" }.map { """{"type":"ack","op_id":"${it.text("id")}","ok":true}""" }
                return MockResponse.Builder().code(200).body((listOf(WELCOME) + acks).joinToString(",", """{"messages":[""", "]}")).build()
            }
        }
        assertTrue(connector.syncOnce())
        assertTrue(phone.store.dao.outbox().isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun `a reading of the calendar waits until it has arrived`() = runBlocking {
        prefs.setCalendarWaits(5)
        server.enqueue(MockResponse.Builder().code(500).build())
        assertFalse(connector.syncOnce())
        posted()
        assertEquals(5L, prefs.calendarWaits())
        answer(WELCOME)
        assertTrue(connector.syncOnce())
        assertTrue(posted().any { type(it) == "calendar" })
        assertNull(prefs.calendarWaits())
    }

    @Test fun `a failed round changes nothing`() = runBlocking {
        phone.store.replaceRules(7, listOf(alarm("a")))
        server.enqueue(MockResponse.Builder().code(500).build())
        assertFalse(connector.syncOnce())
        assertEquals(1, phone.store.rules().size)
        assertFalse(prefs.rejected())
        server.enqueue(MockResponse.Builder().code(401).build())
        assertFalse(connector.syncOnce())
        assertTrue(prefs.rejected())
        assertEquals(1, phone.store.rules().size)
    }

    @Test fun `waiting times double up to five minutes`() {
        val none = object : kotlin.random.Random() { override fun nextBits(bitCount: Int) = 0 }
        val backoff = Backoff(none)
        assertEquals(listOf<Long>(1, 2, 4, 8, 16, 32, 64, 128, 256, 300, 300).map { it * 1000 }, List(11) { backoff.next() })
        backoff.reset()
        assertEquals(1000L, backoff.next())
        val real = Backoff()
        repeat(50) { i -> assertTrue(real.next() in 750L..300_000L) }
    }

    private companion object { const val WELCOME = """{"type":"welcome","proto":1,"now":1,"device":{"id":"d_1","name":"Pixel 9"}}""" }
}
