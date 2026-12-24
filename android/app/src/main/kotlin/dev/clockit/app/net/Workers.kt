package dev.clockit.app.net

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.clockit.app.ClockItApplication
import java.util.concurrent.TimeUnit

/** Every 15 minutes with a network: a fallback for when there is no socket. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = ClockItApplication.graph(applicationContext)
        if (!graph.connector.connected.value) {
            graph.connector.syncOnce()
            // Often refused in the background, but free to try.
            graph.connect()
        }
        graph.upkeep()
        return Result.success()
    }
}

/** Every few hours, because Android forgets usage events. Also sets the alarms again, in case anything went wrong. */
class CollectWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ClockItApplication.graph(applicationContext).upkeep()
        return Result.success()
    }
}

object Work {
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            "collect", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CollectWorker>(4, TimeUnit.HOURS).build(),
        )
    }

    fun syncing(context: Context, on: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!on) {
            work.cancelUniqueWork("sync")
            return
        }
        work.enqueueUniquePeriodicWork(
            "sync", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }
}
