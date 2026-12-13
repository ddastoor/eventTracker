package io.github.ddastoor.eventtracker.integrations

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DueCalculator

/** Helpers for scheduling the predicted next occurrence of an [EventType] in the user's calendar. */
object CalendarHelper {
    private const val ONE_HOUR_MILLIS = 3_600_000L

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
    ): Boolean {
        val intent = buildScheduleNextIntent(type, events, nowEpochSeconds, extraNote)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    private fun pluralDays(days: Int): String = if (days == 1) "day" else "days"
}
