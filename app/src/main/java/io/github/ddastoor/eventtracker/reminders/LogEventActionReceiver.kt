package io.github.ddastoor.eventtracker.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import io.github.ddastoor.eventtracker.EventTrackerApp
import java.time.LocalDate

/**
 * Handles background one-tap actions from reminder notifications, home-screen widgets, and
 * quick-log confirmation notifications ("Log now", "Snooze 1d", and "Undo").
 */
class LogEventActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val container = (context.applicationContext as? EventTrackerApp)?.container ?: return
        val notificationId = intent?.getIntExtra(EXTRA_NOTIFICATION_ID, -1) ?: -1

        when (intent?.action) {
            ACTION_LOG_EVENT -> {
                val typeId = intent.getStringExtra(EXTRA_TYPE_ID)?.takeIf { it.isNotBlank() } ?: return
                val note = intent.getStringExtra(EXTRA_NOTE).orEmpty()
                val force = intent.getBooleanExtra(EXTRA_FORCE, false)
                if (!force) {
                    val elapsedSeconds = container.checkDuplicateCooldownSeconds(typeId)
                    if (elapsedSeconds != null) {
                        val whenStr = if (elapsedSeconds < 60L) {
                            "${elapsedSeconds}s ago"
                        } else {
                            "${(elapsedSeconds / 60L).coerceAtLeast(1)}m ago"
                        }
                        Toast.makeText(
                            context,
                            "Already logged $whenStr (cooldown active)",
                            Toast.LENGTH_SHORT,
                        ).show()
                        return
                    }
                }
                val event = container.quickLogType(typeId, note) ?: return
                if (notificationId >= 0) ReminderNotifications.cancel(context, notificationId)
                val type = container.repository.snapshot.value.type(typeId)
                if (type != null) {
                    ReminderNotifications.showQuickLogConfirmation(context, type, event)
                    val label = if (type.emoji.isNotBlank()) "${type.emoji} ${type.name}" else type.name
                    Toast.makeText(context, "Logged $label", Toast.LENGTH_SHORT).show()
                }
                container.notifySnapshotUpdated()
            }
            ACTION_SNOOZE_REMINDER -> {
                val typeId = intent.getStringExtra(EXTRA_TYPE_ID)?.takeIf { it.isNotBlank() } ?: return
                val untilDay = LocalDate.now().toEpochDay() + 1L
                container.reminderPrefs.snoozeType(typeId, untilDay)
                if (notificationId >= 0) ReminderNotifications.cancel(context, notificationId)
                Toast.makeText(context, "Snoozed for 1 day", Toast.LENGTH_SHORT).show()
            }
            ACTION_UNDO_EVENT -> {
                val eventId = intent.getStringExtra(EXTRA_EVENT_ID)?.takeIf { it.isNotBlank() } ?: return
                container.undoEvent(eventId)
                if (notificationId >= 0) ReminderNotifications.cancel(context, notificationId)
                Toast.makeText(context, "Undone", Toast.LENGTH_SHORT).show()
                container.notifySnapshotUpdated()
            }
        }
    }

    companion object {
        const val ACTION_LOG_EVENT = "io.github.ddastoor.eventtracker.action.LOG_EVENT"
        const val ACTION_UNDO_EVENT = "io.github.ddastoor.eventtracker.action.UNDO_EVENT"
        const val ACTION_SNOOZE_REMINDER = "io.github.ddastoor.eventtracker.action.SNOOZE_REMINDER"

        const val EXTRA_TYPE_ID = "type_id"
        const val EXTRA_NOTE = "note"
        const val EXTRA_EVENT_ID = "event_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_FORCE = "force"
    }
}
