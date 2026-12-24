package dev.clockit.app

/** Never pass anything secret or personal: no keys, no titles, no addresses. */
object Log {
    private const val TAG = "ClockIt"
    fun i(message: String) { android.util.Log.i(TAG, message) }
    fun w(message: String, error: Throwable? = null) { android.util.Log.w(TAG, message, error) }
    fun e(message: String, error: Throwable? = null) { android.util.Log.e(TAG, message, error) }
}

/** Runs [block], logs what it throws and gives back null. For everything that may fail without an alarm depending on it. */
suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Throwable) {
    Log.w("$what failed", e)
    null
}
