package io.github.ddastoor.eventtracker.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.edit
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.nowEpochSeconds

/**
 * Schedules exact-time local phone alarms via [AlarmManager] for upcoming future events so users
 * always receive an on-time alert (even when synced with Google Tasks, which only supports dates).
 *
 * Tracks scheduled event IDs in [SharedPreferences] so deleted, past, or rescheduled events have
 * stale alarms cancelled cleanly. Safely falls back to [AlarmManager.setAndAllowWhileIdle] on
 * Android 12+ when exact alarm permission is not granted.
 */
object FutureEventAlertScheduler {
    private const val PREFS_NAME = "eventtracker_future_alarms"
    private const val KEY_SCHEDULED_IDS = "scheduled_event_ids"
    private const val MAX_SCHEDULED_EVENTS = 20
    private const val MIN_FUTURE_LEAD_SECONDS = 5L

    /** Returns true when this device currently allows scheduling exact-second alarms. */
    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.applicationContext.getSystemService(AlarmManager::class.java) ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

    /** Synchronizes scheduled alarms with the next [MAX_SCHEDULED_EVENTS] future events in [snapshot]. */
    fun syncAll(
        context: Context,
        snapshot: Snapshot,
        nowSeconds: Long = nowEpochSeconds(),
    ) {
        runCatching {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(AlarmManager::class.java) ?: return@runCatching
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val previouslyScheduled = prefs.getStringSet(KEY_SCHEDULED_IDS, emptySet()).orEmpty().toSet()

            val upcoming = snapshot.events
                .filter { it.timestamp > nowSeconds + MIN_FUTURE_LEAD_SECONDS }
                .sortedBy { it.timestamp }
                .take(MAX_SCHEDULED_EVENTS)
            val upcomingIds = upcoming.mapTo(mutableSetOf()) { it.id }

            for (staleId in previouslyScheduled - upcomingIds) {
                cancelInternal(appCtx, alarmManager, staleId)
            }
            for (event in upcoming) {
                scheduleInternal(appCtx, alarmManager, event.id, event.timestamp * 1000L)
            }

            prefs.edit { putStringSet(KEY_SCHEDULED_IDS, upcomingIds) }
        }
    }

    /** Cancels any scheduled exact-time alert for [eventId]. */
    fun cancel(context: Context, eventId: String) {
        if (eventId.isBlank()) return
        runCatching {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(AlarmManager::class.java)
            if (alarmManager != null) {
                cancelInternal(appCtx, alarmManager, eventId)
            }
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getStringSet(KEY_SCHEDULED_IDS, emptySet()).orEmpty()
            if (eventId in current) {
                val updated = current.toMutableSet().apply { remove(eventId) }
                prefs.edit { putStringSet(KEY_SCHEDULED_IDS, updated) }
            }
        }
    }

    /** Cancels all scheduled future-event alerts (e.g. on sign-out). */
    fun cancelAll(context: Context) {
        runCatching {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(AlarmManager::class.java)
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val scheduled = prefs.getStringSet(KEY_SCHEDULED_IDS, emptySet()).orEmpty().toSet()
            if (alarmManager != null) {
                for (eventId in scheduled) {
                    cancelInternal(appCtx, alarmManager, eventId)
                }
            }
            prefs.edit { remove(KEY_SCHEDULED_IDS) }
        }
    }

    private fun scheduleInternal(
        context: Context,
        alarmManager: AlarmManager,
        eventId: String,
        triggerAtMillis: Long,
    ) {
        val pendingIntent = buildPendingIntent(
            context = context,
            eventId = eventId,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    private fun cancelInternal(
        context: Context,
        alarmManager: AlarmManager,
        eventId: String,
    ) {
        val existing = buildPendingIntent(
            context = context,
            eventId = eventId,
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        alarmManager.cancel(existing)
        existing.cancel()
    }

    private fun buildPendingIntent(
        context: Context,
        eventId: String,
        flags: Int,
    ): PendingIntent? {
        val intent = Intent(context, FutureEventAlertReceiver::class.java).apply {
            action = FutureEventAlertReceiver.ACTION_FUTURE_EVENT_ALERT
            putExtra(FutureEventAlertReceiver.EXTRA_EVENT_ID, eventId)
        }
        return PendingIntent.getBroadcast(context, requestCodeFor(eventId), intent, flags)
    }

    private fun requestCodeFor(eventId: String): Int = 70_000 + (eventId.hashCode() and 0x7FFF)
}
