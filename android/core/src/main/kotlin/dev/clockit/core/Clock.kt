package dev.clockit.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

internal const val SECOND = 1_000L
internal const val MINUTE = 60 * SECOND
internal const val HOUR = 60 * MINUTE

private val CLOCK = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
private val DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

/** "HH:MM", or null when it isn't one. */
internal fun clockOf(text: String?): LocalTime? =
    if (text != null && CLOCK.matches(text)) LocalTime.of(text.substring(0, 2).toInt(), text.substring(3).toInt()) else null

/** "YYYY-MM-DD", or null when there is no such day. */
internal fun dateOf(text: String?): LocalDate? =
    if (text == null || !DATE.matches(text)) null
    else try { LocalDate.parse(text) } catch (_: DateTimeParseException) { null }

/** A local time that doesn't exist is the first instant after the gap. One that occurs twice is the first of the two. */
internal fun instantOf(date: LocalDate, time: LocalTime, zone: ZoneId): Long {
    val local = LocalDateTime.of(date, time)
    val offsets = zone.rules.getValidOffsets(local)
    // The larger offset is the earlier instant
    return if (offsets.isEmpty()) zone.rules.getTransition(local).instant.toEpochMilli()
    else offsets.minOf { local.toInstant(it).toEpochMilli() }
}

internal fun startOf(date: LocalDate, zone: ZoneId): Long = instantOf(date, LocalTime.MIDNIGHT, zone)

internal fun localDate(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

internal fun overlap(a: Interval, from: Long, to: Long): Long = (minOf(a.to, to) - maxOf(a.from, from)).coerceAtLeast(0)
