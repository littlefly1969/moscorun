package it.moscorun.app.scale

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import java.util.concurrent.TimeUnit
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.moscorun.app.AppGraph
import it.moscorun.app.server.MoscoRunServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ScaleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val expected = inputData.getString("scope") ?: return@withContext Result.failure()
        val target = ScaleTarget.current(applicationContext)
        if (target == null || target.scope != expected) {
            WorkManager.getInstance(applicationContext).cancelUniqueWork("scale-recovery-$expected")
            return@withContext Result.success()
        }
        val api = MoscoRunServer(target.url, target.token)
        ScaleQueue(applicationContext).use { queue ->
            for (event in queue.list(target.scope, pending = true)) {
                if (isStopped || ScaleTarget.current(applicationContext)?.scope != target.scope) return@withContext Result.success()
                when (api.uploadWeighing(event.json())) {
                    200, 201 -> queue.mark(target.scope, event.id, "synced")
                    400, 409, 413 -> queue.mark(target.scope, event.id, "rejected")
                    401, 403 -> return@withContext Result.failure()
                    else -> return@withContext Result.retry()
                }
            }
            if (queue.list(target.scope, pending = true).isEmpty()) Result.success() else Result.retry()
        }
    }

    companion object {
        private const val TAG = "moscorun-scale-sync"

        internal fun forget(context: Context) {
            // Even if scheduling is unavailable, explicit disconnect must erase local readings.
            runCatching { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }
            ScaleQueue(context).use { it.clearAll() }
            context.getSharedPreferences("moscorun-scale-selection", Context.MODE_PRIVATE).edit().clear().commit()
        }

        /** Register before capture, closing the crash window between durable insert and one-time enqueue. */
        internal fun ensureRecovery(context: Context, scope: String): androidx.work.Operation {
            val network = if (AppGraph.of(context).prefs.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = PeriodicWorkRequestBuilder<ScaleWorker>(1, TimeUnit.HOURS)
                .setInputData(workDataOf("scope" to scope)).addTag(TAG)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .build()
            return WorkManager.getInstance(context).enqueueUniquePeriodicWork("scale-recovery-$scope", ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        internal fun schedule(context: Context, scope: String) {
            val network = if (AppGraph.of(context).prefs.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<ScaleWorker>()
                .setInputData(workDataOf("scope" to scope))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("scale-$scope", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
