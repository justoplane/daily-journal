package io.github.justoplane.dailyjournal.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.record.RecordingService
import kotlinx.coroutines.launch

/** Handles the daily alarm and the reminder being swiped away. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Graph.appScope.launch {
            try {
                when (intent.action) {
                    ACTION_FIRE -> {
                        ReminderScheduler.schedule(context)
                        // Every day, no matter what was recorded earlier; only skipped while a
                        // recording is in progress at that moment.
                        if (!RecordingService.isRecording) {
                            Notifications.showReminder(context, System.currentTimeMillis(), alert = true)
                        }
                    }
                    ACTION_DISMISSED -> {
                        // Android 14+ lets users swipe away ongoing notifications; put it back
                        // (silently) until an entry is recorded for this reminder.
                        val firedAt = intent.getLongExtra(EXTRA_FIRED_AT, System.currentTimeMillis())
                        if (!ReminderScheduler.entryRecordedFor(firedAt) && !RecordingService.isRecording) {
                            Notifications.showReminder(context, firedAt, alert = false)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "io.github.justoplane.dailyjournal.REMINDER_FIRE"
        const val ACTION_DISMISSED = "io.github.justoplane.dailyjournal.REMINDER_DISMISSED"
        const val EXTRA_FIRED_AT = "fired_at"
    }
}
