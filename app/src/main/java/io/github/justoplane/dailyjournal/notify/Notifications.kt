package io.github.justoplane.dailyjournal.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.justoplane.dailyjournal.R
import io.github.justoplane.dailyjournal.record.RecordingService
import io.github.justoplane.dailyjournal.ui.MainActivity

object Notifications {
    const val CHANNEL_REMINDER = "reminder"
    // v2: the original low-importance channels counted as "silent", which Android hides on the
    // lock screen and collapses in the shade (hiding the Stop button). An app can't raise a
    // channel's importance after creation, hence new IDs.
    const val CHANNEL_RECORDING = "recording_v2"
    const val CHANNEL_STATUS = "status_v2"
    private val OBSOLETE_CHANNELS = listOf("recording", "status")

    const val ID_REMINDER = 1
    const val ID_RECORDING = 2
    const val ID_SAVED = 3
    const val ID_ADDED = 4
    const val ID_ERROR = 5

    private const val REQ_RECORD = 10
    private const val REQ_STOP = 11
    private const val REQ_OPEN = 12
    private const val REQ_DISMISS = 13

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        OBSOLETE_CHANNELS.forEach(nm::deleteNotificationChannel)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_REMINDER, "Daily reminder", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "The daily \"Time to journal\" reminder"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                // Default importance (visible on the lock screen, expanded with its Stop button)
                // but with no sound or vibration.
                NotificationChannel(CHANNEL_RECORDING, "Recording", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Shown while a journal entry is being recorded"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
                NotificationChannel(CHANNEL_STATUS, "Status", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Entry saved / added, and problems that need attention"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun post(context: Context, id: Int, notification: Notification) {
        if (!canPost(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call; nothing useful to do.
        }
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)

    /**
     * Clears every notification the app has posted, except the recording notification while a
     * recording is running (Android keeps it for as long as the microphone is in use).
     * Cancelling from the app does not fire the reminder's delete intent, so the reminder
     * stays away until the next day's reminder time.
     */
    fun clearAll(context: Context, recording: Boolean) {
        listOf(ID_REMINDER, ID_SAVED, ID_ADDED, ID_ERROR).forEach { cancel(context, it) }
        if (!recording) cancel(context, ID_RECORDING)
    }

    private fun openSettingsIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, REQ_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Record action: starts the microphone foreground service directly from the tap. */
    fun recordIntent(context: Context): PendingIntent =
        PendingIntent.getForegroundService(
            context, REQ_RECORD,
            Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_START),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun stopIntent(context: Context): PendingIntent =
        PendingIntent.getService(
            context, REQ_STOP,
            Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /**
     * Posts the daily reminder. [firedAt] is when this reminder was due; dismissing it re-posts
     * it until an entry is recorded after that. [alert] is false for silent re-posts.
     */
    fun showReminder(context: Context, firedAt: Long, alert: Boolean) {
        val dismissed = PendingIntent.getBroadcast(
            context, REQ_DISMISS,
            Intent(context, ReminderReceiver::class.java)
                .setAction(ReminderReceiver.ACTION_DISMISSED)
                .putExtra(ReminderReceiver.EXTRA_FIRED_AT, firedAt),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Time to journal")
            .setContentText("Tap Record to start your entry.")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSilent(!alert)
            .setContentIntent(openSettingsIntent(context))
            .setDeleteIntent(dismissed)
            .addAction(R.drawable.ic_notification, "Record", recordIntent(context))
            .build()
        // Cancel first so a new day's reminder alerts even if yesterday's is still showing.
        if (alert) cancel(context, ID_REMINDER)
        post(context, ID_REMINDER, n)
    }

    /** Built by the foreground service; also used for its startForeground call. */
    fun recording(context: Context, startedAtMillis: Long): Notification =
        NotificationCompat.Builder(context, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Recording…")
            .setContentText("Tap Stop when you're done.")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(startedAtMillis)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setContentIntent(openSettingsIntent(context))
            .addAction(R.drawable.ic_notification, "Stop", stopIntent(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun showStatus(context: Context, id: Int, title: String, text: String? = null, timeoutMs: Long? = null) {
        val n = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .apply { if (text != null) setContentText(text) }
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(openSettingsIntent(context))
            .apply { if (timeoutMs != null) setTimeoutAfter(timeoutMs) }
            .build()
        post(context, id, n)
    }

    fun showError(context: Context, message: String) {
        val n = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Journal needs attention")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openSettingsIntent(context))
            .build()
        post(context, ID_ERROR, n)
    }
}
