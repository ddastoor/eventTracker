package io.github.ddastoor.eventtracker.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import io.github.ddastoor.eventtracker.EventTrackerApp
import java.util.concurrent.TimeUnit

/**
 * Drains pending offline operations to Google Sheets even after the app process has been closed.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? EventTrackerApp)?.container ?: return Result.success()
        if (container.account.value == null) return Result.success()
        val externalUpdates = runCatching { container.pullExternalScheduleChanges() }.getOrDefault(0)
        if (externalUpdates == 0 && container.repository.pendingOps.value.isEmpty()) {
            return Result.success()
        }
        container.repository.syncNow()
        val status = container.repository.status.value
        return when {
            status.needsAuth -> Result.failure()
            status.error != null -> Result.retry()
            else -> Result.success()
        }
    }
}

object SyncScheduler {
    private const val WORK_NAME = "eventtracker_sync"

    fun schedule(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, req)
        }
    }

    fun cancel(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
