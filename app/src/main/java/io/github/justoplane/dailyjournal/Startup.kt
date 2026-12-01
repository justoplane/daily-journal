package io.github.justoplane.dailyjournal

import android.content.Context
import android.util.Log
import androidx.work.ExistingWorkPolicy
import io.github.justoplane.dailyjournal.data.EntryState
import io.github.justoplane.dailyjournal.pipeline.Pipeline
import io.github.justoplane.dailyjournal.record.RecordingService
import java.io.File

object Startup {
    private const val TAG = "Startup"

    /**
     * Any row still RECORDING that is not the live recording in this process was cut short
     * (crash, force-stop, battery died). Journal whatever audio was captured, then make sure
     * the queue is running for every unfinished entry.
     */
    suspend fun recoverAndEnqueue(context: Context) {
        val dao = Graph.db.entries()
        for (e in dao.inRecordingState()) {
            if (e.id == RecordingService.activeEntryId) continue
            val file = File(e.audioPath)
            if (!file.exists() || file.length() == 0L) {
                Log.w(TAG, "Dropping empty interrupted recording ${e.id}")
                dao.delete(e.id)
                file.delete()
            } else {
                Log.w(TAG, "Recovering interrupted recording ${e.id}")
                dao.update(e.copy(state = EntryState.RECORDED, recovered = true))
            }
        }
        if (dao.pending().isNotEmpty()) Pipeline.enqueue(context, ExistingWorkPolicy.KEEP)
    }
}
