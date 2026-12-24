package dev.clockit.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import dev.clockit.app.alarm
import dev.clockit.app.context
import dev.clockit.core.Wire
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Every version of the databases that ever was opens with today's app, and what it held is still there. */
@RunWith(RobolectricTestRunner::class)
class SchemaTest {
    private fun versions(name: String): List<File> =
        File("schemas/dev.clockit.app.data.$name").listFiles().orEmpty().sortedBy { it.nameWithoutExtension.toInt() }.also { assertTrue(it.isNotEmpty()) }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    /** Makes the file as that version did, and puts something in. */
    private fun old(schema: File, name: String, vararg inserts: String) {
        context().deleteDatabase(name)
        val database = Store.parse(schema.readText()).getValue("database").jsonObject
        val db = context().openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        for (entity in database.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.text("tableName")
            db.execSQL(entity.text("createSql").replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject.text("createSql").replace("\${TABLE_NAME}", table)) }
        }
        database.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
        inserts.forEach(db::execSQL)
        db.version = database.text("version").toInt()
        db.close()
    }

    private inline fun <reified T : RoomDatabase> open(name: String, migrations: Array<Migration>): T =
        Room.databaseBuilder(context(), T::class.java, name).addMigrations(*migrations).allowMainThreadQueries().build()

    @Test fun `rules survive every update`() = runBlocking {
        for (schema in versions("RingDb")) {
            val rule = alarm("a", title = "Up")
            old(schema, "old-ring.db", "INSERT INTO rules (id, position, json) VALUES ('a', 0, '${Wire.ruleToJson(rule)}')")
            val db = open<RingDb>("old-ring.db", RingDb.MIGRATIONS)
            assertEquals(listOf(rule), Store(db) { 0 }.rules())
            db.close()
        }
    }

    @Test fun `days survive every update`() = runBlocking {
        for (schema in versions("HistoryDb")) {
            old(schema, "old-history.db", "INSERT INTO days (date, json, final) VALUES ('2026-12-13', '{}', 1)")
            val db = open<HistoryDb>("old-history.db", HistoryDb.MIGRATIONS)
            assertEquals("2026-12-13", db.dao().lastFinal())
            db.dao().putAppCategories(listOf(AppCategory("video", "wasted")))
            assertEquals(1, db.dao().appCategories().size)
            db.close()
        }
    }
}
