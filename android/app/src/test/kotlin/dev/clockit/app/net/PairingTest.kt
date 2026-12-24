package dev.clockit.app.net

import dev.clockit.ui.PairResult
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PairingTest {
    private val server = MockWebServer()
    private val pairing = Pairing(Http.client(), "Pixel 9", "0.1.0", allowLocalHttp = true)
    private lateinit var origin: String

    @Before fun start() { server.start(); origin = "http://localhost:${server.port}" }
    @After fun stop() = server.close()

    private fun answer(code: Int, body: String = "") = server.enqueue(MockResponse.Builder().code(code).body(body).build())
    private fun healthy() = answer(200, """{"ok":true,"name":"clockit","proto":1}""")
    private fun pair(address: String = origin, code: String = "482913") = runBlocking { pairing.pair(address, code) }

    @Test fun `with a code`() {
        healthy()
        answer(200, """{"device_id":"d_1","key":"ckd_d_1_abc","server":"$origin","mcp_url":"$origin/mcp"}""")
        val outcome = pair(code = "482 913")
        assertEquals(PairResult.OK, outcome.result)
        assertEquals("ckd_d_1_abc", outcome.account!!.key)
        assertEquals(origin, outcome.account!!.server)
        assertEquals("/health", server.takeRequest().target)
        val request = server.takeRequest()
        assertEquals("/api/pair", request.target)
        assertEquals("""{"code":"482913","name":"Pixel 9","kind":"phone","app":"0.1.0"}""", request.body!!.utf8())
        assertNull(request.headers["Authorization"])
    }

    @Test fun `with a QR code`() {
        healthy()
        answer(200, """{"key":"ckd_d_1_abc"}""")
        val link = "clockit://pair?v=1&u=${java.net.URLEncoder.encode(origin, "UTF-8")}&s=s3cret_"
        assertEquals(PairResult.OK, pair(link, "").result)
        server.takeRequest()
        assertTrue(server.takeRequest().body!!.utf8().contains(""""secret":"s3cret_""""))
    }

    @Test fun `with a wrong code`() { healthy(); answer(403, """{"error":"bad_code"}"""); assertEquals(PairResult.BAD_CODE, pair().result) }
    @Test fun `after too many tries`() { healthy(); answer(429); assertEquals(PairResult.LOCKED, pair().result) }
    @Test fun `with a newer server`() { answer(200, """{"ok":true,"name":"clockit","proto":2}"""); assertEquals(PairResult.SERVER_TOO_NEW, pair().result) }
    @Test fun `with something else`() { answer(200, "<html>Hello</html>"); assertEquals(PairResult.NOT_CLOCKIT, pair().result) }
    @Test fun `with a server without us`() { answer(404); assertEquals(PairResult.NOT_CLOCKIT, pair().result) }
    @Test fun `with a server in trouble`() { answer(503); assertEquals(PairResult.UNREACHABLE, pair().result) }

    @Test fun `redirects aren't followed`() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "$origin/other").build())
        assertEquals(PairResult.NOT_CLOCKIT, pair().result)
        assertEquals(1, server.requestCount)
    }

    @Test fun `without a server`() {
        server.close()
        assertEquals(PairResult.UNREACHABLE, pair().result)
    }

    @Test fun `addresses that aren't tried`() {
        assertEquals(PairResult.NOT_HTTPS, pair("http://clockit.example.com").result)
        assertEquals(PairResult.BAD_ADDRESS, pair("not an address").result)
        assertEquals(PairResult.BAD_ADDRESS, pair("").result)
        val release = Pairing(Http.client(), "Pixel 9", "0.1.0", allowLocalHttp = false)
        assertEquals(PairResult.NOT_HTTPS, runBlocking { release.pair(origin, "482913") }.result)
        assertEquals(0, server.requestCount)
    }
}
