package io.github.ddastoor.eventtracker.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import kotlinx.coroutines.launch

/**
 * Handles exact-time future-event alarm broadcasts and interactive notification actions
 * ("Done", "Snooze 1h", and "Postpone 1d").
 */
class FutureEventAlertReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val container = (context.applicationContext as? EventTrackerApp)?.container ?: return
        val notificationId = intent?.getIntExtra(EXTRA_NOTIFICATION_ID, -1) ?: -1

        when (intent?.action) {
            ACTION_FUTURE_EVENT_ALERT -> {
                val eventId = intent.getStringExtra(EXTRA_EVENT_ID)?.takeIf { it.isNotBlank() } ?: return
                val snapshot = container.repository.snapshot.value
                val event = snapshot.events.firstOrNull { it.id == eventId } ?: return
                val type = snapshot.type(event.typeId) ?: return
                // Skip if the event was rescheduled further into the future after this alarm was set.
                if (event.timestamp > nowEpochSeconds() + ALERT_WINDOW_EARLY_TOLERANCE_SECONDS) {
                    FutureEventAlertScheduler.syncAll(context, snapshot)
                    return
                }
                ReminderNotifications.showUpcomingEventAlert(context, type, event)
                FutureEventAlertScheduler.syncAll(context, snapshot)
            }

            ACTION_POSTPONE_FUTURE_EVENT -> {
                val eventId = intent.getStringExtra(EXTRA_EVENT_ID)?.takeIf { it.isNotBlank() } ?: return
                val delaySeconds = intent.getLongExtra(EXTRA_DELAY_SECONDS, 0L)
                if (delaySeconds <= 0L) return
                val snapshot = container.repository.snapshot.value
                val existing = snapshot.events.firstOrNull { it.id == eventId } ?: return
                val type = snapshot.type(existing.typeId)
                val postponed = existing.copy(timestamp = existing.timestamp + delaySeconds)

                if (notificationId >= 0) ReminderNotifications.cancel(context, notificationId)
                val message = when (delaySeconds) {
                    DELAY_ONE_HOUR_SECONDS -> "Snoozed for 1 hour"
                    DELAY_ONE_DAY_SECONDS -> "Postponed by 1 day"
                    else -> "Postponed"
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

                val pendingResult = runCatching { goAsync() }.getOrNull()
                container.scope.launch {
                    try {
                        container.saveEventWithExternalSync(
                            event = postponed,
                            type = type,
                            syncCalendar = postponed.calendarEventId != null,
                            syncTasks = postponed.googleTaskId != null,
                        )
                        FutureEventAlertScheduler.syncAll(context, container.repository.snapshot.value)
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }

            ACTION_DISMISS_FUTURE_ALERT -> {
                if (notificationId >= 0) ReminderNotifications.cancel(context, notificationId)
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                FutureEventAlertScheduler.syncAll(context, container.repository.snapshot.value)
            }
        }
    }

    companion object {
        const val ACTION_FUTURE_EVENT_ALERT = "io.github.ddastoor.eventtracker.action.FUTURE_EVENT_ALERT"
        const val ACTION_POSTPONE_FUTURE_EVENT = "io.github.ddastoor.eventtracker.action.POSTPONE_FUTURE_EVENT"
        const val ACTION_DISMISS_FUTURE_ALERT = "io.github.ddastoor.eventtracker.action.DISMISS_FUTURE_ALERT"

        const val EXTRA_EVENT_ID = "event_id"
        const val EXTRA_DELAY_SECONDS = "delay_seconds"
        const val EXTRA_NOTIFICATION_ID = "notification_id"

        const val DELAY_ONE_HOUR_SECONDS = 3_600L
        const val DELAY_ONE_DAY_SECONDS = 86_400L

        private const val ALERT_WINDOW_EARLY_TOLERANCE_SECONDS = 120L
    }
}
