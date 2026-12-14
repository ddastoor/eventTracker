package io.github.ddastoor.eventtracker.reminders

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.ExpiryCalculator
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class ReminderWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val prefs = ReminderPreferences(applicationContext)
        if (!prefs.isEnabled) return Result.success()

        val container = (applicationContext as? EventTrackerApp)?.container ?: return Result.success()
        if (container.account.value == null) return Result.success()

        val snapshot = container.repository.snapshot.value
        val now = nowEpochSeconds()
        val today = LocalDate.now().toEpochDay()
        val dueByType = DueCalculator.computeAll(snapshot, now)
        val typesById = snapshot.types.associateBy { it.id }

        for ((typeId, dueStatus) in dueByType) {
            if (dueStatus.state != DueState.DUE_SOON && dueStatus.state != DueState.OVERDUE) continue
            if (today < prefs.snoozedUntilDay(typeId)) continue
            if (prefs.lastNotifiedDay(typeId) >= today) continue
            val type = typesById[typeId] ?: continue
            ReminderNotifications.showDueNotification(applicationContext, type, dueStatus)
            prefs.markNotified(typeId, today)
        }

        val expiring = ExpiryCalculator.expiringOrExpiredEvents(snapshot.events, now, windowDays = 30)
        for ((event, status) in expiring) {
            val lastNotified = prefs.lastExpiryNotifiedDay(event.id)
            val shouldNotify = if (status.daysUntilExpiry <= 7) {
                lastNotified < today
            } else {
                lastNotified == Long.MIN_VALUE || (today - lastNotified) >= 7
            }
            if (!shouldNotify) continue
            ReminderNotifications.showExpiryNotification(
                context = applicationContext,
                type = typesById[event.typeId],
                event = event,
                expiryStatus = status,
            )
            prefs.markExpiryNotified(event.id, today)
        }
        return Result.success()
    }
}

object ReminderScheduler {
    private const val WORK_NAME = "eventtracker_reminders"

    fun syncSchedule(context: Context, enabled: Boolean) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            if (enabled) {
                val request = PeriodicWorkRequestBuilder<ReminderWorker>(12, TimeUnit.HOURS).build()
                wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } else {
                wm.cancelUniqueWork(WORK_NAME)
            }
        }
    }
}
