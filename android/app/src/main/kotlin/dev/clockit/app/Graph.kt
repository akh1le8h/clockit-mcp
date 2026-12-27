package dev.clockit.app

import android.content.Context
import android.os.Build
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.clockit.app.alarm.AlarmSound
import dev.clockit.app.alarm.Chores
import dev.clockit.app.alarm.PhoneRinger
import dev.clockit.app.alarm.Scheduler
import dev.clockit.app.alarm.Sources
import dev.clockit.app.alarm.SystemAlarms
import dev.clockit.app.data.AppChoices
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.KeySeal
import dev.clockit.app.data.Prefs
import dev.clockit.app.data.RingDb
import dev.clockit.app.data.Store
import dev.clockit.app.limit.LimitService
import dev.clockit.app.net.ConnectionService
import dev.clockit.app.net.Connector
import dev.clockit.app.net.Http
import dev.clockit.app.net.Pairing
import dev.clockit.app.net.Sync
import dev.clockit.app.net.Work
import dev.clockit.app.notice.Notifications
import dev.clockit.app.notice.Summaries
import dev.clockit.app.phone.DayKeeper
import dev.clockit.app.phone.Permissions
import dev.clockit.app.phone.PhoneCalendar
import dev.clockit.app.phone.PhoneUsage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Puts the parts together. What ringing needs is made at once and works before the first unlock. Everything lazy below
 * needs the storage that opens with the first unlock, so nothing on the way to a ringing alarm may touch it.
 */
class Graph(private val context: Context, val device: Device, seal: () -> KeySeal) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Something failed in the background", e) })
    val notifications = Notifications(context)
    val notices get() = notifications
    val store = Store(RingDb.open(context), device::now)
    val usage = PhoneUsage(context)
    val ringer: PhoneRinger = PhoneRinger(context, scope, notifications, AlarmSound(context, scope), device::now) { nobodyAnswered() }

    private suspend fun nobodyAnswered() = scheduler.nobodyAnswered()

    private val sources = object : Sources {
        override suspend fun phoneUse(now: Long) = usage.activity(now)
        override suspend fun lockedSince(since: Long, now: Long) = usage.lockedSince(since, now)
        override suspend fun refreshLaptop() { connector.syncOnce() }
        override suspend fun refreshCalendar() { if (device.storageOpen()) readCalendar() }
    }
    val scheduler: Scheduler = Scheduler(store, device, SystemAlarms(context), ringer, notifications, sources, scope)

    // After the first unlock

    val history by lazy { HistoryDb.open(context) }
    val prefs by lazy {
        val file = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ) { context.preferencesDataStoreFile("settings") }
        Prefs(file, seal())
    }
    val permissions by lazy { Permissions(context, usage) }
    val calendar by lazy { PhoneCalendar(context, history, store, device) }
    val days by lazy { DayKeeper(history, store, device, usage::events, usage::ignored, usage::name) }
    val choices by lazy { AppChoices(history, store, usage::name) }
    private val http by lazy { Http.client() }
    private val sync by lazy {
        Sync(store, history, prefs, scheduler, days, choices, calendar::read, permissions::forServer, device, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    }
    val connector by lazy { Connector(http, prefs, sync, scheduler.changes, scope, onTooOld = notifications::tooOld) }
    val pairing by lazy { Pairing(http, phoneName(), BuildConfig.VERSION_NAME, BuildConfig.DEBUG) }
    private val summaries by lazy { Summaries(context, history, store, choices, prefs, device, notifications) }
    val clockIt by lazy { PhoneClockIt(context, this) }

    private fun phoneName(): String {
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar(Char::uppercase)
        return (if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().take(60).ifEmpty { "Android" }
    }

    /** Reads the calendar and tells the server when there is a new reading. */
    suspend fun readCalendar() {
        val reading = calendar.read() ?: return
        prefs.setCalendarWaits(reading.at)
        scheduler.changed()
    }

    init {
        // Whenever the alarms are set, Home says anew what may keep them from ringing.
        scope.launch { scheduler.changes.collect { attempt("Looking at the permissions") { permissions.refresh() } } }
    }

    /** All storage is open: start everything that isn't about ringing. Safe to repeat. */
    fun unlocked() {
        if (!device.storageOpen()) return
        Work.schedule(context)
        scope.launch { attempt("Connecting") { connect() } }
        scope.launch { attempt("Upkeep") { upkeep() } }
    }

    /** Starts the service that keeps the socket, if there is a server to talk to. */
    suspend fun connect() {
        val link = prefs.link.first()
        val on = link.server != null && !link.rejected
        Work.syncing(context, on)
        if (on) ConnectionService.start(context)
    }

    suspend fun disconnect() {
        connector.stop()
        ConnectionService.stop(context)
        Work.syncing(context, false)
    }

    /** Starts or stops the service that covers apps whose time is up. */
    suspend fun watchLimits() = LimitService.set(context, !prefs.limits.first().none && usage.allowed() && permissions.overlay())

    /** What is due every few hours and whenever there is a chance. */
    suspend fun upkeep() {
        if (!device.storageOpen()) return
        attempt("Watching the limits") { watchLimits() }
        attempt("Collecting days") { days.collect() }
        attempt("Checking the contact") { summaries.checkContact(prefs.link.first()) }
        attempt("Setting the alarms") { scheduler.rearm() }
    }

    suspend fun chore(name: String) {
        try {
            if (!device.storageOpen()) return
            when (name) {
                Chores.SUMMARY -> {
                    attempt("Collecting days") { days.collect() }
                    summaries.daily()
                }
                Chores.DAY_END -> upkeep()
                Chores.CALENDAR -> readCalendar()
                Chores.WEEKLY -> {
                    attempt("Collecting days") { days.collect() }
                    summaries.weekly()
                }
            }
        } finally {
            scheduler.choreDone(name)
            scheduler.rearm()
        }
    }
}
