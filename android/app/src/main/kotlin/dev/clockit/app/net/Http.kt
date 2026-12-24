package dev.clockit.app.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Http {
    /** Redirects aren't followed: the device key goes to the owner's server and nowhere else. */
    fun client(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    class Answer(val code: Int, val body: String)

    /** Reads at most 16 MB. Cancelling the coroutine cancels the request. */
    suspend fun Call.answer(): Answer = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (waiting.isActive) waiting.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val answer = response.use {
                        val source = it.body.source()
                        if (source.request(MOST + 1)) throw IOException("Answer too long")
                        Answer(it.code, source.readUtf8())
                    }
                    if (waiting.isActive) waiting.resume(answer)
                } catch (e: IOException) {
                    if (waiting.isActive) waiting.resumeWithException(e)
                }
            }
        })
    }

    private const val MOST = 16L * 1024 * 1024
}
