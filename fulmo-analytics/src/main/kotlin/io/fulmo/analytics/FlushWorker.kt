package io.fulmo.analytics

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/** Expedited one-time flush when the app moves to the background (contract 8.2). */
internal class FlushWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // The engine schedules its own retries; a WorkManager retry would only duplicate them.
        FulmoAnalytics.flushFromWorker()
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "fulmo-analytics-flush"

        fun enqueue(context: Context, logger: FulmoLogger) {
            val request =
                OneTimeWorkRequestBuilder<FlushWorker>()
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                    )
                    .build()
            try {
                WorkManager.getInstance(context)
                    .enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
            } catch (e: IllegalStateException) {
                logger.warn("Fulmo: WorkManager unavailable, background flush skipped", e)
            }
        }
    }
}
