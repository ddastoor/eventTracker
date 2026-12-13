package io.github.ddastoor.eventtracker.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.DueStatus

object ReminderNotifications {
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_QUICK_LOG = "quick_log"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            "Event reminders",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Reminders when a tracked event is due or overdue"
        }
        val quickLogChannel = NotificationChannel(
            CHANNEL_QUICK_LOG,
            "Quick-log confirmations",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Silent confirmation with Undo after quick-logging an event"
            setShowBadge(false)
        }
        manager.createNotificationChannel(remindersChannel)
        manager.createNotificationChannel(quickLogChannel)
    }

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    @SuppressLint("MissingPermission")
    fun showDueNotification(context: Context, type: EventType, dueStatus: DueStatus) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val notificationId = dueNotificationId(type.id)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val logIntent = Intent(context, LogEventActionReceiver::class.java).apply {
            action = LogEventActionReceiver.ACTION_LOG_EVENT
            putExtra(LogEventActionReceiver.EXTRA_TYPE_ID, type.id)
            putExtra(LogEventActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val logPending = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            logIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = formatTypeLabel(type)
        val body = when {
            dueStatus.state == DueState.OVERDUE -> {
                val overdueDays = -dueStatus.daysUntilDue
                "Overdue by $overdueDays ${pluralDays(overdueDays)} · last logged ${dueStatus.daysSinceLast}d ago"
            }
            dueStatus.daysUntilDue == 0 -> "Due today · every ${dueStatus.intervalDays}d"
            else -> "Due in ${dueStatus.daysUntilDue} ${pluralDays(dueStatus.daysUntilDue)} · every ${dueStatus.intervalDays}d"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .addAction(0, "Log now", logPending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun showQuickLogConfirmation(context: Context, type: EventType, event: Event) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val notificationId = quickLogNotificationId(event.id)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val undoIntent = Intent(context, LogEventActionReceiver::class.java).apply {
            action = LogEventActionReceiver.ACTION_UNDO_EVENT
            putExtra(LogEventActionReceiver.EXTRA_EVENT_ID, event.id)
            putExtra(LogEventActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val undoPending = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            undoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_QUICK_LOG)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Logged ${formatTypeLabel(type)}")
            .setContentText(event.note.ifBlank { "Saved and queued for sync" })
            .setContentIntent(openPending)
            .setSilent(true)
            .setAutoCancel(true)
            .addAction(0, "Undo", undoPending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    fun cancel(context: Context, notificationId: Int) {
        if (notificationId < 0) return
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationId)
        }
    }

    private fun dueNotificationId(typeId: String): Int = 10_000 + (typeId.hashCode() and 0x7FFF)

    private fun quickLogNotificationId(eventId: String): Int = 50_000 + (eventId.hashCode() and 0x7FFF)

    private fun formatTypeLabel(type: EventType): String =
        if (type.emoji.isNotBlank()) "${type.emoji} ${type.name}" else type.name

    private fun pluralDays(days: Int): String = if (days == 1) "day" else "days"
}
