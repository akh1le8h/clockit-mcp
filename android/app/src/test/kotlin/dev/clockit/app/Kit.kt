package dev.clockit.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import dev.clockit.app.alarm.Alarms
import dev.clockit.app.alarm.Brain
import dev.clockit.app.alarm.CoreBrain
import dev.clockit.app.alarm.Notices
import dev.clockit.app.alarm.Payload
import dev.clockit.app.alarm.Ringer
import dev.clockit.app.alarm.Scheduler
import dev.clockit.app.alarm.Slot
import dev.clockit.app.alarm.Sources
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.KeySeal
import dev.clockit.app.data.Prefs
import dev.clockit.app.data.Ring
import dev.clockit.app.data.RingDb
import dev.clockit.app.data.Store
import dev.clockit.core.How
import dev.clockit.core.Interval
import dev.clockit.core.Repeat
import dev.clockit.core.Rule
import dev.clockit.core.When
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.spec.SecretKeySpec

val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

/** "2026-12-14T07:00" in Kolkata. The 14th is a Monday. */
fun at(text: String): Long = LocalDateTime.parse(text).atZone(ZONE).toInstant().toEpochMilli()

fun context(): Context = RuntimeEnvironment.getApplication()
fun minutes(n: Int) = n * 60_000L

class FakeDevice(@Volatile var now: Long) : Device {
    @Volatile var locked = true
    @Volatile var open = true
    @Volatile var zone: ZoneId = ZONE
    override fun now() = now
    override fun zone() = zone
    override fun locked() = locked
    override fun storageOpen() = open
}

class FakeAlarms : Alarms {
    class Set(val at: Long, val payload: Payload?, val rings: Boolean)
    val set = HashMap<Slot, Set>()
    var exact = true
    override fun ring(slot: Slot, at: Long, payload: Payload) { set[slot] = Set(at, payload, true) }
    override fun wake(slot: Slot, at: Long, payload: Payload?) { set[slot] = Set(at, payload, false) }
    override fun cancel(slot: Slot) { set.remove(slot) }
    override fun exactAllowed() = exact
    fun rule(id: String) = set[Slot.Rule(id)]
}

class FakeRinger : Ringer {
    override var ringing: List<Ring> = emptyList()
    var started = 0
    override fun ring(rings: List<Ring>) { ringing = rings; started++ }
    override fun quiet() { ringing = emptyList() }
}

class FakeNotices : Notices {
    val shown = ArrayList<Payload>()
    val cleared = ArrayList<String>()
    val missed = ArrayList<String>()
    val late = ArrayList<String>()
    var snoozed: List<Ring> = emptyList()
    var broken = false
    override fun remind(payload: Payload) { shown += payload }
    override fun clear(ruleId: String) { cleared += ruleId }
    override fun snoozed(rings: List<Ring>) { if (broken) error("a bug") else snoozed = rings }
    override fun missed(title: String, at: Long) { missed += title }
    override fun tooLate(title: String, at: Long) { late += title }
}

class FakeSources : Sources {
    var phone: List<Interval>? = emptyList()
    var laptopAsked = 0
    var calendarAsked = 0
    var onLaptop: suspend () -> Unit = {}
    override suspend fun phoneUse(now: Long) = phone?.filter { it.from <= now }?.map { Interval(it.from, minOf(it.to, now)) }
    override suspend fun lockedSince(since: Long, now: Long) = phone?.any { it.to > since && it.to < now }
    override suspend fun refreshLaptop() { laptopAsked++; onLaptop() }
    override suspend fun refreshCalendar() { calendarAsked++ }
}

/** A phone in a box. [restart] is a reboot or a killed process: only the database survives. */
class Phone(start: String = "2026-12-14T06:00", private var brain: Brain = CoreBrain, private val patience: Long = 12_000) {
    val device = FakeDevice(at(start))
    val db: RingDb = Room.inMemoryDatabaseBuilder(context(), RingDb::class.java).allowMainThreadQueries().build()
    val store = Store(db) { device.now }
    val sources = FakeSources()
    var alarms = FakeAlarms()
    var ringer = FakeRinger()
    var notices = FakeNotices()
    var scheduler = scheduler()

    private fun scheduler() =
        Scheduler(store, device, alarms, ringer, notices, sources, CoroutineScope(SupervisorJob() + Dispatchers.Default), brain, patience)

    suspend fun rules(vararg rules: Rule, rev: Long = 1) = scheduler.rearm(store.replaceRules(rev, rules.toList()))

    suspend fun restart(brain: Brain = this.brain) {
        this.brain = brain
        newProcess()
        scheduler.startOver()
    }

    /** A process that hasn't done anything yet. */
    fun newProcess() {
        alarms = FakeAlarms()
        ringer = FakeRinger()
        notices = FakeNotices()
        scheduler = scheduler()
    }

    /** Lets time pass, and every system alarm that is due go off in order, as Android would. */
    suspend fun until(time: String) {
        val end = at(time)
        while (true) {
            val (slot, alarm) = alarms.set.entries.filter { it.value.at <= end && it.key !is Slot.Chore }.minByOrNull { it.value.at } ?: break
            alarms.set.remove(slot)
            device.now = maxOf(device.now, alarm.at)
            when (slot) {
                is Slot.Rule -> scheduler.goOff(alarm.payload!!)
                is Slot.Snooze -> scheduler.snoozeOver(alarm.payload!!)
                is Slot.Nag -> scheduler.nagAgain(alarm.payload!!)
                else -> scheduler.rearm()
            }
        }
        device.now = end
    }

    /** "rang r1", in the order in which it is reported. */
    suspend fun reports(): List<String> = store.dao.outbox().filter { it.kind == "fired" }.map {
        val json = Store.parse(it.payload)
        fun text(name: String) = json[name].toString().trim('"')
        listOfNotNull(text("result"), text("rule_id"), text("reason").takeIf { it != "null" }).joinToString(" ")
    }
}

fun alarm(
    id: String, time: String = "07:00", title: String = id, repeat: Repeat = Repeat.Daily, snooze: Int = 10, stop: Int = 10,
    whenPart: When = When.Time(time), enabled: Boolean = true, skip: String? = null, version: Int = 1,
) = Rule(id, version, title = title, enabled = enabled, `when` = whenPart, how = How.Alarm(snooze, stop), repeat = repeat, skipDate = skip)

fun notify(id: String, time: String = "07:00", how: How.Notify = How.Notify(), whenPart: When = When.Time(time)) =
    Rule(id, 1, title = id, `when` = whenPart, how = how)

fun history(): HistoryDb = Room.inMemoryDatabaseBuilder(context(), HistoryDb::class.java).allowMainThreadQueries().build()

private var files = 0
fun prefs(seal: KeySeal = seal()): Prefs {
    val file = File(context().cacheDir, "test-${files++}-${System.nanoTime()}.preferences_pb")
    return Prefs(PreferenceDataStoreFactory.create { file }, seal)
}

fun seal() = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES").let { key -> KeySeal { key } }

/** Waits in real time, for things that happen on other threads. */
suspend fun eventually(what: String, millis: Long = 10_000, check: suspend () -> Boolean) {
    val end = System.nanoTime() + millis * 1_000_000
    while (!check()) {
        if (System.nanoTime() > end) throw AssertionError("Didn't happen: $what")
        delay(20)
    }
}
