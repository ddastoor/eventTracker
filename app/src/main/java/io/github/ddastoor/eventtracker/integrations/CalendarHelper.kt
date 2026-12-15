package io.github.ddastoor.eventtracker.integrations

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DueCalculator

/** Helpers for adding future events or scheduling predicted next occurrences in the user's calendar. */
object CalendarHelper {
    private const val ONE_HOUR_MILLIS = 3_600_000L
    const val FUTURE_THRESHOLD_SECONDS: Long = 60L
    const val GOOGLE_CALENDAR_PACKAGE: String = "com.google.android.calendar"

    fun isFutureEvent(
        timestampEpochSeconds: Long,
        nowEpochSeconds: Long = nowEpochSeconds(),
    ): Boolean = timestampEpochSeconds > nowEpochSeconds + FUTURE_THRESHOLD_SECONDS

    fun buildAddEventIntent(
        type: EventType,
        event: Event,
    ): Intent {
        val beginMillis = event.timestamp * 1000L
        val endMillis = (event.timestamp + 3600L) * 1000L
        val description = event.note.trim().ifEmpty { "Logged in Event Tracker" }
        return Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            putExtra(CalendarContract.Events.TITLE, type.name)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
        }
    }

    fun openAddEvent(
        context: Context,
        type: EventType,
        event: Event,
    ): Boolean = launchCalendarIntent(context, buildAddEventIntent(type, event))

    fun buildViewEventIntent(
        calendarEventId: Long,
        startEpochSeconds: Long,
        endEpochSeconds: Long = startEpochSeconds + 3600L,
    ): Intent {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, calendarEventId)
        return Intent(Intent.ACTION_VIEW, uri).apply {
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startEpochSeconds * 1000L)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endEpochSeconds * 1000L)
        }
    }

    fun openViewEvent(
        context: Context,
        calendarEventId: Long,
        startEpochSeconds: Long,
        endEpochSeconds: Long = startEpochSeconds + 3600L,
    ): Boolean = launchCalendarIntent(
        context,
        buildViewEventIntent(calendarEventId, startEpochSeconds, endEpochSeconds),
    )

    fun buildScheduleNextIntent(
        type: EventType,
        events: List<Event>,
        nowEpochSeconds: Long = nowEpochSeconds(),
        extraNote: String = "",
    ): Intent {
        val nextEpochSeconds = DueCalculator.predictedNextEpochSeconds(type, events, nowEpochSeconds)
        val beginMillis = nextEpochSeconds * 1000L
        val endMillis = beginMillis + ONE_HOUR_MILLIS

        val dueStatus = DueCalculator.compute(type, events, nowEpochSeconds)
        val intervalLine = when {
            dueStatus != null && dueStatus.isCustomInterval ->
                "Custom interval: every ${dueStatus.intervalDays} ${pluralDays(dueStatus.intervalDays)}"
            dueStatus != null ->
                "Typical interval: every ${dueStatus.intervalDays} ${pluralDays(dueStatus.intervalDays)}"
            type.reminderDays != null && type.reminderDays > 0 ->
                "Custom interval: every ${type.reminderDays} ${pluralDays(type.reminderDays)}"
            else -> "Scheduled from Event Tracker"
        }

        val trimmedNote = extraNote.trim()
        val description = if (trimmedNote.isNotEmpty()) {
            "$trimmedNote\n\n$intervalLine"
        } else {
            intervalLine
        }

        return Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            putExtra(CalendarContract.Events.TITLE, type.name)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
        }
    }

    fun openScheduleNext(
        context: Context,
        type: EventType,
        events: List<Event>,
        nowEpochSeconds: Long = nowEpochSeconds(),
        extraNote: String = "",
    ): Boolean = launchCalendarIntent(
        context,
        buildScheduleNextIntent(type, events, nowEpochSeconds, extraNote),
    )

    fun buildExpiryReminderIntent(
        type: EventType,
        event: Event,
    ): Intent? {
        val expiresAt = event.expiresAt ?: return null
        val beginMillis = expiresAt * 1000L
        val endMillis = (expiresAt + 3600L) * 1000L
        val description = event.note.trim().ifBlank { "Expiry reminder from Event Tracker" }
        return Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, "${type.name} expires")
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        }
    }

    fun openExpiryReminder(
        context: Context,
        type: EventType,
        event: Event,
    ): Boolean {
        val intent = buildExpiryReminderIntent(type, event) ?: return false
        return launchCalendarIntent(context, intent)
    }

    private fun launchCalendarIntent(
        context: Context,
        baseIntent: Intent,
    ): Boolean = runCatching {
        val googleIntent = Intent(baseIntent).setPackage(GOOGLE_CALENDAR_PACKAGE)
        val targetIntent = if (context.packageManager.resolveActivity(googleIntent, 0) != null) {
            googleIntent
        } else {
            baseIntent
        }
        if (context !is Activity) {
            targetIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(targetIntent)
    }.isSuccess

    private fun pluralDays(days: Int): String = if (days == 1) "day" else "days"
}
