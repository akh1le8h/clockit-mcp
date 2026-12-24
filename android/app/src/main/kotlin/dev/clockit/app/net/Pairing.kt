package dev.clockit.app.net

import dev.clockit.app.Log
import dev.clockit.app.data.Account
import dev.clockit.app.data.Store
import dev.clockit.app.net.Http.answer
import dev.clockit.core.PairLink
import dev.clockit.ui.PairResult
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** Swaps a QR code or a 6-digit code for a device key. */
class Pairing(
    private val client: OkHttpClient,
    private val phoneName: String,
    private val appVersion: String,
    /** http:// to this computer, for trying things out. Debug builds only. */
    private val allowLocalHttp: Boolean,
) {
    class Outcome(val result: PairResult, val account: Account? = null)

    suspend fun pair(address: String, secretOrCode: String): Outcome {
        val link = PairLink.parse(address, allowLocalHttp)
        val origin = link?.server ?: PairLink.origin(address, allowLocalHttp)
            ?: return Outcome(if (address.trim().startsWith("http://", ignoreCase = true)) PairResult.NOT_HTTPS else PairResult.BAD_ADDRESS)
        val secret = link?.secret ?: secretOrCode.trim()
        return try {
            val health = client.newCall(Request.Builder().url("$origin/health").build()).answer()
            val about = if (health.code == 200) json(health.body) else null
            if (about?.get("ok")?.jsonPrimitive?.booleanOrNull != true || about["name"]?.jsonPrimitive?.contentOrNull != "clockit") {
                return Outcome(if (health.code in 500..599) PairResult.UNREACHABLE else PairResult.NOT_CLOCKIT)
            }
            if ((about["proto"]?.jsonPrimitive?.intOrNull ?: 1) > PROTO) return Outcome(PairResult.SERVER_TOO_NEW)
            swap(origin, secret)
        } catch (e: IOException) {
            Log.w("Pairing: no answer (${e.javaClass.simpleName})")
            Outcome(PairResult.UNREACHABLE)
        } catch (e: IllegalArgumentException) {
            Outcome(PairResult.NOT_CLOCKIT)
        }
    }

    private suspend fun swap(origin: String, secret: String): Outcome {
        val body = buildJsonObject {
            put(if (CODE.matches(secret)) "code" else "secret", secret.replace(" ", ""))
            put("name", phoneName)
            put("kind", "phone")
            put("app", appVersion)
        }.toString().toRequestBody(JSON)
        val answer = client.newCall(Request.Builder().url("$origin/api/pair").post(body).build()).answer()
        return when (answer.code) {
            200 -> {
                val key = json(answer.body)?.get("key")?.jsonPrimitive?.contentOrNull
                if (key == null || !key.startsWith("ckd_")) Outcome(PairResult.NOT_CLOCKIT) else Outcome(PairResult.OK, Account(origin, key))
            }
            400, 403 -> Outcome(PairResult.BAD_CODE)
            426 -> Outcome(PairResult.SERVER_TOO_NEW)
            429 -> Outcome(PairResult.LOCKED)
            in 500..599 -> Outcome(PairResult.UNREACHABLE)
            else -> Outcome(PairResult.NOT_CLOCKIT)
        }
    }

    private fun json(text: String) = try { Store.parse(text) } catch (_: Exception) { null }

    companion object {
        const val PROTO = 1
        internal val JSON = "application/json; charset=utf-8".toMediaType()
        private val CODE = Regex("""\d{3} ?\d{3}""")
    }
}
