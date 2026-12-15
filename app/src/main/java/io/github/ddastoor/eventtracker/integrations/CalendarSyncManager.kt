package io.github.ddastoor.eventtracker.integrations

import android.Manifest
import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.RemoteTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** Candidate row from `CalendarContract.Events` considered for auto-linking a newly saved event. */
data class CalendarCandidate(
    val calendarEventId: Long,
    val title: String,
    val startMillis: Long,
    val isDeleted: Boolean = false,
    val calendarId: Long = -1L,
    val accountType: String = "",
    val isRecurring: Boolean = false,
)

/** Detailed result of upserting an event into Android's `CalendarContract.Events` provider. */
data class CalendarUpsertResult(
    val calendarEventId: Long?,
    val updatedInPlace: Boolean = false,
    val rowMissingOrDeleted: Boolean = false,
    val syncRequested: Boolean = false,
)

/** Result of pulling linked `CalendarContract.Events` rows for reschedules and deletions. */
data class CalendarPullResult(
    val reschedules: List<Pair<Event, Long>>,
    val deletedLinkEventIds: List<String>,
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
     * Filters out deleted rows, recurring series, and [excludedIds], matches trimmed [typeName]
     * case-insensitively, requires `abs(startMillis / 1000L - expectedTimestampSeconds) <= maxDeltaSeconds`,
     * and ranks candidates by:
     * 1. Freshly created after [minEventId] (`calendarEventId > minEventId` when `minEventId > 0L`)
     * 2. Google Calendar account (`accountType == "com.google"`)
     * 3. Closest start time to [expectedTimestampSeconds]
     * 4. Highest [CalendarCandidate.calendarEventId]
     */
    fun selectBestMatchingCalendarEvent(
        typeName: String,
        expectedTimestampSeconds: Long,
        candidates: List<CalendarCandidate>,
        excludedIds: Set<Long> = emptySet(),
        maxDeltaSeconds: Long = AUTO_LINK_MAX_DELTA_SECONDS,
        minEventId: Long = 0L,
    ): CalendarCandidate? {
        val normalizedTitle = typeName.trim()
        if (normalizedTitle.isEmpty()) return null
        return candidates
            .asSequence()
            .filter { !it.isDeleted }
            .filter { !it.isRecurring }
            .filter { it.calendarEventId !in excludedIds }
            .filter { it.title.trim().equals(normalizedTitle, ignoreCase = true) }
            .map { candidate ->
                candidate to abs(candidate.startMillis / 1000L - expectedTimestampSeconds)
            }
            .filter { (_, deltaSeconds) -> deltaSeconds <= maxDeltaSeconds }
            .minWithOrNull(
                compareByDescending<Pair<CalendarCandidate, Long>> {
                    minEventId > 0L && it.first.calendarEventId > minEventId
                }
                    .thenByDescending { it.first.accountType == CalendarSyncManager.GOOGLE_ACCOUNT_TYPE }
                    .thenBy { it.second }
                    .thenByDescending { it.first.calendarEventId },
            )
            ?.first
    }

    private data class ScoredTaskCandidate(
        val task: RemoteTask,
        val dayDelta: Long,
        val exactTitleMatch: Boolean,
    )

    /**
     * Selects the best matching Google Task candidate for auto-linking an event created via
     * Google Calendar's Task tab.
     *
     * Filters out deleted, completed, blank-id, and [excludedIds] tasks, matches trimmed
     * [typeName] case-insensitively (either exact match or `"$typeName ("` prefix), requires the
     * task's due date to be within ±1 calendar day of [expectedTimestampSeconds] in [zone], and
     * ranks by smallest day delta (exact date `0` over `1` day) tie-breaking exact title match
     * ahead of prefix match.
     */
    fun selectBestMatchingTask(
        typeName: String,
        expectedTimestampSeconds: Long,
        candidates: List<RemoteTask>,
        excludedIds: Set<String> = emptySet(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): RemoteTask? {
        val normalizedType = typeName.trim()
        if (normalizedType.isEmpty()) return null
        val expectedDate = Instant.ofEpochSecond(expectedTimestampSeconds).atZone(zone).toLocalDate()
        val prefix = "$normalizedType ("
        return candidates
            .asSequence()
            .filter { !it.deleted }
            .filter { !it.status.equals("completed", ignoreCase = true) }
            .filter { it.id.isNotBlank() && it.id !in excludedIds }
            .mapNotNull { task ->
                val trimmedTitle = task.title.trim()
                val exactTitleMatch = trimmedTitle.equals(normalizedType, ignoreCase = true)
                val prefixTitleMatch = trimmedTitle.startsWith(prefix, ignoreCase = true)
                if (!exactTitleMatch && !prefixTitleMatch) return@mapNotNull null

                val dueText = task.due?.trim()?.take(10) ?: return@mapNotNull null
                val taskDate = runCatching { LocalDate.parse(dueText) }.getOrNull() ?: return@mapNotNull null
                val dayDelta = abs(ChronoUnit.DAYS.between(expectedDate, taskDate))
                if (dayDelta > 1L) return@mapNotNull null

                ScoredTaskCandidate(
                    task = task,
                    dayDelta = dayDelta,
                    exactTitleMatch = exactTitleMatch,
                )
            }
            .minWithOrNull(
                compareBy<ScoredTaskCandidate> { it.dayDelta }
                    .thenByDescending { it.exactTitleMatch },
            )
            ?.task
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
    const val GOOGLE_ACCOUNT_TYPE = "com.google"

    private const val TAG = "CalendarSyncManager"
    private const val MIN_DURATION_MILLIS = 60_000L
    private const val MAX_DURATION_MILLIS = 24L * 3_600_000L
    private const val DEFAULT_DURATION_MILLIS = 3_600_000L
    private const val AUTO_LINK_WINDOW_MILLIS = ExternalScheduleReconciler.AUTO_LINK_MAX_DELTA_SECONDS * 1000L

    private data class CalendarInfo(
        val id: Long,
        val accountName: String,
        val accountType: String,
        val isPrimary: Boolean,
        val isWritable: Boolean,
        val isVisible: Boolean,
        val isSynced: Boolean,
    ) {
        val isGoogle: Boolean get() = accountType == GOOGLE_ACCOUNT_TYPE
    }

    private data class ExistingEventInfo(
        val calendarId: Long?,
        val dtStart: Long?,
        val dtEnd: Long?,
        val duration: String?,
        val rrule: String?,
        val rdate: String?,
        val hasAlarm: Int?,
    ) {
        val isRecurring: Boolean get() = !rrule.isNullOrBlank() || !rdate.isNullOrBlank()
    }

    private sealed interface ExistingEventState {
        data class Present(val info: ExistingEventInfo) : ExistingEventState
        data object MissingOrDeleted : ExistingEventState
        data object Unknown : ExistingEventState
    }

    fun hasPermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun loadCalendars(resolver: ContentResolver): List<CalendarInfo> {
        val fullProjection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.SYNC_EVENTS,
        )
        val fallbackProjection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE,
        )
        val cursor = try {
            resolver.query(CalendarContract.Calendars.CONTENT_URI, fullProjection, null, null, null)
        } catch (_: IllegalArgumentException) {
            resolver.query(CalendarContract.Calendars.CONTENT_URI, fallbackProjection, null, null, null)
        } ?: return emptyList()

        val calendars = mutableListOf<CalendarInfo>()
        cursor.use { c ->
            val idIdx = c.getColumnIndex(CalendarContract.Calendars._ID)
            val nameIdx = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
            val typeIdx = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
            val primaryIdx = c.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
            val accessIdx = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
            val visibleIdx = c.getColumnIndex(CalendarContract.Calendars.VISIBLE)
            val syncIdx = c.getColumnIndex(CalendarContract.Calendars.SYNC_EVENTS)
            while (c.moveToNext()) {
                if (idIdx < 0 || c.isNull(idIdx)) continue
                val id = c.getLong(idIdx)
                val acctName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else ""
                val acctType = if (typeIdx >= 0 && !c.isNull(typeIdx)) c.getString(typeIdx).orEmpty() else ""
                val isPrimary = primaryIdx >= 0 && !c.isNull(primaryIdx) && c.getInt(primaryIdx) != 0
                val isWritable = if (accessIdx >= 0 && !c.isNull(accessIdx)) {
                    c.getInt(accessIdx) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                } else {
                    true
                }
                val isVisible = if (visibleIdx >= 0 && !c.isNull(visibleIdx)) c.getInt(visibleIdx) != 0 else true
                val isSynced = if (syncIdx >= 0 && !c.isNull(syncIdx)) c.getInt(syncIdx) != 0 else true
                calendars += CalendarInfo(
                    id = id,
                    accountName = acctName,
                    accountType = acctType,
                    isPrimary = isPrimary,
                    isWritable = isWritable,
                    isVisible = isVisible,
                    isSynced = isSynced,
                )
            }
        }
        return calendars
    }

    /**
     * Finds the best writable, visible, synced calendar id, strongly preferring Google Calendar
     * (`com.google`) for [accountEmail] and its primary calendar over local/secondary calendars.
     */
    fun findPrimaryCalendarId(
        resolver: ContentResolver,
        accountEmail: String?,
    ): Long? = runCatching {
        val writable = loadCalendars(resolver).filter { it.isWritable && it.isVisible && it.isSynced }
        val email = accountEmail?.takeIf { it.contains('@') }
        writable.firstOrNull { it.isGoogle && email != null && it.accountName.equals(email, ignoreCase = true) && it.isPrimary }?.id
            ?: writable.firstOrNull { it.isGoogle && email != null && it.accountName.equals(email, ignoreCase = true) }?.id
            ?: writable.firstOrNull { it.isGoogle && it.isPrimary }?.id
            ?: writable.firstOrNull { it.isGoogle }?.id
            ?: writable.firstOrNull { email != null && it.accountName.equals(email, ignoreCase = true) && it.isPrimary }?.id
            ?: writable.firstOrNull { it.isPrimary }?.id
            ?: writable.firstOrNull()?.id
    }.onFailure { e ->
        Log.w(TAG, "findPrimaryCalendarId failed", e)
    }.getOrNull()

    /**
     * Returns the highest existing `CalendarContract.Events._ID` currently stored in the Calendar
     * Provider, or `0L` if permissions are missing or no events exist.
     */
    fun maxExistingCalendarEventId(context: Context): Long {
        if (!hasPermissions(context)) return 0L
        return runCatching {
            var maxId = 0L
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID),
                null,
                null,
                "${CalendarContract.Events._ID} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Events._ID)
                if (idIdx >= 0) {
                    while (cursor.moveToNext()) {
                        if (!cursor.isNull(idIdx)) {
                            val id = cursor.getLong(idIdx)
                            if (id > maxId) maxId = id
                        }
                    }
                }
            }
            maxId
        }.getOrDefault(0L)
    }

    /**
     * Requests an immediate manual expedited sync of the account owning [calendarId] so local
     * `CalendarContract.Events` edits push promptly to Google Calendar servers and UI.
     */
    fun requestCalendarAccountSync(
        resolver: ContentResolver,
        calendarId: Long,
    ): Boolean = runCatching {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
        )
        var accountName = ""
        var accountType = ""
        resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars._ID} = ?",
            arrayOf(calendarId.toString()),
            null,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
            val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
            val typeIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
            while (cursor.moveToNext()) {
                if (idIdx >= 0 && !cursor.isNull(idIdx) && cursor.getLong(idIdx) != calendarId) continue
                accountName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx).orEmpty() else ""
                accountType = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) cursor.getString(typeIdx).orEmpty() else ""
                break
            }
        }
        if (accountName.isBlank() || accountType.isBlank() || accountType == CalendarContract.ACCOUNT_TYPE_LOCAL) {
            return@runCatching false
        }
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        ContentResolver.requestSync(Account(accountName, accountType), CalendarContract.AUTHORITY, extras)
        true
    }.onFailure { e ->
        Log.w(TAG, "requestCalendarAccountSync failed for calendarId=$calendarId", e)
    }.getOrDefault(false)

    private fun inspectExistingEvent(
        resolver: ContentResolver,
        eventId: Long,
    ): ExistingEventState {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val fullProjection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.DURATION,
            CalendarContract.Events.RRULE,
            CalendarContract.Events.RDATE,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.DELETED,
            CalendarContract.Events.STATUS,
            CalendarContract.Events.HAS_ALARM,
        )
        val fallbackProjection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.DELETED,
        )
        val cursor = try {
            resolver.query(uri, fullProjection, null, null, null)
        } catch (_: IllegalArgumentException) {
            resolver.query(uri, fallbackProjection, null, null, null)
        } ?: return ExistingEventState.Unknown

        cursor.use { c ->
            if (!c.moveToFirst()) return ExistingEventState.MissingOrDeleted
            val deletedIdx = c.getColumnIndex(CalendarContract.Events.DELETED)
            val statusIdx = c.getColumnIndex(CalendarContract.Events.STATUS)
            val isDeleted = deletedIdx >= 0 && !c.isNull(deletedIdx) && c.getInt(deletedIdx) != 0
            val isCanceled = statusIdx >= 0 && !c.isNull(statusIdx) &&
                c.getInt(statusIdx) == CalendarContract.Events.STATUS_CANCELED
            if (isDeleted || isCanceled) return ExistingEventState.MissingOrDeleted

            val calIdIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
            val dtStartIdx = c.getColumnIndex(CalendarContract.Events.DTSTART)
            val dtEndIdx = c.getColumnIndex(CalendarContract.Events.DTEND)
            val durationIdx = c.getColumnIndex(CalendarContract.Events.DURATION)
            val rruleIdx = c.getColumnIndex(CalendarContract.Events.RRULE)
            val rdateIdx = c.getColumnIndex(CalendarContract.Events.RDATE)
            val hasAlarmIdx = c.getColumnIndex(CalendarContract.Events.HAS_ALARM)
            return ExistingEventState.Present(
                ExistingEventInfo(
                    calendarId = if (calIdIdx >= 0 && !c.isNull(calIdIdx)) c.getLong(calIdIdx) else null,
                    dtStart = if (dtStartIdx >= 0 && !c.isNull(dtStartIdx)) c.getLong(dtStartIdx) else null,
                    dtEnd = if (dtEndIdx >= 0 && !c.isNull(dtEndIdx)) c.getLong(dtEndIdx) else null,
                    duration = if (durationIdx >= 0 && !c.isNull(durationIdx)) c.getString(durationIdx) else null,
                    rrule = if (rruleIdx >= 0 && !c.isNull(rruleIdx)) c.getString(rruleIdx) else null,
                    rdate = if (rdateIdx >= 0 && !c.isNull(rdateIdx)) c.getString(rdateIdx) else null,
                    hasAlarm = if (hasAlarmIdx >= 0 && !c.isNull(hasAlarmIdx)) c.getInt(hasAlarmIdx) else null,
                ),
            )
        }
    }

    private fun hasExistingReminders(
        resolver: ContentResolver,
        eventId: Long,
    ): Boolean = runCatching {
        resolver.query(
            CalendarContract.Reminders.CONTENT_URI,
            arrayOf(CalendarContract.Reminders._ID),
            "${CalendarContract.Reminders.EVENT_ID} = ?",
            arrayOf(eventId.toString()),
            null,
        )?.use { cursor -> cursor.moveToFirst() } ?: false
    }.getOrDefault(false)

    /**
     * Inserts or updates [event] in the user's Google Calendar via `CalendarContract.Events`,
     * preserving existing duration and custom reminders on updates, handling recurring/all-day
     * column invariants safely, detecting soft-deleted/missing rows, and triggering an immediate
     * expedited account sync.
     */
    fun upsertCalendarEventDetailed(
        context: Context,
        accountEmail: String?,
        type: EventType,
        event: Event,
    ): CalendarUpsertResult {
        if (!hasPermissions(context)) return CalendarUpsertResult(calendarEventId = null)
        return runCatching {
            val resolver = context.contentResolver
            val startMillis = event.timestamp * 1000L
            val description = event.note.trim().ifEmpty { "Logged in Event Tracker" }
            val tzId = TimeZone.getDefault().id

            val existingId = event.calendarEventId
            if (existingId != null) {
                val existingInfo = when (val state = inspectExistingEvent(resolver, existingId)) {
                    ExistingEventState.MissingOrDeleted ->
                        return@runCatching CalendarUpsertResult(calendarEventId = null, rowMissingOrDeleted = true)
                    is ExistingEventState.Present -> state.info
                    ExistingEventState.Unknown -> null
                }

                val durationMillis = if (
                    existingInfo?.dtStart != null &&
                    existingInfo.dtEnd != null &&
                    existingInfo.dtEnd > existingInfo.dtStart
                ) {
                    (existingInfo.dtEnd - existingInfo.dtStart).coerceIn(MIN_DURATION_MILLIS, MAX_DURATION_MILLIS)
                } else {
                    DEFAULT_DURATION_MILLIS
                }

                val updateValues = ContentValues().apply {
                    put(CalendarContract.Events.DTSTART, startMillis)
                    put(CalendarContract.Events.TITLE, type.name)
                    put(CalendarContract.Events.DESCRIPTION, description)
                    put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
                    put(CalendarContract.Events.HAS_ALARM, 1)
                    if (existingInfo?.isRecurring == true) {
                        val preservedDuration = existingInfo.duration.takeUnless { it.isNullOrBlank() }
                            ?: "PT${durationMillis / 1000L}S"
                        put(CalendarContract.Events.DURATION, preservedDuration)
                        putNull(CalendarContract.Events.DTEND)
                        put(CalendarContract.Events.ALL_DAY, 0)
                    } else {
                        put(CalendarContract.Events.DTEND, startMillis + durationMillis)
                        putNull(CalendarContract.Events.DURATION)
                        put(CalendarContract.Events.ALL_DAY, 0)
                        put(CalendarContract.Events.EVENT_END_TIMEZONE, tzId)
                    }
                }

                val eventUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId)
                val updatedRows = resolver.update(
                    eventUri,
                    updateValues,
                    "(${CalendarContract.Events.DELETED} IS NULL OR ${CalendarContract.Events.DELETED} != 1)",
                    null,
                )
                if (updatedRows <= 0) {
                    return@runCatching CalendarUpsertResult(calendarEventId = null, rowMissingOrDeleted = true)
                }

                if (!hasExistingReminders(resolver, existingId)) {
                    ensureEventReminder(resolver, existingId, minutesBefore = 0)
                }

                val syncCalendarId = existingInfo?.calendarId ?: findPrimaryCalendarId(resolver, accountEmail)
                val syncRequested = if (syncCalendarId != null) {
                    requestCalendarAccountSync(resolver, syncCalendarId)
                } else {
                    false
                }
                return@runCatching CalendarUpsertResult(
                    calendarEventId = existingId,
                    updatedInPlace = true,
                    rowMissingOrDeleted = false,
                    syncRequested = syncRequested,
                )
            }

            val calendarId = findPrimaryCalendarId(resolver, accountEmail)
                ?: return@runCatching CalendarUpsertResult(calendarEventId = null)
            val insertValues = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.DTSTART, startMillis)
                put(CalendarContract.Events.DTEND, startMillis + DEFAULT_DURATION_MILLIS)
                putNull(CalendarContract.Events.DURATION)
                put(CalendarContract.Events.ALL_DAY, 0)
                put(CalendarContract.Events.TITLE, type.name)
                put(CalendarContract.Events.DESCRIPTION, description)
                put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
                put(CalendarContract.Events.EVENT_END_TIMEZONE, tzId)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }
            val insertedUri = resolver.insert(CalendarContract.Events.CONTENT_URI, insertValues)
                ?: return@runCatching CalendarUpsertResult(calendarEventId = null)
            val eventId = ContentUris.parseId(insertedUri).takeIf { it > 0L }
                ?: return@runCatching CalendarUpsertResult(calendarEventId = null)
            ensureEventReminder(resolver, eventId, minutesBefore = 0)
            val syncRequested = requestCalendarAccountSync(resolver, calendarId)
            CalendarUpsertResult(
                calendarEventId = eventId,
                updatedInPlace = false,
                rowMissingOrDeleted = false,
                syncRequested = syncRequested,
            )
        }.onFailure { e ->
            Log.w(TAG, "upsertCalendarEvent failed", e)
        }.getOrElse {
            CalendarUpsertResult(calendarEventId = null)
        }
    }

    /**
     * Inserts or updates [event] in the user's primary calendar via `CalendarContract.Events` and
     * ensures an exact-time (`0` minutes before) `CalendarContract.Reminders` alert exists.
     * Returns the resulting `CalendarContract.Events._ID`, or null if permissions are missing,
     * the linked row was deleted/missing, or no writable calendar is available.
     */
    fun upsertCalendarEvent(
        context: Context,
        accountEmail: String?,
        type: EventType,
        event: Event,
    ): Long? = upsertCalendarEventDetailed(context, accountEmail, type, event).calendarEventId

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

    /** Deletes a linked calendar event row cleanly and requests immediate account sync. */
    fun deleteCalendarEvent(context: Context, calendarEventId: Long): Boolean {
        if (!hasPermissions(context)) return false
        return runCatching {
            val resolver = context.contentResolver
            val calendarId = (inspectExistingEvent(resolver, calendarEventId) as? ExistingEventState.Present)
                ?.info
                ?.calendarId
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, calendarEventId)
            val deleted = resolver.delete(uri, null, null) > 0
            if (deleted && calendarId != null) {
                requestCalendarAccountSync(resolver, calendarId)
            }
            deleted
        }.onFailure { e ->
            Log.w(TAG, "deleteCalendarEvent failed for calendarEventId=$calendarEventId", e)
        }.getOrDefault(false)
    }

    /**
     * Queries `CalendarContract.Events` for a non-deleted, non-canceled, non-recurring event whose
     * title matches [typeName] and whose start time is within ±24 hours of [expectedTimestampSeconds],
     * excluding any already-linked [excludedIds] and non-writable/unsynced calendars, preferring
     * newly created rows (`_ID > minEventId`) and Google Calendar accounts.
     */
    fun findMatchingCalendarEvent(
        context: Context,
        typeName: String,
        expectedTimestampSeconds: Long,
        excludedIds: Set<Long> = emptySet(),
        accountEmail: String? = null,
        minEventId: Long = 0L,
    ): CalendarCandidate? {
        if (!hasPermissions(context)) return null
        return runCatching {
            val resolver = context.contentResolver
            val calendarsById = runCatching { loadCalendars(resolver) }.getOrDefault(emptyList()).associateBy { it.id }
            val expectedStartMillis = expectedTimestampSeconds * 1000L
            val minMillis = expectedStartMillis - AUTO_LINK_WINDOW_MILLIS
            val maxMillis = expectedStartMillis + AUTO_LINK_WINDOW_MILLIS
            val fullProjection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DELETED,
                CalendarContract.Events.STATUS,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.RDATE,
            )
            val fallbackProjection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DELETED,
            )
            val selection = "(${CalendarContract.Events.DELETED} IS NULL OR ${CalendarContract.Events.DELETED} != 1) AND " +
                "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
            val selectionArgs = arrayOf(minMillis.toString(), maxMillis.toString())

            val candidates = mutableListOf<CalendarCandidate>()
            val cursor = try {
                resolver.query(CalendarContract.Events.CONTENT_URI, fullProjection, selection, selectionArgs, null)
            } catch (_: IllegalArgumentException) {
                resolver.query(CalendarContract.Events.CONTENT_URI, fallbackProjection, selection, selectionArgs, null)
            }
            cursor?.use { c ->
                val idIdx = c.getColumnIndex(CalendarContract.Events._ID)
                val titleIdx = c.getColumnIndex(CalendarContract.Events.TITLE)
                val startIdx = c.getColumnIndex(CalendarContract.Events.DTSTART)
                val deletedIdx = c.getColumnIndex(CalendarContract.Events.DELETED)
                val statusIdx = c.getColumnIndex(CalendarContract.Events.STATUS)
                val calIdIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
                val rruleIdx = c.getColumnIndex(CalendarContract.Events.RRULE)
                val rdateIdx = c.getColumnIndex(CalendarContract.Events.RDATE)
                while (c.moveToNext()) {
                    if (idIdx < 0 || startIdx < 0 || c.isNull(idIdx) || c.isNull(startIdx)) continue
                    val id = c.getLong(idIdx)
                    val title = if (titleIdx >= 0 && !c.isNull(titleIdx)) c.getString(titleIdx).orEmpty() else ""
                    val dtStart = c.getLong(startIdx)
                    val isDeleted = deletedIdx >= 0 && !c.isNull(deletedIdx) && c.getInt(deletedIdx) != 0
                    val isCanceled = statusIdx >= 0 && !c.isNull(statusIdx) &&
                        c.getInt(statusIdx) == CalendarContract.Events.STATUS_CANCELED
                    if (isDeleted || isCanceled) continue

                    val calId = if (calIdIdx >= 0 && !c.isNull(calIdIdx)) c.getLong(calIdIdx) else -1L
                    val calInfo = if (calId >= 0L) calendarsById[calId] else null
                    if (calInfo != null && (!calInfo.isWritable || !calInfo.isSynced)) continue

                    val rrule = if (rruleIdx >= 0 && !c.isNull(rruleIdx)) c.getString(rruleIdx) else null
                    val rdate = if (rdateIdx >= 0 && !c.isNull(rdateIdx)) c.getString(rdateIdx) else null
                    val isRecurring = !rrule.isNullOrBlank() || !rdate.isNullOrBlank()

                    candidates += CalendarCandidate(
                        calendarEventId = id,
                        title = title,
                        startMillis = dtStart,
                        isDeleted = false,
                        calendarId = calId,
                        accountType = calInfo?.accountType.orEmpty(),
                        isRecurring = isRecurring,
                    )
                }
            }

            val email = accountEmail?.takeIf { it.contains('@') }
            val scopedCandidates = if (email != null) {
                val matchingAccount = candidates.filter { c ->
                    val info = calendarsById[c.calendarId]
                    info != null && info.accountName.equals(email, ignoreCase = true)
                }
                if (matchingAccount.isNotEmpty() && (minEventId <= 0L || matchingAccount.any { it.calendarEventId > minEventId })) {
                    matchingAccount
                } else {
                    candidates
                }
            } else {
                candidates
            }

            ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
                typeName = typeName,
                expectedTimestampSeconds = expectedTimestampSeconds,
                candidates = scopedCandidates,
                excludedIds = excludedIds,
                maxDeltaSeconds = ExternalScheduleReconciler.AUTO_LINK_MAX_DELTA_SECONDS,
                minEventId = minEventId,
            )
        }.onFailure { e ->
            Log.w(TAG, "findMatchingCalendarEvent failed", e)
        }.getOrNull()
    }

    /**
     * Queries `CalendarContract.Events` for all linked events, returning both rescheduled
     * `(event, newEpochSeconds)` pairs and the ids of events whose Calendar row was soft-deleted
     * or canceled. Each row query is isolated so one failure never aborts other linked events.
     */
    fun pullCalendarChanges(
        context: Context,
        events: List<Event>,
    ): CalendarPullResult {
        if (!hasPermissions(context)) return CalendarPullResult(emptyList(), emptyList())
        val linked = events.filter { it.calendarEventId != null }
        if (linked.isEmpty()) return CalendarPullResult(emptyList(), emptyList())

        val resolver = context.contentResolver
        val fullProjection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DELETED,
            CalendarContract.Events.STATUS,
        )
        val fallbackProjection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DELETED,
        )
        val reschedules = mutableListOf<Pair<Event, Long>>()
        val deletedLinkEventIds = mutableListOf<String>()
        for (event in linked) {
            val calId = event.calendarEventId ?: continue
            runCatching {
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, calId)
                val cursor = try {
                    resolver.query(uri, fullProjection, null, null, null)
                } catch (_: IllegalArgumentException) {
                    resolver.query(uri, fallbackProjection, null, null, null)
                }
                cursor?.use { c ->
                    if (c.moveToFirst()) {
                        val dtStartIdx = c.getColumnIndex(CalendarContract.Events.DTSTART)
                        val deletedIdx = c.getColumnIndex(CalendarContract.Events.DELETED)
                        val statusIdx = c.getColumnIndex(CalendarContract.Events.STATUS)
                        val dtStart = if (dtStartIdx >= 0 && !c.isNull(dtStartIdx)) c.getLong(dtStartIdx) else null
                        val isDeleted = deletedIdx >= 0 && !c.isNull(deletedIdx) && c.getInt(deletedIdx) != 0
                        val isCanceled = statusIdx >= 0 && !c.isNull(statusIdx) &&
                            c.getInt(statusIdx) == CalendarContract.Events.STATUS_CANCELED
                        if (isDeleted || isCanceled) {
                            deletedLinkEventIds += event.id
                        } else {
                            val newEpoch = ExternalScheduleReconciler.reconcileCalendarStart(
                                event = event,
                                calendarStartMillis = dtStart,
                                isDeleted = false,
                            )
                            if (newEpoch != null) {
                                reschedules += event to newEpoch
                            }
                        }
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "pullCalendarChanges failed for eventId=${event.id} calId=$calId", e)
            }
        }
        return CalendarPullResult(reschedules = reschedules, deletedLinkEventIds = deletedLinkEventIds)
    }

    /**
     * Queries `CalendarContract.Events` for all linked events and returns every `(event, newEpochSeconds)`
     * whose start time was moved in Google Calendar.
     */
    fun pullCalendarReschedules(
        context: Context,
        events: List<Event>,
    ): List<Pair<Event, Long>> = pullCalendarChanges(context, events).reschedules
}

