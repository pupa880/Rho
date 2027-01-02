package app.rho.platform

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import app.rho.core.protocol.connectors.device.CalendarAccountInfo
import app.rho.core.protocol.connectors.device.CalendarEventDetail
import app.rho.core.protocol.connectors.device.CalendarEventSummary
import app.rho.core.protocol.connectors.device.CalendarWriteResult
import app.rho.core.protocol.connectors.device.DeviceTimeParser
import java.util.TimeZone

internal object AndroidDeviceCalendarHelper {

    fun listCalendars(context: Context): Result<List<CalendarAccountInfo>> = runCatching {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val items = ArrayList<CalendarAccountInfo>()
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val access = c.getInt(4)
                items.add(
                    CalendarAccountInfo(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty().ifBlank { "Calendar ${c.getLong(0)}" },
                        accountName = c.getString(2).orEmpty(),
                        isPrimary = c.getInt(3) == 1,
                        canWrite = access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
                    )
                )
            }
        }
        items
    }

    fun listEvents(
        context: Context,
        fromEpochMs: Long,
        toEpochMs: Long,
        calendarId: Long?,
        query: String?,
        limit: Int,
    ): Result<List<CalendarEventSummary>> = runCatching {
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, fromEpochMs)
        ContentUris.appendId(builder, toEpochMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        val selection = if (calendarId != null) "${CalendarContract.Instances.CALENDAR_ID} = ?" else null
        val selectionArgs = calendarId?.let { arrayOf(it.toString()) }
        val needle = query?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        val items = ArrayList<CalendarEventSummary>()

        context.contentResolver.query(
            builder.build(),
            projection,
            selection,
            selectionArgs,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && items.size < limit) {
                val title = c.getString(2).orEmpty()
                val loc = c.getString(6).orEmpty()
                if (needle != null && !title.lowercase().contains(needle) && !loc.lowercase().contains(needle)) {
                    continue
                }
                items.add(
                    CalendarEventSummary(
                        id = c.getLong(0),
                        calendarId = c.getLong(1),
                        title = title,
                        start = DeviceTimeParser.formatEpochMs(c.getLong(3)),
                        end = DeviceTimeParser.formatEpochMs(c.getLong(4)),
                        allDay = c.getInt(5) == 1,
                        location = loc,
                    )
                )
            }
        }
        items
    }

    fun getEvent(context: Context, eventId: Long): Result<CalendarEventDetail?> = runCatching {
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.CALENDAR_DISPLAY_NAME,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_TIMEZONE,
        )
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@runCatching null
            val startMs = c.getLong(4)
            val endMs = if (c.isNull(5)) startMs + 3_600_000L else c.getLong(5)
            CalendarEventDetail(
                id = c.getLong(0),
                calendarId = c.getLong(1),
                calendarName = c.getString(2).orEmpty(),
                title = c.getString(3).orEmpty(),
                start = DeviceTimeParser.formatEpochMs(startMs),
                end = DeviceTimeParser.formatEpochMs(endMs),
                allDay = c.getInt(6) == 1,
                location = c.getString(7).orEmpty(),
                description = c.getString(8).orEmpty(),
                timezone = c.getString(9).orEmpty(),
            )
        }
    }

    internal data class CalendarEventCreateParams(
        val title: String,
        val startEpochMs: Long,
        val endEpochMs: Long,
        val allDay: Boolean,
        val location: String?,
        val description: String?,
        val calendarId: Long?,
        val reminderMinutes: Int?,
    )

    fun createEvent(
        context: Context,
        params: CalendarEventCreateParams,
    ): Result<CalendarWriteResult> = runCatching {
        val targetCalId = params.calendarId ?: findDefaultWritableCalendarId(context)
            ?: throw IllegalStateException("No writable calendar account found on this device.")
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, targetCalId)
            put(CalendarContract.Events.TITLE, params.title)
            put(CalendarContract.Events.DTSTART, params.startEpochMs)
            put(CalendarContract.Events.DTEND, params.endEpochMs)
            put(CalendarContract.Events.ALL_DAY, if (params.allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (params.allDay) "UTC" else TimeZone.getDefault().id)
            if (!params.location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, params.location)
            if (!params.description.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, params.description)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw IllegalStateException("Calendar provider rejected event insertion.")
        val eventId = ContentUris.parseId(uri)
        if (params.reminderMinutes != null) {
            val remValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, params.reminderMinutes)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues)
        }
        CalendarWriteResult(
            mode = "direct",
            eventId = eventId,
            title = params.title,
            start = DeviceTimeParser.formatEpochMs(params.startEpochMs),
            end = DeviceTimeParser.formatEpochMs(params.endEpochMs),
        )
    }

    fun updateEvent(
        context: Context,
        eventId: Long,
        title: String?,
        startEpochMs: Long?,
        endEpochMs: Long?,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult> = runCatching {
        val values = ContentValues().apply {
            if (title != null) put(CalendarContract.Events.TITLE, title)
            if (startEpochMs != null) put(CalendarContract.Events.DTSTART, startEpochMs)
            if (endEpochMs != null) put(CalendarContract.Events.DTEND, endEpochMs)
            if (location != null) put(CalendarContract.Events.EVENT_LOCATION, location)
            if (description != null) put(CalendarContract.Events.DESCRIPTION, description)
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val updated = context.contentResolver.update(uri, values, null, null)
        if (updated <= 0) throw IllegalStateException("Calendar event $eventId was not found or cannot be modified.")
        val fresh = getEvent(context, eventId).getOrNull()
        CalendarWriteResult(
            mode = "direct",
            eventId = eventId,
            title = fresh?.title ?: title.orEmpty(),
            start = fresh?.start ?: startEpochMs?.let { DeviceTimeParser.formatEpochMs(it) }.orEmpty(),
            end = fresh?.end ?: endEpochMs?.let { DeviceTimeParser.formatEpochMs(it) }.orEmpty(),
        )
    }

    fun deleteEvent(context: Context, eventId: Long): Result<Boolean> = runCatching {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        context.contentResolver.delete(uri, null, null) > 0
    }

    fun openInsertFallback(
        context: Context,
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        allDay: Boolean,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult> = runCatching {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startEpochMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endEpochMs)
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
            if (!location.isNullOrBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            if (!description.isNullOrBlank()) putExtra(CalendarContract.Events.DESCRIPTION, description)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        CalendarWriteResult(
            mode = "intent_fallback",
            title = title,
            start = DeviceTimeParser.formatEpochMs(startEpochMs),
            end = DeviceTimeParser.formatEpochMs(endEpochMs),
            note = "WRITE_CALENDAR permission not granted; opened system calendar editor for manual confirmation.",
        )
    }

    private fun findDefaultWritableCalendarId(context: Context): Long? {
        val list = listCalendars(context).getOrNull().orEmpty().filter { it.canWrite }
        return list.firstOrNull { it.isPrimary }?.id ?: list.firstOrNull()?.id
    }
}
