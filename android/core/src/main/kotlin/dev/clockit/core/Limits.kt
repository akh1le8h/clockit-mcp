package dev.clockit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** How long the owner allows themself in a day, in minutes. Null or absent is no limit. */
@Serializable
data class Limits(val day: Int? = null, val apps: Map<String, Int> = emptyMap()) {
    val none: Boolean get() = day == null && apps.isEmpty()
}

/** What has to go over the screen, and how much was allowed. */
sealed interface Cover {
    val minutes: Int

    data class Day(override val minutes: Int) : Cover
    data class App(val pkg: String, override val minutes: Int) : Cover
}

/** Screen time limits, as in docs/RULES.md. */
object Limiting {
    /** A limit day begins then. */
    private val RESET = LocalTime.of(4, 0)

    /** Before the phone can be used again. */
    const val WAIT = 5 * MINUTE
    /** How long the sentence can be typed after the wait. */
    const val OFFER = 10 * MINUTE
    /** How long the phone is free after it. */
    const val GRACE = 15 * MINUTE

    fun dayStart(now: Long, zone: ZoneId): Long {
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val today = instantOf(date, RESET, zone)
        return if (now >= today) today else instantOf(date.minusDays(1), RESET, zone)
    }

    /**
     * [front] is the app in front, [used] how long each app has been in front since [dayStart]. Apps in [free] are never
     * covered and their time doesn't count. Until [freeUntil] the day's limit rests.
     */
    fun cover(limits: Limits, front: String?, used: Map<String, Long>, free: Set<String>, freeUntil: Long, now: Long): Cover? {
        if (front != null && front in free) return null
        val day = limits.day
        if (day != null && now >= freeUntil && used.filterKeys { it !in free }.values.sum() >= day * MINUTE) return Cover.Day(day)
        val pkg = front ?: return null
        val own = limits.apps[pkg] ?: return null
        return if ((used[pkg] ?: 0) >= own * MINUTE) Cover.App(pkg, own) else null
    }

    /** Whether the wait that began at [asked] still counts: it isn't over, or the sentence can still be typed. */
    fun waiting(asked: Long?, now: Long): Boolean = asked != null && now >= asked && now < asked + WAIT + OFFER

    /** The words have to be right, not the capitals and the punctuation. */
    fun matches(typed: String, sentence: String): Boolean = words(typed) == words(sentence)

    private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
}
