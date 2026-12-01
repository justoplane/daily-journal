package io.github.justoplane.dailyjournal.pipeline

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.notify.Notifications

class ProcessQueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Paused on an owner-fixable problem; settings changes clear this and re-enqueue.
        if (Graph.settings.current().blocked != null) return Result.failure()
        return try {
            val added = Pipeline.processAll(applicationContext)
            if (added > 0) {
                Notifications.cancel(applicationContext, Notifications.ID_ERROR)
                Notifications.showStatus(
                    applicationContext, Notifications.ID_ADDED,
                    if (added == 1) "Entry added" else "$added entries added",
                    "Your journal in Drive is up to date.",
                    timeoutMs = 60 * 60 * 1000L,
                )
            }
            Result.success()
        } catch (e: TransientException) {
            Log.w(TAG, "Transient failure, will retry (attempt $runAttemptCount)", e)
            Result.retry()
        } catch (e: BlockedException) {
            Log.w(TAG, "Blocked: ${e.reason}", e)
            Graph.settings.setBlocked(e.reason, e.message)
            Notifications.showError(applicationContext, e.reason.message)
            Result.failure()
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected failure", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ProcessQueueWorker"
    }
}
