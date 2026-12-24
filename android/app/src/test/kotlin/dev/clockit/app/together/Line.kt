package dev.clockit.app.together

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

/** The way from the phone to the server, which can break. */
class Line(private val host: String, private val port: Int) : AutoCloseable {
    enum class State { OPEN, NO_SOCKET, DOWN }

    private class Link(val phone: Socket, val server: Socket) {
        fun cut() { phone.close(); server.close() }
    }

    private val door = ServerSocket(0)
    private val pairs = CopyOnWriteArraySet<Link>()
    val address = "http://localhost:${door.localPort}"

    /** Anything but [State.OPEN] also cuts what is connected now. */
    @Volatile var state = State.OPEN
        set(value) {
            field = value
            if (value != State.OPEN) pairs.forEach { it.cut() }
        }

    init {
        thread(isDaemon = true) {
            while (!door.isClosed) {
                val phone = try { door.accept() } catch (_: IOException) { break }
                if (state == State.DOWN) { phone.close(); continue }
                val pair = try { Link(phone, Socket(host, port)) } catch (_: IOException) { phone.close(); continue }
                pairs += pair
                pump(pair, pair.phone, pair.server) { text -> if (text.startsWith("GET /api/ws")) state == State.OPEN else true }
                pump(pair, pair.server, pair.phone) { true }
            }
        }
    }

    private fun pump(pair: Link, from: Socket, to: Socket, passes: (String) -> Boolean) = thread(isDaemon = true) {
        val buffer = ByteArray(65_536)
        try {
            while (true) {
                val size = from.getInputStream().read(buffer)
                if (size < 0 || !passes(String(buffer, 0, minOf(size, 20), Charsets.ISO_8859_1))) break
                to.getOutputStream().write(buffer, 0, size)
            }
        } catch (_: IOException) {
            // Cut.
        }
        pair.cut()
        pairs -= pair
    }

    override fun close() {
        state = State.DOWN
        door.close()
    }
}
