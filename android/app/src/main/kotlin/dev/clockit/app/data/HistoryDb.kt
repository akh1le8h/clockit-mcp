package dev.clockit.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/* What the screens show about the past. In the usual storage, so it's only readable after the first unlock. */

/** Day facts, as JSON. */
@Entity(tableName = "days")
data class DayRecord(@PrimaryKey val date: String, val json: String, val final: Boolean)

/** A day the agent has sorted, as JSON. */
@Entity(tableName = "routines")
data class RoutineRecord(@PrimaryKey val date: String, val json: String)

/** The last reading of the calendar. */
@Entity(tableName = "calendar")
data class EventRecord(@PrimaryKey val id: String, val start: Long, val json: String)

/** What the owner says an app counts as. An app that isn't here depends. */
@Entity(tableName = "app_categories")
data class AppCategory(@PrimaryKey val pkg: String, val category: String)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM days WHERE date BETWEEN :from AND :to") fun daysFlow(from: String, to: String): Flow<List<DayRecord>>
    @Query("SELECT * FROM days WHERE date BETWEEN :from AND :to") suspend fun days(from: String, to: String): List<DayRecord>
    @Query("SELECT * FROM days WHERE date = :date") suspend fun day(date: String): DayRecord?
    @Query("SELECT max(date) FROM days WHERE final") suspend fun lastFinal(): String?
    @Query("SELECT date FROM days WHERE final ORDER BY date DESC") suspend fun finalDays(): List<String>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDay(day: DayRecord)
    @Query("DELETE FROM days WHERE date < :date") suspend fun pruneDays(date: String)

    @Query("SELECT * FROM routines WHERE date BETWEEN :from AND :to") fun routinesFlow(from: String, to: String): Flow<List<RoutineRecord>>
    @Query("SELECT * FROM routines WHERE date BETWEEN :from AND :to") suspend fun routines(from: String, to: String): List<RoutineRecord>
    @Query("SELECT * FROM routines WHERE date = :date") suspend fun routine(date: String): RoutineRecord?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putRoutine(routine: RoutineRecord)
    @Query("DELETE FROM routines WHERE date = :date") suspend fun deleteRoutine(date: String)
    @Query("DELETE FROM routines WHERE date < :date") suspend fun pruneRoutines(date: String)
    @Query("DELETE FROM routines") suspend fun clearRoutines()

    @Query("SELECT * FROM calendar WHERE start >= :from AND start < :to ORDER BY start") fun eventsFlow(from: Long, to: Long): Flow<List<EventRecord>>
    @Query("SELECT * FROM calendar ORDER BY start") suspend fun events(): List<EventRecord>
    @Query("DELETE FROM calendar") suspend fun clearEvents()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putEvents(events: List<EventRecord>)
    @Transaction suspend fun replaceEvents(events: List<EventRecord>) {
        clearEvents()
        putEvents(events)
    }

    @Query("SELECT * FROM app_categories") fun appCategoriesFlow(): Flow<List<AppCategory>>
    @Query("SELECT * FROM app_categories") suspend fun appCategories(): List<AppCategory>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAppCategories(categories: List<AppCategory>)
    @Query("DELETE FROM app_categories") suspend fun clearAppCategories()
    @Query("DELETE FROM app_categories WHERE pkg = :pkg") suspend fun deleteAppCategory(pkg: String)
    @Transaction suspend fun replaceAppCategories(categories: List<AppCategory>) {
        clearAppCategories()
        putAppCategories(categories)
    }
}

@Database(entities = [DayRecord::class, RoutineRecord::class, EventRecord::class, AppCategory::class], version = 2)
abstract class HistoryDb : RoomDatabase() {
    abstract fun dao(): HistoryDao

    companion object {
        /** One entry for every version step. */
        val MIGRATIONS: Array<Migration> = arrayOf(
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `app_categories` (`pkg` TEXT NOT NULL, `category` TEXT NOT NULL, PRIMARY KEY(`pkg`))")
                }
            },
        )

        fun open(context: Context): HistoryDb =
            Room.databaseBuilder(context, HistoryDb::class.java, "history.db").addMigrations(*MIGRATIONS).build()
    }
}
