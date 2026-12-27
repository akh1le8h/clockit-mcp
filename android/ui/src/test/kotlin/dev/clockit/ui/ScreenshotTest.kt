package dev.clockit.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.clockit.core.DayFacts
import dev.clockit.core.Limits
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/** Draws every frame of the design, and the states it doesn't show, to `build/screens/<name>.png`. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
internal class ScreenshotTest(private val shot: Shot) {
    @get:Rule val compose = createEmptyComposeRule()

    class Shot(val name: String, val draw: Harness.() -> Unit) {
        override fun toString() = name
    }

    @Test fun draw() {
        val harness = Harness(compose)
        shot.draw(harness)
        val picture = harness.picture()
        assertTrue("The picture is empty", (0 until picture.width step 7).map { picture.getPixel(it, picture.height / 3) }.any { it != 0 })
        val file = File("build/screens/${shot.name}.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        private val dark = Look(Theme.DARK)

        private fun screens(days: Map<LocalDate, DayFacts>) = FakeClockIt("2026-12-13T23:20").apply {
            stored.value = days
            appCategories.value = Design.choices
        }
        private fun routine() = FakeClockIt("2026-12-13T22:07").apply {
            sorted.value = Design.routines()
            appCategories.value = Design.choices
        }
        private fun statistics() = FakeClockIt("2026-12-13T22:07").apply {
            val (facts, routines) = Design.statistics()
            stored.value = facts
            sorted.value = routines
            appCategories.value = Design.statisticsChoices
        }
        private fun raw() = FakeClockIt("2026-12-13T22:07").apply {
            raw = Design::rawDay
            appCategories.value = Design.choices
        }
        private fun fresh() = FakeClockIt("2026-12-13T21:05").apply {
            connection.value = connection.value.copy(state = Connection.State.NOT_PAIRED, agentConnected = false)
        }
        private fun later() = FakeClockIt("2026-12-13T14:21")

        private fun Harness.pairing(fake: FakeClockIt) {
            app(fake, Start.Connect)
            tap("Get started")
            tapLast("Deploy to Cloudflare")
            label("Pairing code").performTextInput("482913")
        }

        private fun Harness.written(fake: FakeClockIt = later()) {
            app(fake)
            tapLabel("New rule")
            label("Add your prompt").performTextInput("Wake me an hour before my first event, but never before 6")
        }

        private fun Harness.rule(title: String, fake: FakeClockIt = FakeClockIt(), height: Int = 800, fontScale: Float = 1f) {
            app(fake, height = height, fontScale = fontScale)
            tap(title)
        }

        private fun Harness.period(name: String, days: Map<LocalDate, DayFacts>, height: Int = 1003) {
            app(screens(days), Start.ScreenTime, height = height)
            tap("Today")
            tap(name)
        }

        private fun Harness.settings(fake: FakeClockIt = FakeClockIt(), height: Int = 1890, fontScale: Float = 1f) {
            app(fake, height = height, fontScale = fontScale)
            tapLabel("Settings")
        }

        private const val SLEEP = "Wake after 8h of sleep"

        private val shots = listOf(
            // The frames of the design
            Shot("connect-1") { app(fresh(), Start.Connect) },
            Shot("connect-2") { app(fresh(), Start.Connect); tap("Get started") },
            Shot("connect-3") { pairing(fresh()) },
            Shot("connect-4") { pairing(fresh()); tap("Pair phone") },
            Shot("connect-5") {
                val fake = fresh()
                fake.permissions.value = Permission.entries.associateWith { it == Permission.EXACT_ALARMS || it == Permission.CAMERA }
                app(fake, Start.Connect, height = 980)
                tap("Get started")
                tapLast("Deploy to Cloudflare")
                label("Pairing code").performTextInput("482913")
                tap("Pair phone")
                fake.connection.value = fake.connection.value.copy(agentConnected = true)
                tap("I've added it")
            },
            Shot("home") { app(FakeClockIt(), height = 945) },
            Shot("home-waiting") {
                app(FakeClockIt().apply { rules.value = listOf(Design.rules[0], Design.waiting) + Design.rules.drop(2) }, height = 945)
            },
            Shot("ringing") { show { RingingScreen(Ringing(listOf(SLEEP), Design.at("2026-12-13T23:12"), 10, 10), Design.at("2026-12-14T07:12"), onDismiss = {}, onSnooze = {}) } },
            Shot("new-rule") { app(later()); tapLabel("New rule") },
            Shot("new-rule-written") { written() },
            Shot("new-rule-days") { written(); tap("Days") },
            Shot("new-rule-date") { written(); tap("Days"); tap("Once") },
            Shot("new-rule-chosen") { written(); tap("Days"); tap("Chosen days") },
            Shot("new-rule-month") { written(); tap("Days"); tap("Every month") },
            Shot("rule-sleep") { rule(SLEEP) },
            Shot("rule-event") { rule("Wake before first event") },
            Shot("rule-phone") { rule("Put the phone down") },
            Shot("rule-once") { rule("Call the bank") },
            Shot("rule-days") { rule(SLEEP); tap("Days") },
            Shot("rule-date") { rule(SLEEP); tap("Days"); tap("Once") },
            Shot("rule-chosen") { rule(SLEEP); tap("Days"); tap("Chosen days") },
            Shot("rule-month") { rule(SLEEP); tap("Days"); tap("Every month") },
            Shot("rule-delete") { rule(SLEEP); tap("Delete") },
            Shot("screen-today") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 1091) },
            Shot("screen-menu") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 1091); tap("Today") },
            Shot("screen-week") { period("This week", Design.daysForWeek(), 1198) },
            Shot("screen-month") { period("This month", Design.daysForMonth()) },
            Shot("screen-3m") { period("3M", Design.daysFor3Months()) },
            Shot("screen-6m") { period("6M", Design.daysFor6Months()) },
            Shot("screen-1y") { period("1Y", Design.daysForYear()) },
            Shot("app-youtube") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 800); tap("YouTube") },
            Shot("app-chrome") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 800); tap("Chrome") },
            Shot("routine-today") { app(routine(), Start.Routine, height = 1362) },
            Shot("routine-yesterday") { app(routine(), Start.Routine, height = 1277); tapLabel("Previous day") },
            Shot("statistics") { app(statistics(), Start.Routine, height = 1567); tapLabel("Statistics") },
            Shot("settings") { settings() },
            Shot("settings-ocean") { settings(); tap("Ocean") },
            Shot("settings-calendar") { settings(height = 800); tap("Check calendar") },
        ) + listOf(
            // What the design doesn't show
            Shot("state-home-dark") { app(FakeClockIt().apply { look.value = dark }, height = 945) },
            Shot("state-home-empty") {
                app(
                    FakeClockIt().apply {
                        rules.value = emptyList()
                        calendar.value = emptyList()
                        connection.value = connection.value.copy(state = Connection.State.OFFLINE, lastSync = now.value - 3 * 60 * MIN)
                    },
                )
            },
            Shot("state-home-unpaired") {
                app(FakeClockIt("2026-12-13T21:05").apply { connection.value = Connection(); rules.value = emptyList() })
            },
            Shot("state-settings-unpaired") {
                app(FakeClockIt().apply { connection.value = Connection() }, height = 1890)
                tapLabel("Settings")
            },
            Shot("state-home-rejected") {
                app(
                    FakeClockIt().apply {
                        connection.value = connection.value.copy(state = Connection.State.REJECTED)
                        permissions.value = Permission.entries.associateWith { it != Permission.NOTIFICATIONS && it != Permission.EXACT_ALARMS }
                        calendar.value = null
                    },
                    height = 1300,
                )
            },
            Shot("state-home-silent") {
                app(FakeClockIt().apply { permissions.value += mapOf(Permission.ALARM_VOLUME to false) }, height = 1100)
            },
            Shot("state-home-disturb") {
                app(FakeClockIt().apply { permissions.value += mapOf(Permission.DO_NOT_DISTURB to false, Permission.FULL_SCREEN to false) }, height = 1100)
            },
            Shot("state-home-large") { app(FakeClockIt(), height = 1500, fontScale = 2f) },
            Shot("state-home-small") {
                app(
                    FakeClockIt().apply {
                        rules.value = rules.value.map { it.copy(rule = it.rule.copy(title = it.rule.title + " and then a long title that goes on and on")) }
                    },
                    width = 320, height = 1100,
                )
            },
            Shot("state-home-wide") { app(FakeClockIt(), width = 800, height = 400) },
            Shot("state-connect-large") {
                app(fresh(), Start.Connect, height = 1700, fontScale = 2f)
                tap("Get started")
                tapLast("Deploy to Cloudflare")
                label("Pairing code").performTextInput("482913")
                tap("Pair phone")
                tap("I've added it")
            },
            Shot("state-rule-waiting") { rule(Design.waiting.rule.title, FakeClockIt().apply { rules.value = listOf(Design.waiting) }) },
            Shot("state-rule-large") { rule(SLEEP, height = 1300, fontScale = 2f) },
            Shot("state-days-dark") { rule(SLEEP, FakeClockIt().apply { look.value = Look(Theme.DARK, Accent.OCEAN) }); tap("Days") },
            Shot("state-date-large") { rule(SLEEP, height = 1000, fontScale = 2f); tap("Days"); tap("Once") },
            Shot("state-pair-error") { pairing(fresh().apply { pairResult = PairResult.BAD_CODE; permissions.value = emptyMap() }); tap("Pair phone") },
            Shot("state-screen-dark") { app(screens(Design.daysForToday()).apply { look.value = dark }, Start.ScreenTime, height = 1091) },
            Shot("state-screen-empty") { app(screens(emptyMap()).apply { permissions.value = mapOf(Permission.USAGE to false) }, Start.ScreenTime) },
            Shot("state-screen-large") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 1900, fontScale = 2f) },
            Shot("state-routine-raw") { app(raw(), Start.Routine, height = 900) },
            Shot("state-routine-none-chosen") { app(raw().apply { appCategories.value = emptyMap() }, Start.Routine, height = 900) },
            Shot("state-routine-none-chosen-dark") {
                app(raw().apply { appCategories.value = emptyMap(); look.value = Look(Theme.DARK, Accent.TEAL) }, Start.Routine, height = 900)
            },
            Shot("state-routine-none-chosen-large") { app(raw().apply { appCategories.value = emptyMap() }, Start.Routine, height = 1500, fontScale = 2f) },
            Shot("state-routine-nothing") {
                app(FakeClockIt("2026-12-13T22:07").apply { permissions.value += Permission.USAGE to false }, Start.Routine)
            },
            Shot("state-apps") { app(screens(Design.daysForToday()), Start.Routine); tapLabeled("Choose apps") },
            Shot("state-apps-sheet") { app(screens(Design.daysForToday()), Start.Routine); tapLabeled("Choose apps"); tap("Chrome") },
            Shot("state-apps-dark") {
                app(screens(Design.daysForToday()).apply { look.value = Look(Theme.DARK, Accent.OCEAN) }, Start.Routine)
                tapLabeled("Choose apps")
                tap("YouTube")
            },
            Shot("state-apps-large") { app(screens(Design.daysForToday()), Start.Routine, height = 1700, fontScale = 2f); tapLabeled("Choose apps") },
            Shot("state-apps-small") { app(screens(Design.daysForToday()), Start.Routine, width = 320); tapLabeled("Choose apps") },
            Shot("state-apps-no-access") {
                app(FakeClockIt().apply { permissions.value += Permission.USAGE to false }, Start.Routine)
                tapLabeled("Choose apps")
            },
            Shot("state-app-sheet") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 800); tap("YouTube"); tap("Counts as") },
            Shot("state-routine-dark") { app(routine().apply { look.value = dark }, Start.Routine, height = 1362) },
            Shot("state-routine-large") { app(routine(), Start.Routine, height = 2600, fontScale = 2f) },
            Shot("state-routine-correct") { app(routine(), Start.Routine, height = 1362); tap("Morning on phone") },
            Shot("state-routine-unlogged") { app(routine(), Start.Routine, height = 1362); tap("Not logged") },
            Shot("state-statistics-empty") { app(routine().apply { sorted.value = emptyMap() }, Start.Routine); tapLabel("Statistics") },
            Shot("state-statistics-chosen") {
                app(statistics().apply { sorted.value = emptyMap(); appCategories.value = Design.choices }, Start.Routine, height = 1400)
                tapLabel("Statistics")
            },
            Shot("state-statistics-none-chosen") {
                app(statistics().apply { sorted.value = emptyMap(); appCategories.value = emptyMap() }, Start.Routine, height = 1400)
                tapLabel("Statistics")
            },
            Shot("state-statistics-dark") { app(statistics().apply { look.value = Look(Theme.DARK, Accent.IRIS) }, Start.Routine, height = 1567); tapLabel("Statistics") },
            Shot("state-statistics-month") { app(statistics(), Start.Routine, height = 1567); tapLabel("Statistics"); tap("Month") },
            Shot("state-statistics-large") { app(statistics(), Start.Routine, height = 3000, fontScale = 2f); tapLabel("Statistics") },
            Shot("state-screen-limit") {
                app(screens(Design.daysForToday()).apply { limits.value = Limits(day = 180) }, Start.ScreenTime, height = 1091)
            },
            Shot("state-screen-limit-unallowed") {
                val fake = screens(Design.daysForToday()).apply { limits.value = Limits(day = 180) }
                fake.permissions.value += Permission.OVERLAY to false
                app(fake, Start.ScreenTime, height = 800)
            },
            Shot("state-limit-sheet") { app(screens(Design.daysForToday()), Start.ScreenTime, height = 800); tap("Daily limit") },
            Shot("state-app-limit") {
                app(screens(Design.daysForToday()), Start.ScreenTime, height = 800)
                tap("YouTube")
                text("Daily limit").performScrollTo()
                tap("Daily limit")
            },
            Shot("state-times-up-day") { show { LimitScreen(null, 180, onClose = {}, onPhone = {}, onBackIn = {}) } },
            Shot("state-times-up-app") { show { LimitScreen("YouTube", 30, onClose = {}, onPhone = {}, onBackIn = {}) } },
            Shot("state-back-in-wait") { show { BackInScreen(0, 272_000, onBack = {}, onUnlock = {}) } },
            Shot("state-back-in-type") { show { BackInScreen(1, 0, onBack = {}, onUnlock = {}) } },
            Shot("state-settings-dark") { settings(FakeClockIt().apply { look.value = Look(Theme.DARK, Accent.GRAPHITE) }) },
            Shot("state-settings-large") { settings(height = 3600, fontScale = 2f) },
            Shot("state-settings-server") { settings(height = 800); text("Server").performScrollTo(); tap("Server") },
            Shot("state-ringing-dark-land") {
                show(800, 360) { RingingScreen(Ringing(listOf(SLEEP, "Wake up for gym"), null, 5, 1), Design.at("2026-12-14T06:30"), dark, {}, {}) }
            },
            Shot("state-ringing-large") {
                show(320, 640, 2f) { RingingScreen(Ringing(listOf(SLEEP), Design.at("2026-12-13T23:12"), 10, 10), Design.at("2026-12-14T07:12"), Look(accent = Accent.TEAL), {}, {}) }
            },
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shots(): List<Array<Any>> = shots.map { arrayOf(it) }
    }
}
