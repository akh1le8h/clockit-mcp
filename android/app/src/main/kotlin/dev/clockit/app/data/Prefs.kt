package dev.clockit.app.data

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.clockit.app.Log
import dev.clockit.core.Limits
import dev.clockit.ui.Accent
import dev.clockit.ui.Look
import dev.clockit.ui.Theme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.crypto.AEADBadTagException

/** The server this phone is paired with. */
class Account(val server: String, val key: String) {
    // The key must never end up in a log.
    override fun toString() = "Account($server)"
}

/** What the server last said about itself. */
@Serializable
data class ServerStatus(
    val agentConnected: Boolean = false,
    val agentLastSeen: Long? = null,
    val laptops: List<Laptop> = emptyList(),
) {
    @Serializable data class Laptop(val name: String, val lastSeen: Long? = null)
}

/** The look, the pairing and other small things. */
class Prefs(private val data: DataStore<Preferences>, private val seal: KeySeal) {
    data class Link(val server: String?, val rejected: Boolean, val lastSync: Long?, val status: ServerStatus)

    val look: Flow<Look> = data.data.map { p ->
        Look(
            theme = Theme.entries.find { it.name == p[THEME] } ?: Theme.LIGHT,
            accent = Accent.entries.find { it.name == p[ACCENT] } ?: Accent.EMBER,
        )
    }.distinctUntilChanged()

    suspend fun setLook(look: Look) = put { it[THEME] = look.theme.name; it[ACCENT] = look.accent.name }

    val welcomed: Flow<Boolean> = data.data.map { it[WELCOMED] ?: false }.distinctUntilChanged()
    suspend fun setWelcomed() { if (!welcomed.first()) put { it[WELCOMED] = true } }

    /** The owner's daily limits. They stay on the phone. */
    val limits: Flow<Limits> = data.data.map { limits(it[LIMITS]) }.distinctUntilChanged()
    suspend fun setLimits(change: (Limits) -> Limits) = put { it[LIMITS] = Json.encodeToString(Limits.serializer(), change(limits(it[LIMITS]))) }

    /** Getting back in: when the wait began, and until when the phone is free. */
    data class BackIn(val asked: Long?, val freeUntil: Long)

    val backIn: Flow<BackIn> = data.data.map { BackIn(it[ASKED], it[FREE_UNTIL] ?: 0) }.distinctUntilChanged()
    suspend fun askBackIn(at: Long) = put { it[ASKED] = at }
    suspend fun grantBackIn(until: Long) = put { it[FREE_UNTIL] = until; it.remove(ASKED) }

    private fun limits(json: String?) = json?.let {
        try { Json.decodeFromString(Limits.serializer(), it) } catch (_: Exception) { null }
    } ?: Limits()

    val link: Flow<Link> = data.data.map { p ->
        Link(p[SERVER], p[REJECTED] ?: false, p[LAST_SYNC], status(p[STATUS]))
    }.distinctUntilChanged()

    /** Null while not paired, or while the Keystore doesn't answer. Only a key that is lost for good asks for a new pairing. */
    suspend fun account(): Account? {
        val p = data.data.first()
        val server = p[SERVER] ?: return null
        val sealed = p[KEY] ?: return null
        return try {
            Account(server, seal.open(sealed))
        } catch (e: Exception) {
            val lost = e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || e is IllegalArgumentException || e is IndexOutOfBoundsException
            if (lost) {
                Log.e("The device key can't be read any more, the phone has to be paired again")
                setRejected()
            } else {
                Log.w("The device key can't be read right now", e)
            }
            null
        }
    }

    suspend fun pair(account: Account) {
        val sealed = seal.seal(account.key)
        put {
            it[SERVER] = account.server
            it[KEY] = sealed
            it.remove(REJECTED); it.remove(LAST_SYNC); it.remove(STATUS); it.remove(WARNED)
        }
    }

    suspend fun unpair() = put {
        it.remove(SERVER); it.remove(KEY); it.remove(REJECTED); it.remove(LAST_SYNC); it.remove(STATUS); it.remove(WARNED)
    }

    suspend fun rejected() = data.data.first()[REJECTED] ?: false
    suspend fun setRejected() = put { it[REJECTED] = true }

    /** Heard from the server. */
    suspend fun synced(at: Long) = put { it[LAST_SYNC] = at; it.remove(WARNED) }
    suspend fun setStatus(status: ServerStatus) = put { it[STATUS] = Json.encodeToString(ServerStatus.serializer(), status) }

    /** Whether the owner has been told that the server is out of reach, since the last contact. */
    suspend fun warned() = data.data.first()[WARNED] ?: false
    suspend fun setWarned() = put { it[WARNED] = true }

    /** The calendar was read, but the server doesn't have that reading yet. */
    suspend fun calendarWaits() = data.data.first()[CALENDAR_AT]
    suspend fun setCalendarWaits(at: Long?) = put { if (at == null) it.remove(CALENDAR_AT) else it[CALENDAR_AT] = at }

    private suspend fun put(change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) { data.edit { change(it) } }

    private fun status(json: String?) = json?.let {
        try { Json.decodeFromString(ServerStatus.serializer(), it) } catch (_: Exception) { null }
    } ?: ServerStatus()

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val ACCENT = stringPreferencesKey("accent")
        val WELCOMED = booleanPreferencesKey("welcomed")
        val LIMITS = stringPreferencesKey("limits")
        val ASKED = longPreferencesKey("back_in_asked")
        val FREE_UNTIL = longPreferencesKey("free_until")
        val SERVER = stringPreferencesKey("server")
        val KEY = stringPreferencesKey("key")
        val REJECTED = booleanPreferencesKey("rejected")
        val LAST_SYNC = longPreferencesKey("last_sync")
        val STATUS = stringPreferencesKey("status")
        val WARNED = booleanPreferencesKey("warned")
        val CALENDAR_AT = longPreferencesKey("calendar_at")
    }
}
