package dev.clockit.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class WordsTest {
    private val now = at("2026-12-13T23:20")

    @Test fun durations() {
        val words = mapOf(
            0 to "0 minutes", 1 to "1 minute", 45 to "45 minutes", 60 to "1 hour", 61 to "1 hour 1 minute", 90 to "1 hour 30 minutes",
            120 to "2 hours", 121 to "2 hours 1 minute", 480 to "8 hours", 1440 to "24 hours",
        )
        for ((minutes, text) in words) assertEquals(text, Words.duration(minutes))
    }

    @Test fun shortFromTheDesign() {
        assertEquals("4h 12m", Words.short(15_120_000))
        assertEquals("26m", Words.short(26 * MINUTE))
        assertEquals("34h 00m", Words.short(34 * HOUR))
        assertEquals("464h", Words.short(464 * HOUR + 20 * MINUTE))
        assertEquals("0m", Words.short(0))
        assertEquals("0m", Words.short(-5))
        assertEquals("0m", Words.short(29_999))
        assertEquals("1m", Words.short(30_000))
        assertEquals("1h 00m", Words.short(59 * MINUTE + 30_000))
        assertEquals("1h 05m", Words.short(65 * MINUTE))
        assertEquals("99h 59m", Words.short(100 * HOUR - MINUTE))
        assertEquals("100h", Words.short(100 * HOUR))
    }

    @Test fun datesAndTimes() {
        assertEquals("Mon 14 Dec", Words.date(day("2026-12-14")))
        assertEquals("Sun 7 Feb", Words.date(day("2027-02-07")))
        assertEquals("23:20", Words.time(now, KOLKATA))
        assertEquals("00:05", Words.time(at("2026-12-13T00:05"), KOLKATA))
        assertEquals("18:50", Words.time(now, BERLIN))
    }

    @Test fun ago() {
        fun ago(passed: Long) = Words.ago(now - passed, now, KOLKATA)
        assertEquals("just now", ago(-5 * MINUTE))
        assertEquals("just now", ago(MINUTE - 1))
        assertEquals("1 min ago", ago(MINUTE))
        assertEquals("59 min ago", ago(HOUR - 1))
        assertEquals("3 h ago", ago(3 * HOUR + 59 * MINUTE))
        assertEquals("23 h ago", ago(24 * HOUR - 1))
        assertEquals("Sat 23:20", ago(24 * HOUR))
        assertEquals("Tue 09:12", Words.ago(at("2026-12-08T09:12"), now, KOLKATA))
        assertEquals("Sun 6 Dec", Words.ago(at("2026-12-06T09:12"), now, KOLKATA))
    }

    @Test fun days() {
        assertEquals("Every day", Words.days(Repeat.Daily))
        assertEquals("Weekdays", Words.days(Repeat.Weekdays))
        assertEquals("Mon, Thu", Words.days(Repeat.Days(listOf(Weekday.THU, Weekday.MON))))
        assertEquals("On the 14th", Words.days(Repeat.Monthly(14)))
        assertEquals("On the 31st", Words.days(Repeat.Monthly(31)))
        assertEquals("On the 23rd", Words.days(Repeat.Monthly(23)))
        assertEquals("On the 11th", Words.days(Repeat.Monthly(11)))
        assertEquals("Last day of the month", Words.days(Repeat.Monthly(null)))
        assertEquals("Once, Mon 14 Dec", Words.days(Repeat.Once("2026-12-14")))
    }

    private fun home(rule: Rule, at: String?, asleep: String? = null, now: Long = this.now) =
        Words.homeSubtitle(rule, Next(at?.let { at(it) }, at?.let { day(it.take(10)) }), asleep?.let { at(it) }, now, KOLKATA)

    @Test fun homeSubtitles() {
        val sleep = rule(When.Sleep(480))
        val night = at("2026-12-14T00:30")
        assertEquals("07:12 · asleep since 23:12", home(sleep, "2026-12-14T07:12", "2026-12-13T23:12", night))
        assertEquals("8 hours after sleep starts", home(sleep, "2026-12-14T07:12"))
        assertEquals("not for the alarm after the weekend", "8 hours after sleep starts", home(sleep, "2026-12-16T07:12", "2026-12-13T23:12", night))
        assertEquals("off", "8 hours after sleep starts", home(sleep, null, "2026-12-13T23:12", night))
        assertEquals("1 hour before · next Tue 06:30", home(rule(When.Event(60)), "2026-12-15T06:30"))
        assertEquals("1 hour before · next Mon 21 Dec 06:30", home(rule(When.Event(60)), "2026-12-21T06:30"))
        assertEquals("1 hour before", home(rule(When.Event(60)), null))
        val once = rule(When.Time("08:00"), repeat = Repeat.Once("2026-12-14"))
        assertEquals("Tomorrow at 08:00", home(once, "2026-12-14T08:00"))
        assertEquals("Today at 08:00", home(once, "2026-12-14T08:00", now = night))
        assertEquals("Mon 14 Dec at 08:00", home(once, "2026-12-14T08:00", now = at("2026-12-12T23:59")))
        assertEquals("over", "Mon 14 Dec at 08:00", home(once, null))
        assertEquals("Every day at 08:00", home(rule(When.Time("08:00")), "2026-12-14T08:00"))
    }

    @Test fun aRuleFromTheFuture() {
        val raw = buildJsonObject { put("type", "sunrise") }
        val rule = rule(When.Unknown(raw))
        assertEquals("This version of the app doesn't know this kind of rule. Update ClockIt to use it.", Words.explanation(rule))
        assertEquals("Needs a newer app", Words.subtitle(rule))
        assertEquals(Words.explanation(rule), Words.explanation(rule(When.Time("08:00"), repeat = Repeat.Unknown(raw))))
        assertEquals(Words.explanation(rule), Words.explanation(rule(When.Time("08:00"), How.Unknown(raw))))
    }
}
