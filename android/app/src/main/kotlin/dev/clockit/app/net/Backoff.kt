package dev.clockit.app.net

import kotlin.math.min
import kotlin.random.Random

/** 1, 2, 4 … 300 seconds, each shortened by up to a quarter so that not everybody comes back at once. */
class Backoff(private val random: Random = Random.Default) {
    private var tries = 0
    fun reset() { tries = 0 }
    fun next(): Long {
        val full = min(300_000L, 1000L shl min(tries, 9))
        tries++
        return full - random.nextLong(full / 4 + 1)
    }
}
