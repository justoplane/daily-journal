package io.github.justoplane.dailyjournal.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.record.RecordingService
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Handles the daily alarm and the reminder being swiped away. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Graph.appScope.launch {
            try {
                when (intent.action) {
                    ACTION_FIRE -> {
                        ReminderScheduler.schedule(context)
                        val today = LocalDate.now()
                        if (!ReminderScheduler.entryRecordedOn(today) && !RecordingService.isRecording) {
                            Notifications.showReminder(context, today)
                        }
                    }
                    ACTION_DISMISSED -> {
                        // Android 14+ lets users swipe away ongoing notifications; put it back
                        // until an entry is recorded (for the reminder's day or today).
                        val forDate = intent.getStringExtra(EXTRA_DATE)?.let(LocalDate::parse) ?: LocalDate.now()
                        val recorded = ReminderScheduler.entryRecordedOn(forDate) ||
                            ReminderScheduler.entryRecordedOn(LocalDate.now())
                        if (!recorded && !RecordingService.isRecording) {
                            Notifications.showReminder(context, forDate)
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
        const val EXTRA_DATE = "date"
    }
}
