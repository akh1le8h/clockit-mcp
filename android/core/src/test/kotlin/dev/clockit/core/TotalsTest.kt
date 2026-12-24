package dev.clockit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The rules themselves are in docs/vectors/totals.json. */
class TotalsTest {
    private val start = 1_797_000_000_000
    private val choices = mapOf("yt" to Category.WASTED, "wa" to Category.PERSONAL, "doc" to Category.PRODUCTIVE)

    private fun session(from: Long, to: Long, vararg apps: Pair<String, Long>) = DayFacts.Session(start + from, start + to, apps.map { DayFacts.SessionApp(it.first, it.second) })
    private fun facts(vararg sessions: DayFacts.Session) = DayFacts(
        apps = sessions.flatMap { it.apps }.groupBy { it.pkg }.map { (pkg, list) -> DayFacts.AppDay(pkg, pkg, list.sumOf { it.ms }) },
        sessions = sessions.toList(),
    )
    private fun block(from: Long, to: Long, split: Split, by: Routine.By = Routine.By.AGENT) = Routine.Block("b$from", start + from, start + to, "Block", split = split, by = by)

    @Test fun aSession() {
        assertEquals(Sum(0, 11, 9, 4), Totals.session(session(0, 24 * MINUTE, "wa" to 11 * MINUTE, "yt" to 9 * MINUTE, "chrome" to 4 * MINUTE), choices))
        assertEquals("other is never chosen", Sum(depends = 2), Totals.session(session(0, 5 * MINUTE, "other" to 2 * MINUTE), mapOf("other" to Category.WASTED)))
        assertEquals("apps of one kind add up before rounding", Sum(wasted = 1), Totals.session(session(0, MINUTE, "yt" to 20 * SECOND, "ig" to 20 * SECOND), choices + ("ig" to Category.WASTED)))
    }

    @Test fun withoutFactsTheAgentIsAllThereIs() {
        val routine = Routine(0, listOf(block(0, HOUR, Split(30, 20, 5))))
        assertEquals(Sum(30, 20, 5), Totals.day(null, routine, choices))
        assertEquals(Sum(30, 20, 5), Totals.block(routine.blocks[0], null, choices))
        assertEquals(Sum(), Totals.day(null, null, choices))
    }

    @Test fun morePhoneThanBlock() {
        // An hour of YouTube reported in a session of half an hour leaves the agent no room
        val facts = facts(session(0, 30 * MINUTE, "yt" to HOUR))
        assertEquals(Sum(wasted = 60), Totals.block(block(0, 30 * MINUTE, Split(productive = 30)), facts, choices))
    }

    @Test fun aSessionOverTwoBlocks() {
        val facts = facts(session(0, HOUR, "yt" to 30 * MINUTE, "chrome" to 30 * MINUTE))
        val blocks = listOf(block(-HOUR, 20 * MINUTE, Split(10)), block(20 * MINUTE, 2 * HOUR, Split(personal = 5)))
        assertEquals(listOf(Sum(10, 0, 10, 0), Sum(0, 5, 20, 15)), blocks.map { Totals.block(it, facts, choices) })
        assertEquals(Sum(10, 5, 30, 15), Totals.day(facts, Routine(0, blocks), choices))
    }

    @Test fun aCorrectionTakesItsAppTimeWithIt() {
        val facts = facts(session(0, HOUR, "yt" to HOUR), session(2 * HOUR, 3 * HOUR, "yt" to 30 * MINUTE, "chrome" to 10 * MINUTE))
        val day = Totals.day(facts, Routine(0, listOf(block(0, HOUR, Split(productive = 60), Routine.By.USER))), choices)
        assertEquals("only the rest of YouTube is wasted", Sum(60, 0, 30, 10), day)
    }

    @Test fun anEmptySessionDividesByNothing() {
        assertEquals(Sum(), Totals.day(facts(session(0, 0, "yt" to 0)), Routine(0, listOf(block(0, HOUR, Split()), block(5, 5, Split(1)))), choices).copy(productive = 0))
    }

    @Test fun whateverTheDayTheSumsHold() {
        val random = Random(8)
        val packages = listOf("yt", "wa", "doc", "chrome", "other")
        repeat(5_000) { round ->
            var at = 0L
            val sessions = List(random.nextInt(6)) {
                val from = at + random.nextLong(HOUR)
                val to = from + random.nextLong(1, 2 * HOUR)
                at = to
                var left = to - from
                session(from, to, *packages.shuffled(random).take(random.nextInt(1, 5)).map { pkg -> pkg to random.nextLong(left + 1).also { left -= it } }.toTypedArray())
            }
            val facts = facts(*sessions.toTypedArray())
            at = 0
            val blocks = List(random.nextInt(6)) {
                val from = at + random.nextLong(HOUR)
                val minutes = random.nextInt(1, 180)
                at = from + minutes * MINUTE
                val a = random.nextInt(minutes + 1)
                val b = random.nextInt(minutes - a + 1)
                block(from, at, Split(a, b, random.nextInt(minutes - a - b + 1)), if (random.nextInt(4) == 0) Routine.By.USER else Routine.By.AGENT)
            }
            val routine = Routine(0, blocks)
            val message = "round $round: $facts $blocks"
            for (block in blocks) {
                val sum = Totals.block(block, facts, choices)
                assertTrue(message, sum.productive >= 0 && sum.personal >= 0 && sum.wasted >= 0 && sum.depends >= 0)
                // Three roundings can be half a minute off each
                assertTrue(message, sum.productive + sum.personal + sum.wasted <= (block.to - block.from) / MINUTE + 2)
            }
            // Without a routine nothing is lost or invented, whatever the owner chooses
            val total = facts.apps.sumOf { it.ms }
            for (chosen in listOf(emptyMap(), choices, choices + ("chrome" to Category.PERSONAL))) {
                val ms = Totals.dayMs(facts, null, chosen)
                assertEquals(message, total, ms.decided + ms.depends)
            }
            // Choosing for an app never leaves more open
            val before = Totals.dayMs(facts, routine, choices)
            val after = Totals.dayMs(facts, routine, choices + ("chrome" to Category.WASTED))
            assertTrue(message, after.wasted >= before.wasted)
            assertTrue("$message ${before.depends} ${after.depends}", after.depends <= before.depends + 10 * SECOND)
        }
    }
}
