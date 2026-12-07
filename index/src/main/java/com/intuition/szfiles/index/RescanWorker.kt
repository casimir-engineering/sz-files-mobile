package com.intuition.szfiles.index

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** A cheap full rescan (unchanged files cost one lookup) while the phone charges, at most every 12 hours. */
internal class RescanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Indexer.start(AppGraph)
        Indexer.awaitReady()
        withContext(Indexer.dispatcher) {
            Indexer.walkAll()
            Indexer.afterChanges()
        }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<RescanWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .setInitialDelay(6, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("szf-index-rescan", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
