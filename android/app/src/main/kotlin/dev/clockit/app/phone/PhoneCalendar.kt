package dev.clockit.app.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import dev.clockit.app.Device
import dev.clockit.app.data.EventRecord
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.Store
import dev.clockit.core.CalendarEvent
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Reads the coming 14 days of the phone's calendar. Never writes to it. */
class PhoneCalendar(private val context: Context, private val history: HistoryDb, private val store: Store, private val device: Device) {
    data class Reading(val at: Long, val from: String, val to: String, val events: List<CalendarEvent>)

    fun allowed() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * Reads and stores. Null without permission, and then what was stored is gone. Throws when the calendar doesn't
     * answer. Then what is stored stays: an empty calendar would silence the event alarms.
     */
    suspend fun read(): Reading? {
        if (!allowed()) {
            store.putEvents(null)
            history.dao().clearEvents()
            return null
        }
        val now = device.now()
        val today = device.today()
        val zone = device.zone()
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.plusDays(DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from); ContentUris.appendId(it, to) }.build()
        val events = context.contentResolver.query(uri, COLUMNS, "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC")
            ?.use { map(it, zone) } ?: throw IOException("The calendar doesn't answer")
        store.putEvents(events)
        history.dao().replaceEvents(events.map { EventRecord(it.id, it.start, JSON.encodeToString(CalendarEvent.serializer(), it)) })
        return Reading(now, today.toString(), today.plusDays(DAYS - 1).toString(), events)
    }

    companion object {
        const val DAYS = 14L
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        internal val COLUMNS = arrayOf(
            Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY,
            Instances.STATUS, Instances.SELF_ATTENDEE_STATUS, Instances.CALENDAR_DISPLAY_NAME,
        )

        fun stored(record: EventRecord): CalendarEvent? =
            try { JSON.decodeFromString(CalendarEvent.serializer(), record.json) } catch (_: Exception) { null }

        internal fun map(cursor: Cursor, zone: ZoneId): List<CalendarEvent> = buildList {
            while (cursor.moveToNext()) {
                if (!cursor.isNull(5) && cursor.getInt(5) == CalendarContract.Events.STATUS_CANCELED) continue
                val allDay = cursor.getInt(4) == 1
                val begin = cursor.getLong(2)
                add(
                    CalendarEvent(
                        // A repeating event has one id for all its times.
                        id = "${cursor.getLong(0)}_$begin",
                        title = cursor.getString(1).orEmpty(),
                        start = if (allDay) local(begin, zone) else begin,
                        end = if (allDay) local(cursor.getLong(3), zone) else cursor.getLong(3),
                        allDay = allDay,
                        declined = !cursor.isNull(6) && cursor.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                        calendar = cursor.getString(7),
                    ),
                )
            }
        }.distinctBy { it.id }

        /** Android notes whole days in UTC. */
        private fun local(utc: Long, zone: ZoneId) =
            Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    }
}
