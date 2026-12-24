package dev.clockit.app.together

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Process
import dev.clockit.app.ClockItApplication
import dev.clockit.app.Device
import dev.clockit.app.Screen
import dev.clockit.app.alarm.AlarmReceiver
import dev.clockit.app.context
import dev.clockit.app.eventually
import dev.clockit.app.phone.QrCode
import dev.clockit.core.Category
import dev.clockit.core.Repeat
import dev.clockit.core.Sum
import dev.clockit.core.Totals
import dev.clockit.core.Weekday
import dev.clockit.ui.Connection
import dev.clockit.ui.PairResult
import dev.clockit.ui.Permission
import dev.clockit.ui.RuleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Real time, in a time zone where it is between 21:00 and 22:00 now, so that "today" and "tomorrow" mean the same in every run. */
class EveningDevice : Device {
    private val zone: ZoneId = run {
        val ahead = Math.floorMod(21 - Instant.now().atZone(ZoneOffset.UTC).hour, 24).let { if (it > 12) it - 24 else it }
        // These names have their sign the other way round.
        ZoneId.of(if (ahead == 0) "Etc/GMT" else if (ahead > 0) "Etc/GMT-$ahead" else "Etc/GMT+${-ahead}")
    }

    override fun now() = System.currentTimeMillis()
    override fun zone() = zone
    override fun locked() = false
    override fun storageOpen() = true
}

/** The real app, except for the clock's zone and the Android Keystore, which exists only on a phone. */
class EveningApplication : ClockItApplication() {
    override fun device(): Device = EveningDevice()
    override fun seal() = dev.clockit.app.seal()
}

class EveningCalendar : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
        MatrixCursor(projection!!).apply { rows.forEach(::addRow) }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = error("never writes")
    override fun delete(uri: Uri, where: String?, args: Array<String>?): Int = error("never writes")
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int = error("never writes")
    companion object { var rows: List<Array<Any?>> = emptyList() }
}

/**
 * The app and the real server, with the owner at `/setup` and an agent. Runs in the CI job `together`, which starts the
 * server and gives its address in CLOCKIT_SERVER and the owner's password in CLOCKIT_OWNER_PASSWORD. Skipped without.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = EveningApplication::class)
class TogetherTest {
    private val server = System.getenv("CLOCKIT_SERVER")
    private val password = System.getenv("CLOCKIT_OWNER_PASSWORD")

    private val app get() = context() as EveningApplication
    private val graph get() = app.graph
    private val phone get() = graph.clockIt
    private val zone get() = graph.device.zone()
    private val today: LocalDate get() = graph.device.today()
    private val tomorrow get() = today.plusDays(1)
    private val yesterday get() = today.minusDays(1)
    private fun at(date: LocalDate, time: String) = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
    /** As the tools write times. */
    private fun local(at: Long?) = at?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).toString() }

    // What went wrong in each part, so that one run shows everything that doesn't fit.
    private val problems = ArrayList<String>()
    private suspend fun part(name: String, block: suspend () -> Unit) {
        try {
            block()
            println("fits: $name")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val where = e.stackTrace.find { it.fileName == "TogetherTest.kt" }?.lineNumber
            println("DOESN'T FIT: $name (line $where): $e")
            problems += "$name (line $where): $e"
        }
    }

    private fun row(id: String): RuleRow? = phone.rules.value.find { it.rule.id == id }
    private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.filter { it.alarmClockInfo != null }
    private fun state() = phone.connection.value.state

    /** What the agent sees of a rule. */
    private fun Agent.rule(id: String): JsonElement? = ask("list_rules").data.at("rules")!!.jsonArray.find { it.text("id") == id }

    /** The tool says the phone has it, and both name the same next time. */
    private fun has(answer: Agent.Answer): String {
        val id = answer.data.text("rule", "id")!!
        assertEquals(answer.text, "has_it", answer.data.text("phone"))
        assertTrue(answer.text, "The phone has it." in answer.text)
        val row = checkNotNull(row(id)) { "The phone doesn't show $id" }
        assertEquals("next time of $id", local(row.nextAt), answer.data.text("rule", "next"))
        assertEquals("note of $id", row.note, answer.data.text("rule", "note"))
        return id
    }

    /** Both sides work out by themselves what a day counts as. */
    private suspend fun agree(agent: Agent, date: LocalDate): Sum {
        val here = Totals.day(phone.days(date, date).first()[date], phone.routine(date).first().routine, phone.appCategories.value)
        val there = agent.ask("get_day", """{"date":"$date"}""").data.at("totals")!!
        assertEquals("$date", here, Sum(there.int("productive")!!, there.int("personal")!!, there.int("wasted")!!, there.int("depends")!!))
        return here
    }

    /** What the agent sees an app count as. */
    private fun Agent.category(date: LocalDate, app: String) =
        ask("get_day", """{"date":"$date"}""").data.at("phone", "apps")!!.jsonArray.find { it.text("name") == app }?.text("category")

    @Test fun `the app, the server, the owner and the agent`() = runBlocking {
        assumeNotNull("Runs in the CI job `together`", server, password)
        prepareThePhone()
        val address = URI(server!!)
        val line = Line(address.host, address.port)
        val browser = Browser(server)
        val owner = Owner(browser, password!!)
        owner.signIn()
        val agent = owner.allow("Test agent")
        graph.days.collect()

        part("a wrong code") {
            assertEquals(PairResult.BAD_CODE, phone.pair(line.address, "000000"))
            assertEquals(Connection.State.NOT_PAIRED, state())
        }
        part("pairing with the six digits") {
            assertEquals(PairResult.OK, phone.pair(line.address, owner.pairing().code))
            eventually("connected") { state() == Connection.State.CONNECTED }
            val status = agent.ask("get_status").data
            assertEquals("true", status.text("phone", "connected"))
            assertEquals(zone.id, status.text("time_zone"))
            assertEquals(today.toString(), status.text("now")!!.take(10))
            for ((name, on) in graph.permissions.forServer()) assertEquals(name, on.toString(), status.text("phone", "permissions", name))
            assertEquals("true", status.text("phone", "permissions", "alarm_sound"))
            alarmVolume(0)
            phone.refresh()
            eventually("the agent hears that alarms make no sound") { "only vibrate" in agent.ask("get_status").text }
            alarmVolume(5)
            phone.refresh()
            eventually("and that they do again") { "only vibrate" !in agent.ask("get_status").text }
            eventually("the phone knows about the agent") { phone.connection.value.agentConnected }
        }

        var event = ""
        part("a prompt waits for the agent, who fills it in") {
            val prompt = "Wake me an hour before my first event, but never before 6"
            event = phone.createRule(prompt, Repeat.Daily)
            eventually("the agent sees it") { agent.ask("get_status").data.text("waiting", 0, "id") == event }
            val seen = agent.ask("get_status")
            assertEquals(prompt, seen.data.text("waiting", 0, "prompt"))
            assertEquals("daily", seen.data.text("waiting", 0, "repeat", "type"))
            assertTrue(prompt in seen.text)
            assertEquals("waiting", row(event)!!.note)

            val answer = agent.ask(
                "update_rule",
                """{"id":"$event","title":"Before the first event","when":{"type":"event","before_min":60,"not_before":"06:00"},"how":{"type":"alarm"}}""",
            )
            assertEquals(event, has(answer))
            assertEquals(at(tomorrow, "08:30"), row(event)!!.nextAt)
            assertEquals("Before the first event", row(event)!!.rule.title)
            assertTrue(alarms().any { it.triggerAtMs == at(tomorrow, "08:30") })
            assertEquals(0, answer.data.at("waiting")!!.jsonArray.size)
        }

        var gym = ""
        part("rules the agent makes") {
            gym = has(agent.ask("create_rule", """{"title":"Gym","when":{"type":"time","at":"06:45"},"how":{"type":"alarm","snooze_min":5},"repeat":{"type":"daily"}}"""))
            assertEquals(at(tomorrow, "06:45"), row(gym)!!.nextAt)
            has(agent.ask("create_rule", """{"title":"Water","when":{"type":"interval","every_min":90,"during":"always","from":"09:00","to":"18:00"},"how":{"type":"notify","message":"Drink"},"repeat":{"type":"weekdays"}}"""))
            has(agent.ask("create_rule", """{"title":"Phone down","when":{"type":"time","at":"23:30"},"how":{"type":"notify","again_every_min":10,"until":"phone_locked"},"repeat":{"type":"daily"}}"""))
            has(agent.ask("create_rule", """{"title":"Breaks","when":{"type":"interval","every_min":45,"during":"laptop"},"how":{"type":"notify"},"repeat":{"type":"daily"}}"""))
            has(agent.ask("create_rule", """{"title":"Rent","when":{"type":"time","at":"10:00"},"how":{"type":"notify"},"repeat":{"type":"monthly","day":"last"}}"""))
            has(agent.ask("create_rule", """{"title":"Quiet","when":{"type":"window","from":"22:30","to":"07:00"},"how":{"type":"mute"},"repeat":{"type":"daily"}}"""))
        }
        part("the owner switches a rule off and on, changes its days, skips it") {
            phone.setEnabled(gym, false)
            eventually("off") { agent.rule(gym)!!.let { it.text("enabled") == "false" && it.text("note") == "off" } }
            phone.setEnabled(gym, true)
            eventually("on") { agent.rule(gym)!!.let { it.text("enabled") == "true" && it.text("next") == local(at(tomorrow, "06:45")) } }
            phone.setRepeat(gym, Repeat.Days(Weekday.entries))
            eventually("other days") { agent.rule(gym)!!.text("repeat", "type") == "days" }
            phone.setRepeat(gym, Repeat.Daily)
            phone.setSkipNext(gym, true)
            eventually("skipped") {
                agent.rule(gym)!!.let { it.text("skip_date") == tomorrow.toString() && it.text("next") == local(at(tomorrow.plusDays(1), "06:45")) }
            }
            assertEquals(at(tomorrow.plusDays(1), "06:45"), row(gym)!!.nextAt)
            phone.setSkipNext(gym, false)
            eventually("not skipped") { agent.rule(gym)!!.let { it.text("skip_date") == null && it.text("next") == local(at(tomorrow, "06:45")) } }
            has(agent.ask("skip_next", """{"id":"$gym"}"""))
            assertEquals(tomorrow.toString(), row(gym)!!.rule.skipDate)
            has(agent.ask("skip_next", """{"id":"$gym","skip":false}"""))
            eventually("nothing waits") { graph.store.dao.outbox().isEmpty() }
        }
        part("both can delete") {
            val one = has(agent.ask("create_rule", """{"title":"One","when":{"type":"time","at":"05:00"},"how":{"type":"alarm"},"repeat":{"type":"daily"}}"""))
            phone.deleteRule(one)
            eventually("the agent sees that it's gone") { agent.rule(one) == null }
            assertTrue(agent.call("update_rule", """{"id":"$one","enabled":false}""").error)
            val two = has(agent.ask("create_rule", """{"title":"Two","when":{"type":"time","at":"05:10"},"how":{"type":"alarm"},"repeat":{"type":"daily"}}"""))
            assertTrue(alarms().any { it.triggerAtMs == at(tomorrow, "05:10") })
            assertEquals("has_it", agent.ask("delete_rule", """{"id":"$two"}""").data.text("phone"))
            assertNull(row(two))
            assertTrue(alarms().none { it.triggerAtMs == at(tomorrow, "05:10") })
        }
        part("settings go both ways") {
            phone.setSettings(phone.settings.value.copy(calendarCheck = null, weeklyReport = true))
            eventually("the agent sees them") { agent.ask("get_status").data.at("settings")!!.let { it.at("calendar_check") == null && it.text("weekly_report") == "true" } }
            agent.ask("update_settings", """{"calendar_check":"21:45","daily_summary":false}""")
            eventually("the phone has them") { phone.settings.value.let { it.calendarCheck == "21:45" && !it.dailySummary && it.weeklyReport && it.syncProblems } }
        }

        part("today's screen time") {
            val facts = phone.days(today, today).first().getValue(today)
            assertEquals("measured", 30, (facts.screenMs / 60_000.0).let(Math::round).toInt())
            val seen = agent.ask("get_screen_time").data
            assertEquals(30, seen.int("minutes"))
            assertEquals("false", seen.text("final"))
            assertEquals(facts.unlocks, seen.int("unlocks"))
            assertEquals(local(facts.firstUnlock), seen.text("first_unlock"))
            assertEquals(local(facts.lastLock), seen.text("last_lock"))
            assertEquals("Chrome", seen.text("apps", 0, "name"))
            assertEquals(30, seen.int("minutes_by_hour", 19))
            assertEquals(30, agent.ask("get_screen_time", """{"app":"chrome"}""").data.int("minutes"))
        }
        part("yesterday, measured before the phone was paired") {
            val facts = phone.days(yesterday, yesterday).first().getValue(yesterday)
            assertTrue(facts.final)
            val seen = agent.ask("get_day", """{"date":"yesterday"}""").data
            assertEquals(yesterday.toString(), seen.text("date"))
            assertEquals("true", seen.text("phone", "final"))
            assertEquals(45, seen.int("phone", "screen_minutes"))
            assertEquals(facts.unlocks, seen.int("phone", "unlocks"))
            assertEquals(facts.sessions.size, seen.at("phone", "sessions")!!.jsonArray.size)
            assertEquals(local(facts.sessions[0].from), seen.text("phone", "sessions", 0, "from"))
            assertEquals(local(facts.sessions[0].to), seen.text("phone", "sessions", 0, "to"))
            assertEquals("YouTube", seen.text("phone", "sessions", 0, "apps", 0, "name"))
            assertEquals(45, agent.ask("get_screen_time", """{"period":"yesterday"}""").data.int("minutes"))
        }
        part("the calendar") {
            val seen = agent.ask("get_calendar").data
            assertEquals(listOf("Holiday", "Standup"), seen.at("events")!!.jsonArray.map { it.text("title") }.sortedBy { it })
            val standup = seen.at("events")!!.jsonArray.single { it.text("title") == "Standup" }
            assertEquals("${tomorrow}T09:30", standup.text("start"))
            assertEquals("Work", standup.text("calendar"))
            val holiday = seen.at("events")!!.jsonArray.single { it.text("title") == "Holiday" }
            assertEquals("true", holiday.text("all_day"))
            assertEquals(tomorrow.plusDays(2).toString(), holiday.text("start"))
            assertEquals(2, phone.calendar.first { it != null }!!.size)
        }
        part("yesterday's plans") {
            val seen = agent.ask("get_day", """{"date":"yesterday"}""")
            assertEquals(listOf("Dentist"), seen.data.at("calendar")!!.jsonArray.map { it.text("title") })
            assertEquals("${yesterday}T17:00", seen.data.text("calendar", 0, "start"))
            assertFalse(seen.text, "isn't known" in seen.text)
            assertEquals(listOf("Dentist"), phone.routine(yesterday).first().events.map { it.title })
        }
        part("what apps count as, without any routine") {
            assertEquals(Sum(depends = 45), agree(agent, yesterday))
            phone.setAppCategory("com.google.android.youtube", "YouTube", Category.WASTED)
            eventually("the agent sees the choice") { agent.category(yesterday, "YouTube") == "wasted" }
            assertEquals(Sum(wasted = 45), agree(agent, yesterday))

            val answer = agent.ask("set_app_category", """{"apps":[{"app":"Chrome","category":"productive"}]}""")
            assertEquals(30, answer.data.int("today", "productive"))
            eventually("on the phone") { phone.appCategories.value["com.android.chrome"] == Category.PRODUCTIVE }
            assertEquals(Sum(productive = 30), agree(agent, today))
            phone.setAppCategory("com.android.chrome", "Chrome", null)
            eventually("it depends again") { agent.category(today, "Chrome") == "depends" }
            assertEquals(Sum(depends = 30), agree(agent, today))
            phone.setAppCategory("com.android.chrome", "Chrome", Category.PRODUCTIVE)
            eventually("sent") { agent.category(today, "Chrome") == "productive" && graph.store.dao.outbox().isEmpty() }
        }
        part("a sorted day, and a correction that sticks") {
            fun save() = agent.ask(
                "save_routine",
                """{"date":"$yesterday","blocks":[{"from":"08:00","to":"09:00","title":"Gym","kind":"body","split":{"productive":60},"habit":"Gym","plan":{"title":"Gym","result":"done"}},
                   {"from":"10:00","to":"10:45","title":"YouTube","detail":"YouTube 45m","kind":"phone","split":{"wasted":45},"apps":[{"name":"YouTube","min":45,"wasted":45}]}]}""",
            )
            save()
            suspend fun day() = phone.routine(yesterday).first().routine
            eventually("on the phone") { day() != null }
            assertEquals(listOf("Gym", "YouTube"), day()!!.blocks.map { it.title })
            assertEquals(60, day()!!.totals.productive)
            assertEquals(45, day()!!.totals.wasted)
            assertEquals(at(yesterday, "10:00"), day()!!.blocks[1].from)
            assertEquals("the agent's minutes for YouTube don't count on top of the choice", Sum(productive = 60, wasted = 45), agree(agent, yesterday))

            phone.correctRoutine(yesterday, at(yesterday, "10:00"), at(yesterday, "10:45"), "Online course", Category.PRODUCTIVE)
            assertEquals("at once", 105, day()!!.totals.productive)
            eventually("sent") { graph.store.dao.outbox().isEmpty() }
            eventually("the server's version") { day()!!.corrections.size == 1 }
            assertEquals("Online course", agent.ask("get_day", """{"date":"$yesterday"}""").data.text("corrections", 0, "title"))

            val again = save()
            assertEquals(105, again.data.int("routine", "totals", "productive"))
            eventually("still corrected") { day()!!.let { it.totals.productive == 105 && it.totals.wasted == 0 && it.blocks.last().title == "Online course" } }
            assertEquals(1, day()!!.corrections.size)
            assertEquals(105, agent.ask("get_day", """{"date":"$yesterday"}""").data.int("routine", "totals", "productive"))
            assertEquals("a correction beats the choice", Sum(productive = 105), agree(agent, yesterday))
        }
        part("laptop use moves a sleep alarm") {
            val answer = agent.ask("create_rule", """{"title":"Ten hours","when":{"type":"sleep","after_min":600,"not_before":"04:00","not_after":"12:00"},"how":{"type":"alarm"},"repeat":{"type":"daily"}}""")
            val sleep = has(answer)
            assertEquals("ten hours after the phone was locked", local(at(tomorrow, "05:30")), local(row(sleep)!!.nextAt))
            val laptop = owner.addLaptop("Test laptop")
            val now = System.currentTimeMillis()
            // Longer than 15 minutes. The phone was locked at 19:30, and a shorter use after an hour of rest doesn't count.
            assertEquals(200, browser.json("/api/activity", dev.clockit.app.data.Store.parse("""{"at":$now,"idle_s":5,"since":${now - 1_200_000}}"""), laptop).code)
            val expected = now - 5_000 + 600 * 60_000L
            eventually("moved") { row(sleep)!!.nextAt == expected }
            eventually("the system alarm too") { alarms().any { it.triggerAtMs == expected } }
            eventually("the agent sees it") { agent.rule(sleep)!!.text("next") == local(expected) }
            eventually("the phone knows the laptop") { phone.connection.value.laptops.any { it.name == "Test laptop" && it.lastSeen != null } }
        }
        part("an alarm rings, and a one-time rule is over") {
            // Not in the last seconds of a minute.
            val time = Instant.ofEpochMilli(System.currentTimeMillis() + 75_000).atZone(zone).truncatedTo(ChronoUnit.MINUTES)
            val at = time.toInstant().toEpochMilli()
            val once = has(agent.ask("create_rule", """{"title":"Tea","when":{"type":"time","at":"${time.toLocalTime()}"},"how":{"type":"alarm"},"repeat":{"type":"once","date":"${time.toLocalDate()}"}}"""))
            val alarm = alarms().single { it.triggerAtMs == at }
            eventually("its time", 90_000) { System.currentTimeMillis() >= at }
            @Suppress("DEPRECATION")
            AlarmReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
            eventually("rings") { graph.ringer.ringing.any { it.title == "Tea" } }
            eventually("the agent hears of it") { agent.rule(once)!!.text("last", "result") == "rang" }
            graph.scheduler.dismiss()
            eventually("dismissed and off") { agent.rule(once)!!.let { it.text("last", "result") == "dismissed" && it.text("enabled") == "false" } }
            eventually("off on the phone too") { row(once)!!.rule.let { !it.enabled } && graph.store.rules().none { it.id == once && it.enabled } }
        }

        part("without a socket, changes come over HTTPS") {
            line.state = Line.State.NO_SOCKET
            eventually("offline") { state() == Connection.State.OFFLINE }
            eventually("the server notices") { agent.ask("list_rules").data.text("phone_connected") == "false" }
            val answer = agent.ask("update_rule", """{"id":"$gym","when":{"type":"time","at":"06:15"}}""")
            assertEquals("offline", answer.data.text("phone"))
            phone.setEnabled(event, false)
            assertEquals(at(tomorrow, "06:45"), row(gym)!!.nextAt)
            assertEquals("true", agent.rule(event)!!.text("enabled"))
            assertTrue(graph.connector.syncOnce())
            eventually("on the phone") { row(gym)!!.nextAt == at(tomorrow, "06:15") }
            val seen = agent.rule(gym)!!
            assertEquals("true", seen.text("phone_has_it"))
            assertEquals(local(at(tomorrow, "06:15")), seen.text("next"))
            assertEquals("false", agent.rule(event)!!.text("enabled"))
            assertTrue(graph.store.dao.outbox().isEmpty())
            assertEquals(Connection.State.OFFLINE, state())
        }
        part("changes made while everything was down arrive when the phone is back") {
            line.state = Line.State.DOWN
            agent.ask("update_rule", """{"id":"$gym","title":"Early gym"}""")
            phone.setEnabled(event, true)
            val prompt = phone.createRule("Something for later", Repeat.Weekdays)
            assertFalse(graph.connector.syncOnce())
            line.state = Line.State.OPEN
            graph.connector.poke()
            eventually("connected again", 20_000) { state() == Connection.State.CONNECTED }
            eventually("on the phone") { row(gym)!!.rule.title == "Early gym" }
            eventually("the agent sees the owner's changes") { agent.rule(event)!!.let { it.text("enabled") == "true" && it.text("phone_has_it") == "true" } && agent.rule(prompt) != null }
            phone.deleteRule(prompt)
        }

        part("a phone that was removed keeps ringing") {
            eventually("nothing waits") { graph.store.dao.outbox().isEmpty() }
            owner.removeEverything()
            eventually("rejected") { state() == Connection.State.REJECTED }
            assertFalse(graph.connector.syncOnce())
            assertEquals(at(tomorrow, "06:15"), row(gym)!!.nextAt)
            assertTrue(alarms().any { it.triggerAtMs == at(tomorrow, "06:15") })
            phone.setEnabled(gym, false)
            assertTrue(alarms().none { it.triggerAtMs == at(tomorrow, "06:15") })
            phone.setEnabled(gym, true)
            assertTrue(alarms().any { it.triggerAtMs == at(tomorrow, "06:15") })
        }
        var second: Agent? = null
        part("pairing again, with the QR code") {
            val before = phone.rules.value.map { it.rule.id }.toSet()
            val link = qrCode(owner.pairing().qr)
            assertEquals(PairResult.OK, phone.pair(link, ""))
            assertEquals(server, phone.connection.value.server)
            eventually("connected") { state() == Connection.State.CONNECTED }
            eventually("the rules are back") { phone.rules.value.map { it.rule.id }.toSet() == before }
            eventually("the routine is back") { phone.routine(yesterday).first().routine?.totals?.productive == 105 }
            val another = owner.allow("Another agent")
            second = another
            eventually("the agent sees that the phone has them all") { another.ask("list_rules").data.at("rules")!!.jsonArray.all { it.text("phone_has_it") == "true" } }
            assertEquals(local(row(gym)!!.nextAt), another.rule(gym)!!.text("next"))
            assertEquals(45, another.ask("get_screen_time", """{"period":"yesterday"}""").data.int("minutes"))
            assertEquals(Category.WASTED, phone.appCategories.value["com.google.android.youtube"])
            agree(another, today)
        }
        part("unpairing keeps the choices, and what is chosen without a server counts after pairing") {
            phone.screen = object : Screen {
                override fun askPermission(permission: Permission) = Unit
                override suspend fun askToKeepRules() = false
            }
            val before = phone.appCategories.value
            phone.unpair()
            phone.screen = null
            eventually("not paired") { state() == Connection.State.NOT_PAIRED }
            assertTrue(phone.rules.value.isEmpty() || graph.store.rules().isEmpty())
            assertEquals(before, phone.appCategories.value)
            assertEquals(Sum(productive = 30), Totals.day(phone.days(today, today).first()[today], null, phone.appCategories.value))

            phone.setAppCategory("com.android.chrome", "Chrome", Category.PERSONAL)
            phone.setAppCategory("com.google.android.youtube", "YouTube", null)
            assertEquals(PairResult.OK, phone.pair(server, owner.pairing().code))
            eventually("connected") { state() == Connection.State.CONNECTED }
            eventually("the agent sees them") { second!!.category(today, "Chrome") == "personal" && second!!.category(yesterday, "YouTube") == "depends" }
            eventually("nothing waits") { graph.store.dao.outbox().isEmpty() }
            assertEquals(mapOf("com.android.chrome" to Category.PERSONAL), phone.appCategories.value)
            assertEquals(Sum(personal = 30), agree(second!!, today))
        }

        graph.disconnect()
        line.close()
        assertTrue(problems.joinToString("\n", "${problems.size} parts don't fit:\n"), problems.isEmpty())
    }

    private fun alarmVolume(volume: Int) =
        app.getSystemService(android.media.AudioManager::class.java).setStreamVolume(android.media.AudioManager.STREAM_ALARM, volume, 0)

    /** Permissions, two days of phone use, and a calendar. */
    private fun prepareThePhone() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.POST_NOTIFICATIONS)
        alarmVolume(5)
        shadowOf(app.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        for ((pkg, name) in listOf("com.google.android.youtube" to "YouTube", "com.android.chrome" to "Chrome")) {
            shadowOf(app.packageManager).installPackage(
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = name }
                },
            )
        }
        use(today.minusDays(2), "12:00", "12:10", "com.google.android.youtube")
        use(yesterday, "10:00", "10:45", "com.google.android.youtube")
        use(today, "19:00", "19:30", "com.android.chrome")

        val holiday = tomorrow.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        EveningCalendar.rows = listOf(
            arrayOf(6L, "Dentist", at(yesterday, "17:00"), at(yesterday, "17:30"), 0, 1, 1, "Private"),
            arrayOf(7L, "Standup", at(tomorrow, "09:30"), at(tomorrow, "09:45"), 0, 1, 1, "Work"),
            arrayOf(8L, "Holiday", holiday, holiday + 86_400_000L, 1, 1, null, "Holidays"),
        )
        Robolectric.buildContentProvider(EveningCalendar::class.java).create("com.android.calendar")
        graph.permissions.refresh()
        assertEquals(true, phone.permissions.value[Permission.USAGE])
    }

    /** Unlocks, uses one app, locks. A second apart at both ends, because Robolectric keeps one event for each moment. */
    private fun use(date: LocalDate, from: String, to: String, pkg: String) {
        val usage = shadowOf(app.getSystemService(UsageStatsManager::class.java))
        usage.addEvent("android", at(date, from) - 1_000, 18)
        usage.addEvent(pkg, at(date, from), 1)
        usage.addEvent(pkg, at(date, to), 2)
        usage.addEvent("android", at(date, to) + 1_000, 17)
    }

    /** Reads the server's drawing with the app's own scanner. */
    private fun qrCode(svg: String): String {
        val size = Regex("""viewBox="0 0 (\d+) """).find(svg)!!.groupValues[1].toInt()
        val picture = ByteArray(size * size) { 230.toByte() }
        for (square in Regex("""M(\d+),(\d+)h10v10h-10z""").findAll(svg)) {
            val (left, top) = square.destructured
            for (y in top.toInt() until top.toInt() + 10) for (x in left.toInt() until left.toInt() + 10) picture[y * size + x] = 20
        }
        return checkNotNull(QrCode.read(picture, size, size, size)) { "The QR code can't be read" }
    }
}
