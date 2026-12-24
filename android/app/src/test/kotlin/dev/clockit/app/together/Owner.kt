package dev.clockit.app.together

import dev.clockit.app.data.Store
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.Base64

/** Talks to the server the way a browser does: keeps cookies, says where a form came from, and shows redirects instead of following them. */
class Browser(val base: String) {
    class Page(val code: Int, val location: String?, val text: String)

    private val client = OkHttpClient.Builder().followRedirects(false).build()
    private val cookies = HashMap<String, String>()

    fun get(path: String) = send(Request.Builder().url(base + path))
    fun form(path: String, vararg fields: Pair<String, String>) =
        post(path, FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build())
    fun json(path: String, body: JsonElement, key: String? = null) = post(path, body.toString().toRequestBody("application/json".toMediaType()), key)

    private fun post(path: String, body: RequestBody, key: String? = null) =
        send(Request.Builder().url(base + path).header("Origin", base).post(body).apply { key?.let { header("Authorization", "Bearer $it") } })

    private fun send(request: Request.Builder): Page {
        if (cookies.isNotEmpty()) request.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        client.newCall(request.header("Accept", "application/json, text/event-stream, text/html").build()).execute().use { answer ->
            for (cookie in answer.headers("Set-Cookie")) cookies[cookie.substringBefore('=')] = cookie.substringAfter('=').substringBefore(';')
            return Page(answer.code, answer.header("Location"), answer.body.string())
        }
    }
}

/** The owner at `/setup`. */
class Owner(private val browser: Browser, private val password: String) {
    /** What the page shows for pairing a phone. */
    class Pairing(val code: String, val qr: String)

    fun signIn() {
        val page = browser.form("/setup/sign-in", "form" to token(browser.get("/setup").text), "password" to password)
        check(page.code in 300..399) { "Sign-in failed with ${page.code}" }
    }

    /** Without a phone, the page makes a new code every time it is loaded. */
    fun pairing(): Pairing {
        var page = browser.get("/setup").text
        if ("Pairing code" !in page) page = browser.form("/setup/pair", "form" to token(page)).text
        return Pairing(find("""aria-label="Pairing code ([\d ]+)"""", page).replace(" ", ""), find("(<svg .*?</svg>)", page))
    }

    fun addLaptop(name: String): String =
        find("(ckd_[\\w-]+)", browser.form("/setup/add-laptop", "form" to token(browser.get("/setup").text), "name" to name).text)

    fun removeEverything() {
        val page = browser.form("/setup/remove-everything", "form" to token(browser.get("/setup").text))
        check(page.code in 300..399) { "Removing everything failed with ${page.code}" }
    }

    /** An agent asks for access, and the owner allows it. */
    fun allow(name: String): Agent {
        val redirect = "http://localhost:5555/callback"
        val client = Store.parse(browser.json("/oauth/register", buildJsonObject {
            put("client_name", name)
            put("redirect_uris", JsonArray(listOf(JsonPrimitive(redirect))))
            put("token_endpoint_auth_method", "none")
        }).text).getValue("client_id").jsonPrimitive.content
        val url64 = Base64.getUrlEncoder().withoutPadding()
        val verifier = url64.encodeToString(java.security.SecureRandom().generateSeed(48))
        val challenge = url64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val ask = (browser.base + "/oauth/authorize").toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code").addQueryParameter("client_id", client).addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("code_challenge", challenge).addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", "xyz").addQueryParameter("resource", browser.base + "/mcp").build()
        val page = browser.get(ask.encodedPath + "?" + ask.encodedQuery).text
        val hidden = Regex("""<input type="hidden" name="([^"]+)" value="([^"]*)"""").findAll(page).map { it.groupValues[1] to plain(it.groupValues[2]) }.toList()
        val answer = browser.form(plain(find("""action="([^"]+)"""", page)), *hidden.toTypedArray(), "password" to password)
        val back = checkNotNull(answer.location) { "The owner's approval was answered with ${answer.code}" }.toHttpUrl()
        check(back.queryParameter("state") == "xyz")
        val tokens = browser.form(
            "/oauth/token", "grant_type" to "authorization_code", "code" to back.queryParameter("code")!!, "redirect_uri" to redirect,
            "client_id" to client, "code_verifier" to verifier, "resource" to browser.base + "/mcp",
        )
        check(tokens.code == 200) { "No token: ${tokens.code}" }
        return Agent(browser, Store.parse(tokens.text).getValue("access_token").jsonPrimitive.content)
    }

    private fun token(page: String) = find("""name="form" value="([^"]+)"""", page)
    private fun find(pattern: String, page: String) =
        checkNotNull(Regex(pattern, RegexOption.DOT_MATCHES_ALL).find(page)) { "The page doesn't have $pattern" }.groupValues[1]
    private fun plain(html: String) = html.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

/** The owner's agent, calling tools over MCP. */
class Agent(private val browser: Browser, private val token: String) {
    class Answer(val text: String, val data: JsonObject, val error: Boolean)

    fun call(tool: String, arguments: String = "{}"): Answer {
        val page = browser.json("/mcp", buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            put("params", buildJsonObject { put("name", tool); put("arguments", Store.parse(arguments)) })
        }, token)
        check(page.code == 200) { "$tool was answered with ${page.code}: ${page.text.take(300)}" }
        val result = checkNotNull(Store.parse(page.text)["result"]) { page.text.take(300) }.jsonObject
        return Answer(
            result.getValue("content").jsonArray.joinToString("\n") { it.jsonObject.getValue("text").jsonPrimitive.content },
            result.getValue("structuredContent").jsonObject,
            result["isError"]?.jsonPrimitive?.contentOrNull == "true",
        )
    }

    /** Like [call], for when the tool has to work. */
    fun ask(tool: String, arguments: String = "{}"): Answer = call(tool, arguments).also { check(!it.error) { "$tool: ${it.text}" } }
}

/** `data.at("phone", "sessions", 0, "from")`, null where there is nothing. */
fun JsonElement.at(vararg path: Any): JsonElement? = path.fold(this as JsonElement?) { here, step ->
    when (step) {
        is Int -> (here as? JsonArray)?.getOrNull(step)
        else -> (here as? JsonObject)?.get(step)
    }.takeIf { it != JsonNull }
}
fun JsonElement.text(vararg path: Any): String? = at(*path)?.jsonPrimitive?.contentOrNull
fun JsonElement.int(vararg path: Any): Int? = at(*path)?.jsonPrimitive?.intOrNull
