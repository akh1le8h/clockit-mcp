package dev.clockit.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import kotlinx.coroutines.flow.Flow

/*
 * Everything needed to ring, and nothing else. It lives in device-protected storage, so that alarms
 * ring after a reboot before the phone is unlocked for the first time. Event titles stay out of it, and app names
 * are here only while the owner's choice for an app waits for the server.
 */

/** A rule as the server last sent it. */
@Entity(tableName = "rules")
data class RuleRecord(@PrimaryKey val id: String, val position: Int, val json: String)

/** What the system alarm of a rule is set for. [checkAt]: no time yet, look again then. */
@Entity(tableName = "armed")
data class Armed(
    @PrimaryKey val ruleId: String,
    val version: Int,
    val at: Long?,
    val date: String?,
    val note: String?,
    val checkAt: Long? = null,
)

/** An occurrence that has been dealt with. */
@Entity(tableName = "done", primaryKeys = ["ruleId", "date"])
data class Done(val ruleId: String, val date: String)

/** When an interval rule last fired or was switched on. */
@Entity(tableName = "count_from")
data class CountFrom(@PrimaryKey val ruleId: String, val at: Long)

/** Phone and laptop use of the last two days. */
@Entity(tableName = "activity", primaryKeys = ["source", "start"])
data class UseRecord(val source: String, val start: Long, val end: Long) {
    companion object { const val PHONE = "phone"; const val LAPTOP = "laptop" }
}

/** Calendar events without their titles. */
@Entity(tableName = "events")
data class EventTime(@PrimaryKey val id: String, val start: Long, val end: Long, val allDay: Boolean, val declined: Boolean)

/** An alarm that is ringing or snoozed. */
@Entity(tableName = "rings", primaryKeys = ["ruleId", "date"])
data class Ring(
    val ruleId: String,
    val date: String,
    val title: String,
    val snoozeMin: Int,
    val stopAfterMin: Int,
    val snoozed: Boolean,
    /** Ringing since, or snoozed until. */
    val at: Long,
    val asleepSince: Long? = null,
)

/** A notification that comes back until its condition holds. */
@Entity(tableName = "nags")
data class Nag(
    @PrimaryKey val ruleId: String,
    val date: String,
    val title: String,
    val message: String?,
    val everyMin: Int,
    /** "phone_locked" or "dismissed" */
    val until: String,
    /** How often it has been shown. */
    val count: Int,
    val shownAt: Long,
    val nextAt: Long?,
)

/** Waits here until the server has acknowledged it. */
@Entity(tableName = "outbox", indices = [Index("opId", unique = true)])
data class Outgoing(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val opId: String,
    /** "op", "fired" or "day". A day's payload is only its date. */
    val kind: String,
    val payload: String,
)

@Entity(tableName = "meta")
data class Meta(@PrimaryKey val name: String, val value: String)

@Dao
interface RingDao {
    @Query("SELECT * FROM rules ORDER BY position") suspend fun rules(): List<RuleRecord>
    @Query("SELECT * FROM rules ORDER BY position") fun rulesFlow(): Flow<List<RuleRecord>>
    @Query("DELETE FROM rules") suspend fun clearRules()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putRules(rules: List<RuleRecord>)

    @Query("SELECT * FROM armed") suspend fun armed(): List<Armed>
    @Query("SELECT * FROM armed") fun armedFlow(): Flow<List<Armed>>
    @Query("SELECT * FROM armed WHERE ruleId = :id") suspend fun armed(id: String): Armed?
    @Query("DELETE FROM armed") suspend fun clearArmed()
    @Query("DELETE FROM armed WHERE ruleId = :id") suspend fun deleteArmed(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putArmed(armed: List<Armed>)

    @Query("SELECT * FROM done") suspend fun done(): List<Done>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDone(done: List<Done>)
    @Query("DELETE FROM done WHERE ruleId = :id") suspend fun deleteDone(id: String)
    @Query("DELETE FROM done WHERE date < :date") suspend fun pruneDone(date: String)

    @Query("SELECT * FROM count_from") suspend fun counts(): List<CountFrom>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putCount(count: CountFrom)
    @Query("DELETE FROM count_from WHERE ruleId = :id") suspend fun deleteCount(id: String)

    @Query("SELECT * FROM activity WHERE source = :source ORDER BY start") suspend fun activity(source: String): List<UseRecord>
    @Query("DELETE FROM activity WHERE source = :source") suspend fun clearActivity(source: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putActivity(activity: List<UseRecord>)

    @Query("SELECT * FROM events ORDER BY start") suspend fun events(): List<EventTime>
    @Query("DELETE FROM events") suspend fun clearEvents()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putEvents(events: List<EventTime>)

    @Query("SELECT * FROM rings ORDER BY at") suspend fun rings(): List<Ring>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putRings(rings: List<Ring>)
    @Query("DELETE FROM rings WHERE ruleId = :id AND date = :date") suspend fun deleteRing(id: String, date: String)

    @Query("SELECT * FROM nags") suspend fun nags(): List<Nag>
    @Query("SELECT * FROM nags WHERE ruleId = :id") suspend fun nag(id: String): Nag?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putNag(nag: Nag)
    @Query("DELETE FROM nags WHERE ruleId = :id") suspend fun deleteNag(id: String)

    @Query("SELECT * FROM outbox ORDER BY seq") suspend fun outbox(): List<Outgoing>
    @Query("SELECT * FROM outbox WHERE kind = 'op' ORDER BY seq") fun opsFlow(): Flow<List<Outgoing>>
    @Query("SELECT * FROM outbox WHERE kind = 'op' ORDER BY seq") suspend fun ops(): List<Outgoing>
    @Query("SELECT * FROM outbox WHERE opId = :opId") suspend fun outgoing(opId: String): Outgoing?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun putOutgoing(outgoing: Outgoing)
    @Query("DELETE FROM outbox WHERE opId = :opId") suspend fun deleteOutgoing(opId: String)
    @Query("DELETE FROM outbox") suspend fun clearOutbox()

    @Query("SELECT value FROM meta WHERE name = :name") suspend fun meta(name: String): String?
    @Query("SELECT value FROM meta WHERE name = :name") fun metaFlow(name: String): Flow<String?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMeta(meta: Meta)
    @Query("DELETE FROM meta WHERE name = :name") suspend fun deleteMeta(name: String)
}

@Database(
    entities = [
        RuleRecord::class, Armed::class, Done::class, CountFrom::class, UseRecord::class,
        EventTime::class, Ring::class, Nag::class, Outgoing::class, Meta::class,
    ],
    version = 1,
)
abstract class RingDb : RoomDatabase() {
    abstract fun dao(): RingDao

    companion object {
        /** One entry for every version step. There is no destructive fallback: the rules must survive an update. */
        val MIGRATIONS: Array<Migration> = emptyArray()

        fun open(context: Context): RingDb =
            Room.databaseBuilder(context.createDeviceProtectedStorageContext(), RingDb::class.java, "ring.db")
                .addMigrations(*MIGRATIONS).build()
    }
}
