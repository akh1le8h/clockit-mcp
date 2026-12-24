package dev.clockit.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

val KOLKATA: ZoneId = ZoneId.of("Asia/Kolkata")
val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

/** "2026-12-14T07:12" to an instant, with the core's own reading of gaps. */
fun at(local: String, zone: ZoneId = KOLKATA): Long =
    LocalDateTime.parse(local).let { instantOf(it.toLocalDate(), it.toLocalTime(), zone) }

fun day(text: String): LocalDate = LocalDate.parse(text)

fun use(from: String, to: String, zone: ZoneId = KOLKATA) = Interval(at(from, zone), at(to, zone))

/** For messages that can be read. */
fun local(at: Long?, zone: ZoneId = KOLKATA): String? =
    at?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().toString() }

fun rule(
    whenPart: When?, how: How? = How.Alarm(), repeat: Repeat = Repeat.Daily, id: String = "r", skip: String? = null,
    enabled: Boolean = true, updatedAt: Long = 0,
) = Rule(id = id, title = id, `when` = whenPart, how = how, repeat = repeat, skipDate = skip, enabled = enabled, updatedAt = updatedAt)

fun event(start: String, id: String = start, allDay: Boolean = false, declined: Boolean = false, zone: ZoneId = KOLKATA) =
    CalendarEvent(id, "Event", at(start, zone), at(start, zone) + 3_600_000, allDay, declined)

fun world(
    now: String, vararg rules: Rule, phone: List<Interval>? = emptyList(), laptop: List<Interval> = emptyList(),
    events: List<CalendarEvent>? = null, done: Map<String, Set<LocalDate>> = emptyMap(), countFrom: Map<String, Long> = emptyMap(),
    zone: ZoneId = KOLKATA,
) = World(at(now, zone), zone, rules.toList(), phone, laptop, events, done, countFrom)
