package dev.clockit.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import dev.clockit.core.DayFacts
import dev.clockit.core.Category
import dev.clockit.core.How
import dev.clockit.core.Repeat
import dev.clockit.core.RuleStatus
import dev.clockit.core.Weekday
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the screens do. The phone is tall, so that nothing has to be scrolled to. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BehaviourTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val harness = Harness(compose)

    private fun FakeClockIt.open(start: Start = Start.Home, height: Int = 2000) = also { harness.app(it, start, height = height) }
    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun assertShown(text: String) = assertTrue("\"$text\" isn't shown", shown(text))
    private fun assertGone(text: String) = assertFalse("\"$text\" is still shown", shown(text))
    private fun FakeClockIt.held(id: String) = rules.value.first { it.rule.id == id }.rule

    @Test fun `a prompt becomes a waiting rule with the chosen days`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tapLabel("New rule")
            text("Save rule").assertIsNotEnabled()
            label("Add your prompt").performTextInput("  Wake me early  ")
            text("Save rule").assertIsEnabled()
            tap("Days")
            tap("Weekdays")
            text("Weekdays").assertIsSelected()
            tap("Done")
            tap("Save rule")
        }
        assertEquals("create Wake me early | Weekdays", fake.calls.last())
        assertShown("Wake me early")
        assertShown("Waiting for your agent")
        assertEquals("No switch on a waiting rule", 7, compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size)
    }

    @Test fun `a prompt survives turning the phone`() {
        FakeClockIt().open()
        with(harness) {
            tapLabel("New rule")
            label("Add your prompt").performTextInput("Wake me early")
            tap("Days")
            tap("Weekdays")
            tap("Done")
            recreate()
        }
        assertShown("Wake me early")
        assertShown("Weekdays")
    }

    @Test fun `chosen days`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tap("Wake up for gym")
            tap("Days")
            tap("Chosen days")
            tapLabel("Monday")
            tapLabel("Thursday")
            text("Done").assertIsNotEnabled()
            tapLabel("Sunday")
            tapLabel("Tuesday")
            tap("Done")
        }
        assertEquals(Repeat.Days(listOf(Weekday.TUE, Weekday.SUN)), fake.held("gym").repeat)
        assertShown("Tue, Sun")
    }

    @Test fun `once on a date in the next month`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tap("Wake up for gym")
            tap("Days")
            tap("Once")
            label("Sat 12 Dec").assertIsNotEnabled()
            label("Mon 14 Dec").assertIsSelected()
            label("Previous month").assertIsNotEnabled()
            tapLabel("Next month")
            tapLabel("Fri 1 Jan")
            tap("Done")
        }
        assertEquals(Repeat.Once("2027-01-01"), fake.held("gym").repeat)
    }

    @Test fun `every month on the last day`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tap("Wake up for gym")
            tap("Days")
            tap("Every month")
            tap("Last day")
            tap("Done")
        }
        assertEquals(Repeat.Monthly(null), fake.held("gym").repeat)
    }

    @Test fun `closing the days sheet changes nothing`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tap("Wake up for gym")
            tap("Days")
            tap("Every day")
            back()
        }
        assertGone("Chosen days")
        assertEquals(Repeat.Weekdays, fake.held("gym").repeat)
        assertTrue(fake.calls.none { it.startsWith("repeat") })
    }

    @Test fun `skipping the next alarm and taking it back`() {
        val fake = FakeClockIt().open()
        harness.tap("Wake after 8h of sleep")
        harness.text("Skip next").assertIsOff()
        harness.tap("Skip next")
        harness.text("Skip next").assertIsOn()
        assertShown("Skipping Mon 14 Dec")
        assertEquals("2026-12-14", fake.held("sleep").skipDate)
        harness.tap("Skip next")
        assertNull(fake.held("sleep").skipDate)
    }

    @Test fun `deleting asks first and leads back to Home`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tap("Call the bank")
            tap("Delete")
            assertShown("Delete \"Call the bank\"?")
            tap("Cancel")
            assertTrue(fake.rules.value.any { it.rule.id == "bank" })
            tap("Delete")
            tapLast("Delete")
        }
        assertTrue(fake.rules.value.none { it.rule.id == "bank" })
        assertShown("Alarms and rules")
        assertGone("Call the bank")
    }

    @Test fun `a rule the agent deletes while it is open closes`() {
        val fake = FakeClockIt().open()
        harness.tap("Call the bank")
        fake.rules.value = fake.rules.value.filter { it.rule.id != "bank" }
        compose.waitForIdle()
        assertShown("Alarms and rules")
    }

    @Test fun `switching a rule off and on`() {
        val fake = FakeClockIt().open()
        val switch = compose.onAllNodes(hasContentDescription("Wake up for gym").and(isToggleable())).onFirst()
        switch.assertIsOff()
        assertEquals("Off", switch.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        switch.performClick()
        compose.waitForIdle()
        switch.assertIsOn()
        assertTrue(fake.held("gym").enabled)
    }

    @Test fun `a waiting rule shows its prompt, days and delete only`() {
        FakeClockIt().apply { rules.value = listOf(Design.waiting) }.open()
        harness.tap(Design.waiting.rule.title)
        assertShown("Waiting for your agent")
        assertShown("Your agent hasn't read this yet.")
        assertShown(Design.waiting.rule.prompt!!)
        assertShown("Days")
        assertShown("Delete")
        assertGone("Skip next")
        assertEquals(RuleStatus.WAITING, Design.waiting.rule.status)
    }

    @Test fun `the period menu changes the page`() {
        val fake = FakeClockIt("2026-12-13T23:20")
        fake.stored.value = Design.daysForWeek()
        fake.open(Start.ScreenTime)
        assertShown("Today by hour")
        harness.tap("Today")
        assertShown("1Y")
        harness.tap("This week")
        assertGone("1Y")
        assertShown("Total")
        assertShown("34h 00m")
        assertShown("a day")
        assertShown("6% under last week")
        harness.recreate()
        assertShown("34h 00m")
    }

    @Test fun `correcting a sorted block`() {
        val fake = FakeClockIt("2026-12-13T22:07").apply { sorted.value = Design.routines() }.open(Start.Routine)
        with(harness) {
            tap("Morning on phone")
            text("Personal").assertIsDisplayed()
            tap("Productive")
            tap("Save")
        }
        assertEquals("correct 2026-12-13 Morning on phone PRODUCTIVE", fake.calls.last())
        assertGone("Counts as")
    }

    @Test fun `saying what an unlogged stretch was`() {
        val fake = FakeClockIt("2026-12-13T22:07").apply { sorted.value = Design.routines() }.open(Start.Routine)
        with(harness) {
            tap("Not logged")
            text("Save").assertIsNotEnabled()
            compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Walk with Sam")
            text("Save").assertIsNotEnabled()
            tapLast("Personal")
            tap("Save")
        }
        assertEquals("correct 2026-12-13 Walk with Sam PERSONAL", fake.calls.last())
    }

    @Test fun `an unsorted day has totals from the chosen apps`() {
        val fake = FakeClockIt("2026-12-13T22:07").apply { raw = Design::rawDay; appCategories.value = Design.choices }.open(Start.Routine)
        // YouTube 70, WhatsApp 30, Chrome 20
        assertShown("1h 10m")
        assertShown("30m")
        assertShown("Depends 20m")
        assertShown("WhatsApp 11m · YouTube 9m · Chrome 4m")
        assertShown("11m personal")
        assertShown("9m wasted")
        assertShown("4m depends")
        assertShown("Laptop")
        assertShown("Gym")
        // Not just "Personal", which would look like the category
        assertShown("Calendar: Personal")
        assertGone("agent")
        assertGone("Choose apps")
        harness.compose.runOnIdle { fake.appCategories.value += "com.example.chrome" to Category.PRODUCTIVE }
        assertGone("Depends")
        assertShown("4m productive")
    }

    @Test fun `choosing what an app counts as, from Routine`() {
        val fake = FakeClockIt("2026-12-13T22:07").apply { raw = Design::rawDay; stored.value = Design.daysForToday() }.open(Start.Routine)
        with(harness) {
            assertShown("Choose apps")
            assertShown("Depends 2h")
            assertGone("4m depends")
            tapLabeled("Choose apps")
            assertGone("Timeline")
            tap("YouTube")
            text("Depends").assertIsSelected()
            tap("Wasted")
            assertTrue("Only Done applies it", fake.appCategories.value.isEmpty())
            tap("Done")
            assertEquals("category com.example.youtube WASTED", fake.calls.last())
            assertShown("Wasted")
            tapLabel("Back")
        }
        assertShown("1h 10m")
        assertGone("Choose apps")
        assertShown("Depends 50m")
    }

    @Test fun `closing the sheet keeps the choice, and Depends takes it back`() {
        val fake = FakeClockIt("2026-12-13T23:20").apply { stored.value = Design.daysForToday(); appCategories.value = Design.choices }.open(Start.ScreenTime)
        with(harness) {
            tap("YouTube")
            assertShown("Counts as")
            tap("Counts as")
            text("Wasted").assertIsSelected()
            tap("Personal")
            back()
            assertEquals(Category.WASTED, fake.appCategories.value["com.example.youtube"])
            tap("Counts as")
            text("Wasted").assertIsSelected()
            tap("Depends")
            tap("Done")
        }
        assertEquals("category com.example.youtube null", fake.calls.last())
        assertShown("Depends")
    }

    @Test fun `apps are listed by use, and Settings leads to them`() {
        val fake = FakeClockIt("2026-12-13T23:20").apply { stored.value = Design.daysForToday(); appCategories.value = Design.choices }.open()
        with(harness) {
            tapLabel("Settings")
            assertShown("2 chosen")
            tap("Apps")
        }
        val names = listOf("YouTube", "WhatsApp", "Chrome", "Instagram", "Figma", "Spotify")
        assertEquals(names, usedApps(fake.stored.value, Design.today).map { it.name })
        val tops = names.map { harness.text(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        assertGone("Routine")
    }

    @Test fun `without usage access the apps page and Routine offer it`() {
        val fake = FakeClockIt("2026-12-13T22:07").apply { permissions.value += Permission.USAGE to false }.open(Start.Routine)
        harness.tap("Allow usage access")
        assertEquals("ask USAGE", fake.calls.last())
        harness.tapLabeled("Choose apps")
        assertShown("Allow usage access")
        assertGone("No apps used yet")
    }

    @Test fun `statistics don't wait for sorted days`() {
        val fake = FakeClockIt("2026-12-13T22:07")
        val (facts, routines) = Design.statistics()
        fake.stored.value = facts
        fake.sorted.value = routines
        fake.appCategories.value = Design.statisticsChoices
        fake.open(Start.Routine)
        harness.tapLabel("Statistics")
        val noActiveTime = hasText("Active") and hasText("–")
        compose.onNode(noActiveTime).assertDoesNotExist()
        assertShown("4h 10m")
        assertShown("14 of 17")
        assertGone("Depends")
        assertGone("Sleep")
        assertGone("In bed")
        harness.tapLabel("Previous period")
        assertShown("30 Nov – 6 Dec")
        harness.compose.runOnIdle { fake.sorted.value = emptyMap() }
        compose.waitForIdle()
        assertShown("Time split")
        // YouTube and Instagram
        assertShown("· 2h 11m a day")
        compose.onNode(noActiveTime).assertExists()
        harness.compose.runOnIdle { fake.stored.value = emptyMap() }
        compose.waitForIdle()
        assertGone("Time split")
        assertShown("Nothing measured")
    }

    @Test fun `connecting from the first page to Home`() {
        val fake = FakeClockIt("2026-12-13T21:05")
        fake.connection.value = Connection()
        fake.open(Start.Connect)
        with(harness) {
            tap("Get started")
            tapLast("Deploy to Cloudflare")
            assertEquals("open $DEPLOY_URL", fake.calls.last())
            text("Pair phone").assertIsNotEnabled()
            label("Server address").performTextReplacement("https://clockit.alex.workers.dev")
            label("Pairing code").performTextInput("48 29x13")
            fake.connection.value = Connection(Connection.State.NOT_PAIRED, "https://clockit.alex.workers.dev")
            tap("Pair phone")
            assertEquals("pair https://clockit.alex.workers.dev 482913", fake.calls.last { it.startsWith("pair") })
            assertShown("Phone paired with clockit.alex.workers.dev")
            assertShown("https://clockit.alex.workers.dev/mcp")
            tapLabel("Copy the connector URL")
            assertShown("Waiting for your agent to connect")
            fake.connection.value = fake.connection.value.copy(agentConnected = true)
            compose.waitForIdle()
            assertShown("Your agent is connected")
            tap("I've added it")
            assertShown("You're all set")
            tap("Allow exact alarms")
            tap("Go to Home")
        }
        assertShown("Alarms and rules")
    }

    @Test fun `looking around without connecting, and connecting later from Home`() {
        val fake = FakeClockIt("2026-12-13T21:05")
        fake.connection.value = Connection()
        fake.rules.value = emptyList()
        with(harness) {
            app(fake, start = null, height = 2000)
            tap("Look around first")
            assertShown("Alarms and rules")
            assertShown("Not paired")
            assertTrue(fake.welcomed.value)
            tapLabel("New rule")
            assertShown("Your agent reads it once it's connected")
            label("Add your prompt").performTextInput("Wake me at 7")
            tap("Save rule")
            assertShown("Waiting for your agent")
            tap("Screen time")
            tap("Routine")
            tap("Home")
            tapLast("Connect")
            assertShown("Set up your server")
            tap("I already have a server")
            tap("Continue")
            label("Server address").performTextReplacement("https://clockit.alex.workers.dev")
            label("Pairing code").performTextInput("482913")
            tap("Pair phone")
            assertShown("Connect your agent")
            tap("Do this later")
            assertShown("You're all set")
            tap("Go to Home")
        }
        assertShown("Wake me at 7")
        assertGone("Not paired")
        assertGone("Until then you can look around")
    }

    @Test fun `the first time, the app opens on the welcome page`() {
        val fake = FakeClockIt()
        fake.connection.value = Connection()
        harness.app(fake, start = null, height = 2000)
        assertShown("Get started")
        assertGone("Alarms and rules")
    }

    @Test fun `whoever has been on Home once isn't sent back to the welcome page`() {
        val fake = FakeClockIt()
        fake.connection.value = Connection()
        fake.welcomed.value = true
        harness.app(fake, start = null, height = 2000)
        assertShown("Alarms and rules")
        assertGone("Get started")
    }

    @Test fun `every pairing problem says what to do`() {
        val fake = FakeClockIt("2026-12-13T21:05")
        fake.connection.value = fake.connection.value.copy(state = Connection.State.NOT_PAIRED)
        fake.open(Start.Connect)
        val texts = mapOf(
            PairResult.BAD_ADDRESS to "That isn't a web address",
            PairResult.NOT_HTTPS to "has to start with https://",
            PairResult.UNREACHABLE to "Can't reach the server",
            PairResult.NOT_CLOCKIT to "no ClockIt server at this address",
            PairResult.BAD_CODE to "wrong or has expired",
            PairResult.LOCKED to "Too many wrong codes",
            PairResult.SERVER_TOO_NEW to "Update the app",
        )
        with(harness) {
            tap("Get started")
            tap("I already have a server")
            tap("Continue")
            label("Pairing code").performTextInput("482913")
            for ((result, text) in texts) {
                fake.pairResult = result
                tap("Pair phone")
                assertShown(text)
            }
        }
        assertEquals(PairResult.entries.size - 1, texts.size)
        assertGone("Connect your agent")
    }

    @Test fun `a phone that isn't paired any more can pair again, and its rules stay`() {
        val fake = FakeClockIt()
        fake.connection.value = fake.connection.value.copy(state = Connection.State.REJECTED)
        fake.open()
        assertShown("This phone isn't paired any more")
        assertShown("Wake after 8h of sleep")
        with(harness) {
            tap("Pair again")
            label("Pairing code").performTextInput("482913")
            tap("Pair phone")
        }
        assertShown("Alarms and rules")
        assertGone("isn't paired any more")
    }

    @Test fun `a missing permission shows on Home and asks`() {
        val fake = FakeClockIt()
        fake.permissions.value += Permission.NOTIFICATIONS to false
        fake.open()
        assertShown("Alarms may not ring")
        harness.tap("Allow notifications")
        assertEquals("ask NOTIFICATIONS", fake.calls.last())
    }

    @Test fun `an alarm volume of 0 shows on Home, if there are alarms`() {
        val fake = FakeClockIt()
        fake.permissions.value += Permission.ALARM_VOLUME to false
        fake.open()
        assertShown("Alarms only vibrate")
        harness.tap("Alarm volume is off")
        assertEquals("ask ALARM_VOLUME", fake.calls.last())
        harness.compose.runOnIdle { fake.rules.value = fake.rules.value.filter { it.rule.how !is How.Alarm } }
        assertGone("Alarm volume is off")
    }

    @Test fun `settings`() {
        val fake = FakeClockIt().open()
        with(harness) {
            tapLabel("Settings")
            tap("Ocean")
            assertEquals(Accent.OCEAN, fake.look.value.accent)
            tap("Dark")
            assertEquals(Theme.DARK, fake.look.value.theme)
            tap("Weekly screen time report")
            assertTrue(fake.settings.value.weeklyReport)
            tap("Check calendar")
            tapLabel("Later hour, 23")
            tapLabel("Earlier minutes, 45")
            tap("Save")
            assertEquals("23:45", fake.settings.value.calendarCheck)
            tap("Check calendar")
            tap("Turn off")
            assertNull(fake.settings.value.calendarCheck)
            tap("Battery optimisation")
        }
        assertEquals("ask BATTERY", fake.calls.last())
    }

    @Test fun `the alarm page`() {
        var pressed = ""
        harness.show {
            RingingScreen(Ringing(listOf("Wake up", "Call home"), null, 5, 1), Design.at("2026-12-14T07:12"), onDismiss = { pressed = "dismiss" }, onSnooze = { pressed = "snooze" })
        }
        assertShown("07:12")
        assertShown("Wake up")
        assertShown("Call home")
        assertShown("Stops by itself after 1 minute")
        harness.tap("Snooze 5 min")
        assertEquals("snooze", pressed)
        harness.tap("Dismiss")
        assertEquals("dismiss", pressed)
    }

    @Test fun `a limit for the day is chosen on Screen time and asks for what it needs`() {
        val fake = FakeClockIt("2026-12-13T23:20").apply { stored.value = Design.daysForToday() }
        fake.permissions.value += Permission.OVERLAY to false
        fake.open(Start.ScreenTime)
        assertGone("Display over other apps")
        with(harness) {
            tap("Daily limit")
            tap("3h")
            tapLast("Done")
            assertEquals("limit day 180", fake.calls.last())
            tap("Display over other apps")
        }
        assertEquals("ask OVERLAY", fake.calls.last())
    }

    @Test fun `an app's limit is chosen and taken away on its page`() {
        val fake = FakeClockIt("2026-12-13T23:20").apply { stored.value = Design.daysForToday() }.open(Start.ScreenTime)
        with(harness) {
            tap("YouTube")
            tap("Daily limit")
            tap("30m")
            tapLast("Done")
            tap("Daily limit")
            tapLast("Off")
            tapLast("Done")
        }
        assertEquals(listOf("limit com.example.youtube 30", "limit com.example.youtube null"), fake.calls.takeLast(2))
    }

    @Test fun `the phone unlocks only after the wait and the whole sentence`() {
        var unlocked = 0
        var now by mutableLongStateOf(0L)
        harness.show { BackInScreen(now, 300_000, onBack = {}, onUnlock = { unlocked++ }) }
        assertShown("5:00")
        assertGone("Unlock")
        now = 300_000
        compose.waitForIdle()
        with(harness) {
            text("Unlock").assertIsNotEnabled()
            label("Type the sentence").performTextInput("I set this limit for myself")
            text("Unlock").assertIsNotEnabled()
            label("Type the sentence").performTextReplacement("i set this limit for myself and i am choosing to keep using my phone anyway")
            tap("Unlock")
        }
        assertEquals(1, unlocked)
    }

    @Test fun `a phone entry shows the time in use, and one under a minute is left out`() {
        val fake = FakeClockIt("2026-12-13T22:07")
        fake.raw = { day ->
            fun session(from: String, to: String, vararg apps: Pair<String, Int>) = DayFacts.Session(
                Design.at("${day}T$from"), Design.at("${day}T$to"), apps.map { DayFacts.SessionApp("com.example.${it.first}", it.second * MIN) },
            )
            val raw = Design.rawDay(day)
            val sessions = listOf(session("03:38", "03:39"), session("13:30", "13:43", "whatsapp" to 2, "chrome" to 4))
            raw.copy(facts = raw.facts!!.copy(sessions = sessions), laptop = emptyList(), events = emptyList())
        }
        fake.open(Start.Routine)
        assertShown("13:30")
        assertShown("6m")
        assertGone("13m")
        assertGone("03:38")
    }
}
