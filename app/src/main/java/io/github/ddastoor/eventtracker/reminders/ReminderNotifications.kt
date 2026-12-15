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
import androidx.core.net.toUri
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.integrations.DeepLinkParser
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.DueStatus
import io.github.ddastoor.eventtracker.stats.ExpiryState
import io.github.ddastoor.eventtracker.stats.ExpiryStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object ReminderNotifications {
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_QUICK_LOG = "quick_log"
    const val CHANNEL_UPCOMING = "upcoming_events"

    private val alertTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            "Event reminders",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Reminders when a tracked event is due, overdue, or expiring soon"
        }
        val quickLogChannel = NotificationChannel(
            CHANNEL_QUICK_LOG,
            "Quick-log confirmations",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Silent confirmation with Undo after quick-logging an event"
            setShowBadge(false)
        }
        val upcomingChannel = NotificationChannel(
            CHANNEL_UPCOMING,
            "Upcoming event alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Exact-time alerts for scheduled future events"
        }
        manager.createNotificationChannel(remindersChannel)
        manager.createNotificationChannel(quickLogChannel)
        manager.createNotificationChannel(upcomingChannel)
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

        val snoozeIntent = Intent(context, LogEventActionReceiver::class.java).apply {
            action = LogEventActionReceiver.ACTION_SNOOZE_REMINDER
            putExtra(LogEventActionReceiver.EXTRA_TYPE_ID, type.id)
            putExtra(LogEventActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val snoozePending = PendingIntent.getBroadcast(
            context,
            notificationId + 2,
            snoozeIntent,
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
            .addAction(0, "Snooze 1d", snoozePending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun showExpiryNotification(
        context: Context,
        type: EventType?,
        event: Event,
        expiryStatus: ExpiryStatus,
    ) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val notificationId = expiryNotificationId(event.id)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = type?.let(::formatTypeLabel) ?: "Event expiry"
        val statusText = when {
            expiryStatus.state == ExpiryState.EXPIRED -> {
                val ago = -expiryStatus.daysUntilExpiry
                "Expired $ago ${pluralDays(ago)} ago"
            }
            expiryStatus.daysUntilExpiry == 0 -> "Expires today"
            else -> "Expires in ${expiryStatus.daysUntilExpiry} ${pluralDays(expiryStatus.daysUntilExpiry)}"
        }
        val snippet = event.note.lineSequence().firstOrNull()?.trim().orEmpty()
        val body = if (snippet.isNotEmpty()) "$statusText · $snippet" else statusText

        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending)
            .setAutoCancel(true)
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

    @SuppressLint("MissingPermission")
    fun showUpcomingEventAlert(context: Context, type: EventType, event: Event) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val notificationId = upcomingNotificationId(event.id)
        val openIntent = Intent(
            Intent.ACTION_VIEW,
            DeepLinkParser.buildEventDeepLink(event.id, openEditor = false).toUri(),
            context,
            MainActivity::class.java,
        ).apply {
            putExtra(FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val doneIntent = Intent(context, FutureEventAlertReceiver::class.java).apply {
            action = FutureEventAlertReceiver.ACTION_DISMISS_FUTURE_ALERT
            putExtra(FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val donePending = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            doneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val snoozeIntent = Intent(context, FutureEventAlertReceiver::class.java).apply {
            action = FutureEventAlertReceiver.ACTION_POSTPONE_FUTURE_EVENT
            putExtra(FutureEventAlertReceiver.EXTRA_EVENT_ID, event.id)
            putExtra(FutureEventAlertReceiver.EXTRA_DELAY_SECONDS, FutureEventAlertReceiver.DELAY_ONE_HOUR_SECONDS)
            putExtra(FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val snoozePending = PendingIntent.getBroadcast(
            context,
            notificationId + 2,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val postponeIntent = Intent(
            Intent.ACTION_VIEW,
            DeepLinkParser.buildEventDeepLink(event.id, openEditor = true).toUri(),
            context,
            MainActivity::class.java,
        ).apply {
            putExtra(FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val postponePending = PendingIntent.getActivity(
            context,
            notificationId + 3,
            postponeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val formattedTime = Instant.ofEpochSecond(event.timestamp)
            .atZone(ZoneId.systemDefault())
            .format(alertTimeFormatter)
        val title = "${type.emoji.ifBlank { "⏰" }} ${type.name} · $formattedTime"
        val body = event.note.ifBlank { "Scheduled for now" }

        val notification = NotificationCompat.Builder(context, CHANNEL_UPCOMING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .addAction(0, "Done", donePending)
            .addAction(0, "Snooze 1h", snoozePending)
            .addAction(0, "Postpone", postponePending)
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

    private fun expiryNotificationId(eventId: String): Int = 30_000 + (eventId.hashCode() and 0x7FFF)

    private fun quickLogNotificationId(eventId: String): Int = 50_000 + (eventId.hashCode() and 0x7FFF)

    internal fun upcomingNotificationId(eventId: String): Int = 70_000 + (eventId.hashCode() and 0x7FFF)

    private fun formatTypeLabel(type: EventType): String =
        if (type.emoji.isNotBlank()) "${type.emoji} ${type.name}" else type.name

    private fun pluralDays(days: Int): String = if (days == 1) "day" else "days"
}
