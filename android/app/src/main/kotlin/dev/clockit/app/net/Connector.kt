package dev.clockit.app.net

import dev.clockit.app.Log
import dev.clockit.app.data.Account
import dev.clockit.app.data.Prefs
import dev.clockit.app.net.Http.answer
import dev.clockit.core.ToPhone
import dev.clockit.core.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException

/** Holds the socket to the server open, and speaks over plain HTTPS when there is none. */
class Connector(
    private val client: OkHttpClient,
    private val prefs: Prefs,
    private val sync: Sync,
    private val changes: SharedFlow<Unit>,
    private val scope: CoroutineScope,
    private val backoff: Backoff = Backoff(),
    private val onTooOld: () -> Unit = {},
    private val pingEvery: Long = 4 * 60_000,
    private val pongWithin: Long = 20_000,
) {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val checks = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val http = Mutex()
    /** The owner has been told to update the app. Not again every few minutes. */
    @Volatile private var saidTooOld = false

    /** Connects and stays connected until [stop], or until the server no longer knows this phone. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { loop() }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _connected.value = false
    }

    /** For when the server has to hear another hello: a new time zone, a permission that was given or taken. */
    fun restart() {
        if (job?.isActive != true) return
        stop()
        start()
    }

    /** The network is back or the app was opened: no reason to wait any longer. */
    fun poke() {
        wake.trySend(Unit)
        // After a change of network, a dead socket looks alive until somebody asks.
        checks.tryEmit(Unit)
    }

    private enum class End { LOST, REJECTED, TOO_OLD }

    private suspend fun loop() {
        while (true) {
            val link = prefs.link.first()
            if (link.server == null || link.rejected) return
            val account = prefs.account()
            if (account == null) {
                // Android's Keystore doesn't answer now and then.
                withTimeoutOrNull(backoff.next()) { wake.receive() }
                continue
            }
            val session = Sync.Session()
            val end = try {
                hold(account, session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("The connection failed", e)
                End.LOST
            } finally {
                _connected.value = false
            }
            if (session.greeted) {
                backoff.reset()
                saidTooOld = false
            }
            when (end) {
                End.REJECTED -> return prefs.setRejected()
                End.TOO_OLD -> tooOld()
                End.LOST -> Unit
            }
            val pause = if (end == End.TOO_OLD) 300_000L else backoff.next()
            withTimeoutOrNull(pause) { wake.receive() }
        }
    }

    private fun tooOld() {
        if (!saidTooOld) onTooOld()
        saidTooOld = true
    }

    private sealed interface Event {
        data object Open : Event
        class Text(val text: String) : Event
        class Closed(val end: End) : Event
        data object Changed : Event
        data object Ping : Event
        /** The answer to a ping should be here by now. */
        class Deadline(val ping: Int) : Event
    }

    private suspend fun hold(account: Account, session: Sync.Session): End = coroutineScope {
        val events = Channel<Event>(Channel.UNLIMITED)
        val request = Request.Builder().url(account.server + "/api/ws").header("Authorization", "Bearer ${account.key}").build()
        val socket = client.newWebSocket(request, Listener(events))
        launch { changes.collect { events.trySend(Event.Changed) } }
        launch { while (true) { delay(pingEvery); events.trySend(Event.Ping) } }
        launch { checks.collect { events.trySend(Event.Ping) } }
        try {
            var pings = 0
            var pongs = 0
            var end: End? = null
            while (end == null) {
                val batch = ArrayList<Event>()
                batch += events.receive()
                while (true) batch += events.tryReceive().getOrNull() ?: break

                val messages = ArrayList<ToPhone>()
                var due = 0
                for (event in batch) {
                    when (event) {
                        Event.Open -> socket.send(sync.hello(session))
                        is Event.Text -> if (event.text == "pong") { pongs = pings; sync.heard(session) } else messages += Wire.decode(event.text)
                        Event.Changed -> Unit
                        Event.Ping -> if (session.greeted && pongs == pings) {
                            val ping = ++pings
                            socket.send("ping")
                            launch { delay(pongWithin); events.trySend(Event.Deadline(ping)) }
                        }
                        is Event.Deadline -> due = event.ping
                        is Event.Closed -> end = event.end
                    }
                }
                // Only now, because the answer may be in the same batch.
                if (pongs < due && end == null) end = End.LOST
                sync.receive(messages, session).forEach(socket::send)
                if (session.greeted && end == null) {
                    _connected.value = true
                    sync.waiting(session).forEach(socket::send)
                }
            }
            end
        } finally {
            coroutineContext.cancelChildren()
            socket.cancel()
        }
    }

    private class Listener(private val events: Channel<Event>) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { events.trySend(Event.Open) }
        override fun onMessage(webSocket: WebSocket, text: String) { events.trySend(Event.Text(text)) }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            Log.i("The server closed the connection: $code")
            webSocket.close(1000, null)
            events.trySend(Event.Closed(end(code)))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.i("No connection: ${response?.code ?: t.javaClass.simpleName}")
            events.trySend(Event.Closed(end(4000 + (response?.code ?: 0))))
        }

        /** Refused at the door with 401 or 426 means the same as closed with 4401 or 4426. */
        private fun end(code: Int) = when (code) { 4401 -> End.REJECTED; 4426 -> End.TOO_OLD; else -> End.LOST }
    }

    /** One round over HTTPS. True when the server answered. */
    suspend fun syncOnce(): Boolean = http.withLock {
        if (prefs.rejected()) return@withLock false
        val account = prefs.account() ?: return@withLock false
        val session = Sync.Session()
        // Hello and what waits. If the answer changes something or asks for something, or not everything fitted in,
        // another round follows.
        var extra = emptyList<String>()
        repeat(ROUNDS) { round ->
            val messages = extra + sync.waiting(session)
            if (round > 0 && messages.isEmpty()) return@withLock true
            val answer = try {
                post(account, listOf(sync.hello(session)) + messages)
            } catch (e: IOException) {
                Log.i("No answer to a sync: ${e.javaClass.simpleName}")
                return@withLock false
            }
            when (answer.code) {
                200 -> extra = sync.receive(decode(answer.body), session)
                401 -> { prefs.setRejected(); return@withLock false }
                426 -> { tooOld(); return@withLock false }
                else -> { Log.w("Sync failed: ${answer.code}"); return@withLock false }
            }
            if (round > 0 && !session.more) return@withLock session.greeted
        }
        session.greeted
    }

    private suspend fun post(account: Account, messages: List<String>): Http.Answer {
        val body = messages.joinToString(",", "{\"messages\":[", "]}").toRequestBody(Pairing.JSON)
        val request = Request.Builder().url(account.server + "/api/sync").header("Authorization", "Bearer ${account.key}").post(body).build()
        return client.newCall(request).answer()
    }

    private fun decode(body: String): List<ToPhone> = try {
        dev.clockit.app.data.Store.parse(body).getValue("messages").jsonArray.map { Wire.decode(it.toString()) }
    } catch (e: Exception) {
        Log.w("An answer that isn't ours", e)
        emptyList()
    }

    private companion object {
        /** More than a year of days fits in. */
        const val ROUNDS = 60
    }
}
