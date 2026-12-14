package io.github.ddastoor.eventtracker.integrations

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** Candidate row from `CalendarContract.Events` considered for auto-linking a newly saved event. */
data class CalendarCandidate(
    val calendarEventId: Long,
    val title: String,
    val startMillis: Long,
    val isDeleted: Boolean = false,
)

/**
 * Pure, deterministic reconciliation engine for 2-way Google Calendar and Google Tasks sync.
 */
object ExternalScheduleReconciler {
    const val RESCHEDULE_THRESHOLD_SECONDS: Long = 60L
    const val AUTO_LINK_MAX_DELTA_SECONDS: Long = 24L * 3600L
    private const val SCHEDULED_PREFIX = "Scheduled:"
    private val taskTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val taskDateTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy '·' h:mm a", Locale.US)

    /**
     * Selects the best matching Google Calendar candidate for auto-linking an event created via
     * the Google Calendar composer intent.
     *
     * Filters out deleted rows and [excludedIds], matches trimmed [typeName] case-insensitively,
     * requires `abs(startMillis / 1000L - expectedTimestampSeconds) <= maxDeltaSeconds`, and picks
     * the closest start time (tie-breaking by highest [CalendarCandidate.calendarEventId]).
     */
    fun selectBestMatchingCalendarEvent(
        typeName: String,
        expectedTimestampSeconds: Long,
        candidates: List<CalendarCandidate>,
        excludedIds: Set<Long> = emptySet(),
        maxDeltaSeconds: Long = AUTO_LINK_MAX_DELTA_SECONDS,
    ): CalendarCandidate? {
        val normalizedTitle = typeName.trim()
        if (normalizedTitle.isEmpty()) return null
        return candidates
            .asSequence()
            .filter { !it.isDeleted }
            .filter { it.calendarEventId !in excludedIds }
            .filter { it.title.trim().equals(normalizedTitle, ignoreCase = true) }
            .map { candidate ->
                candidate to abs(candidate.startMillis / 1000L - expectedTimestampSeconds)
            }
            .filter { (_, deltaSeconds) -> deltaSeconds <= maxDeltaSeconds }
            .minWithOrNull(
                compareBy<Pair<CalendarCandidate, Long>> { it.second }
                    .thenByDescending { it.first.calendarEventId },
            )
            ?.first
    }

    /**
     * Returns the new event timestamp in epoch seconds when the linked Google Calendar event's
     * start time changed by at least [RESCHEDULE_THRESHOLD_SECONDS], or null when unchanged/deleted.
     */
    fun reconcileCalendarStart(
        event: Event,
        calendarStartMillis: Long?,
        isDeleted: Boolean,
    ): Long? {
        if (isDeleted || calendarStartMillis == null) return null
        val calendarSeconds = calendarStartMillis / 1000L
        return if (abs(calendarSeconds - event.timestamp) >= RESCHEDULE_THRESHOLD_SECONDS) {
            calendarSeconds
        } else {
            null
        }
    }

    /**
     * Reconciles a Google Tasks RFC 3339 due timestamp (e.g. `2026-12-22T00:00:00.000Z`).
     *
     * Because Google Tasks only persists date-level due timestamps, when the calendar date changes
     * we preserve the event's original local time-of-day on the new date. When the date is
     * unchanged (or the task is completed / has no due date), returns null to avoid ping-pong edits.
     */
    fun reconcileTaskDue(
        event: Event,
        dueIso: String?,
        status: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (dueIso.isNullOrBlank() || status == "completed") return null
        val dateText = dueIso.trim().take(10)
        val taskDate = runCatching { LocalDate.parse(dateText) }.getOrNull() ?: return null
        val existingZoned = Instant.ofEpochSecond(event.timestamp).atZone(zone)
        if (taskDate == existingZoned.toLocalDate()) return null
        return taskDate.atTime(existingZoned.toLocalTime()).atZone(zone).toEpochSecond()
    }

    /** Formats an event's local date as a Google Tasks RFC 3339 due date string (`YYYY-MM-DDT00:00:00.000Z`). */
    fun formatTaskDueIso(
        epochSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val localDate = Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate()
        return "${localDate}T00:00:00.000Z"
    }

    /** Formats a Google Task title with the exact local time so the time is visible in Google Tasks. */
    fun formatTaskTitleWithTime(
        typeName: String,
        epochSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val localTime = Instant.ofEpochSecond(epochSeconds).atZone(zone).format(taskTimeFormatter)
        return "${typeName.trim()} ($localTime)"
    }

    /**
     * Prepends `"Scheduled: <date · time>"` above the user's trimmed note for Google Tasks,
     * replacing any existing leading `"Scheduled:"` line so reschedules never duplicate the prefix.
     */
    fun formatTaskNotesWithSchedule(
        note: String,
        epochSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val formattedDateTime = Instant.ofEpochSecond(epochSeconds).atZone(zone).format(taskDateTimeFormatter)
        val header = "$SCHEDULED_PREFIX $formattedDateTime"
        val cleanedBody = note.trim()
            .lines()
            .dropWhile { it.trimStart().startsWith(SCHEDULED_PREFIX) }
            .joinToString("\n")
            .trim()
        return if (cleanedBody.isEmpty()) header else "$header\n$cleanedBody"
    }
}

/**
 * 2-way Android Calendar Provider (`CalendarContract`) sync manager.
 *
 * Uses runtime-granted `READ_CALENDAR` / `WRITE_CALENDAR` permissions (opt-in only) so changes
 * flow directly to Google Calendar via the system calendar sync adapter and postponements made in
 * Google Calendar flow right back into Event Tracker.
 */
object CalendarSyncManager {
    private const val DEFAULT_DURATION_MILLIS = 3_600_000L
    private const val AUTO_LINK_WINDOW_MILLIS = ExternalScheduleReconciler.AUTO_LINK_MAX_DELTA_SECONDS * 1000L

    fun hasPermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * Finds the best writable visible calendar id, preferring the signed-in account's primary
     * calendar, then any primary calendar, then the first writable visible calendar.
     */
    fun findPrimaryCalendarId(
        resolver: ContentResolver,
        accountEmail: String?,
    ): Long? = runCatching {
        data class Candidate(val id: Long, val accountName: String, val isPrimary: Boolean)

        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND " +
            "${CalendarContract.Calendars.VISIBLE} = 1"
        val selectionArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())

        val candidates = mutableListOf<Candidate>()
        resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val acct = cursor.getString(1).orEmpty()
                val primary = !cursor.isNull(2) && cursor.getInt(2) != 0
                candidates += Candidate(id, acct, primary)
            }
        }
        val email = accountEmail?.takeIf { it.contains('@') }
        candidates.firstOrNull { email != null && it.accountName.equals(email, ignoreCase = true) && it.isPrimary }?.id
            ?: candidates.firstOrNull { email != null && it.accountName.equals(email, ignoreCase = true) }?.id
            ?: candidates.firstOrNull { it.isPrimary }?.id
            ?: candidates.firstOrNull()?.id
    }.getOrNull()

    /**
     * Inserts or updates [event] in the user's primary calendar via `CalendarContract.Events` and
     * ensures an exact-time (`0` minutes before) `CalendarContract.Reminders` alert exists.
     * Returns the resulting `CalendarContract.Events._ID`, or null if permissions are missing or
     * no writable calendar is available.
     */
    fun upsertCalendarEvent(
        context: Context,
        accountEmail: String?,
        type: EventType,
        event: Event,
    ): Long? {
        if (!hasPermissions(context)) return null
        return runCatching {
            val resolver = context.contentResolver
            val startMillis = event.timestamp * 1000L
            val endMillis = startMillis + DEFAULT_DURATION_MILLIS
            val description = event.note.trim().ifEmpty { "Logged in Event Tracker" }
            val tzId = TimeZone.getDefault().id

            val baseValues = ContentValues().apply {
                put(CalendarContract.Events.DTSTART, startMillis)
                put(CalendarContract.Events.DTEND, endMillis)
                put(CalendarContract.Events.TITLE, type.name)
                put(CalendarContract.Events.DESCRIPTION, description)
                put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }

            val existingId = event.calendarEventId
            if (existingId != null) {
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId)
                val updatedRows = resolver.update(uri, baseValues, null, null)
                if (updatedRows > 0) {
                    ensureEventReminder(resolver, existingId, minutesBefore = 0)
                    return@runCatching existingId
                }
            }

            val calendarId = findPrimaryCalendarId(resolver, accountEmail) ?: return@runCatching null
            val insertValues = ContentValues(baseValues).apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
            }
            val insertedUri = resolver.insert(CalendarContract.Events.CONTENT_URI, insertValues)
                ?: return@runCatching null
            val eventId = ContentUris.parseId(insertedUri).takeIf { it > 0L } ?: return@runCatching null
            ensureEventReminder(resolver, eventId, minutesBefore = 0)
            eventId
        }.getOrNull()
    }

    /**
     * Replaces any existing reminder rows for [eventId] with a single alert reminder firing
     * [minutesBefore] minutes before the event start (`0` = exact event time).
     */
    internal fun ensureEventReminder(
        resolver: ContentResolver,
        eventId: Long,
        minutesBefore: Int = 0,
    ) {
        runCatching {
            resolver.delete(
                CalendarContract.Reminders.CONTENT_URI,
                "${CalendarContract.Reminders.EVENT_ID} = ?",
                arrayOf(eventId.toString()),
            )
            val reminderValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, minutesBefore)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            resolver.insert(CalendarContract.Reminders.CONTENT_URI, reminderValues)
        }
    }

    /** Deletes a linked calendar event row cleanly. */
    fun deleteCalendarEvent(context: Context, calendarEventId: Long): Boolean {
        if (!hasPermissions(context)) return false
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, calendarEventId)
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    /**
     * Queries `CalendarContract.Events` for a non-deleted event whose title matches [typeName]
     * and whose start time is within ±24 hours of [expectedTimestampSeconds], excluding any
     * already-linked [excludedIds].
     */
    fun findMatchingCalendarEvent(
        context: Context,
        typeName: String,
        expectedTimestampSeconds: Long,
        excludedIds: Set<Long> = emptySet(),
    ): CalendarCandidate? {
        if (!hasPermissions(context)) return null
        return runCatching {
            val expectedStartMillis = expectedTimestampSeconds * 1000L
            val minMillis = expectedStartMillis - AUTO_LINK_WINDOW_MILLIS
            val maxMillis = expectedStartMillis + AUTO_LINK_WINDOW_MILLIS
            val projection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DELETED,
            )
            val selection = "(${CalendarContract.Events.DELETED} IS NULL OR ${CalendarContract.Events.DELETED} != 1) AND " +
                "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
            val selectionArgs = arrayOf(minMillis.toString(), maxMillis.toString())

            val candidates = mutableListOf<CalendarCandidate>()
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.isNull(0) || cursor.isNull(2)) continue
                    val id = cursor.getLong(0)
                    val title = cursor.getString(1).orEmpty()
                    val dtStart = cursor.getLong(2)
                    val isDeleted = !cursor.isNull(3) && cursor.getInt(3) != 0
                    candidates += CalendarCandidate(
                        calendarEventId = id,
                        title = title,
                        startMillis = dtStart,
                        isDeleted = isDeleted,
                    )
                }
            }

            ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
                typeName = typeName,
                expectedTimestampSeconds = expectedTimestampSeconds,
                candidates = candidates,
                excludedIds = excludedIds,
                maxDeltaSeconds = ExternalScheduleReconciler.AUTO_LINK_MAX_DELTA_SECONDS,
            )
        }.getOrNull()
    }

    /**
     * Queries `CalendarContract.Events` for all linked events and returns every `(event, newEpochSeconds)`
     * whose start time was moved in Google Calendar.
     */
    fun pullCalendarReschedules(
        context: Context,
        events: List<Event>,
    ): List<Pair<Event, Long>> {
        if (!hasPermissions(context)) return emptyList()
        val linked = events.filter { it.calendarEventId != null }
        if (linked.isEmpty()) return emptyList()
        return runCatching {
            val resolver = context.contentResolver
            val projection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DELETED,
            )
            val changes = mutableListOf<Pair<Event, Long>>()
            for (event in linked) {
                val calId = event.calendarEventId ?: continue
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, calId)
                resolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val dtStart = if (cursor.isNull(1)) null else cursor.getLong(1)
                        val isDeleted = !cursor.isNull(2) && cursor.getInt(2) != 0
                        val newEpoch = ExternalScheduleReconciler.reconcileCalendarStart(
                            event = event,
                            calendarStartMillis = dtStart,
                            isDeleted = isDeleted,
                        )
                        if (newEpoch != null) {
                            changes += event to newEpoch
                        }
                    }
                }
            }
            changes
        }.getOrDefault(emptyList())
    }
}
