package dev.clockit.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Never pass anything secret or personal: no keys, no titles, no addresses. Of an error, only its kind and place are
 * written down, because messages quote: a JSON error the text it stumbled over, a network error the address.
 */
object Log {
    private const val TAG = "ClockIt"
    fun i(message: String) { android.util.Log.i(TAG, message) }
    fun w(message: String, error: Throwable? = null) { android.util.Log.w(TAG, message + about(error)) }
    fun e(message: String, error: Throwable? = null) { android.util.Log.e(TAG, message + about(error)) }

    internal fun about(error: Throwable?): String = generateSequence(error) { it.cause }.take(4).joinToString("") { e ->
        ": " + e.javaClass.name + e.stackTrace.take(12).joinToString("") { "\n    at $it" }
    }
}

/** Runs [block], logs what it throws and gives back null. For everything that may fail without an alarm depending on it. */
suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
    block()
} catch (e: Throwable) {
    // Thrown on when this work itself was called off, but not when something else was: a closed database throws the same.
    currentCoroutineContext().ensureActive()
    Log.w("$what failed", e)
    null
}
