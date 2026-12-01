package io.github.justoplane.dailyjournal.record

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.justoplane.dailyjournal.Config
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.data.Entry
import io.github.justoplane.dailyjournal.data.EntryState
import io.github.justoplane.dailyjournal.notify.Notifications
import io.github.justoplane.dailyjournal.notify.ReminderScheduler
import io.github.justoplane.dailyjournal.pipeline.Pipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Microphone foreground service. Started straight from the notification's Record action
 * (PendingIntent.getForegroundService), which Android treats as a user interaction that
 * grants while-in-use microphone access even when the app is in the background.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var recorder: MediaRecorder? = null
    private var entry: Entry? = null
    private var startedElapsed = 0L
    private var peakAmplitude = 0
    private var amplitudeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart()
            ACTION_STOP -> scope.launch { lock.withLock { finish(reason = "stop") } }
            else -> if (entry == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun handleStart() {
        // A second Record tap while recording keeps the original start time on the timer.
        val startedAt = _recordingSince.value ?: System.currentTimeMillis()
        // startForeground must happen right away; this is the call Android may refuse when
        // the start does not count as a user interaction.
        try {
            ServiceCompat.startForeground(
                this, Notifications.ID_RECORDING, Notifications.recording(this, startedAt),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        } catch (e: Exception) {
            val why = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException ->
                    "Android blocked recording from the background."
                e is SecurityException -> "Microphone permission is missing. Open the app to grant it."
                else -> "Could not start recording: ${e.message}"
            }
            Log.e(TAG, "startForeground failed", e)
            Notifications.showError(this, why)
            stopSelf()
            return
        }
        Notifications.cancel(this, Notifications.ID_REMINDER)
        scope.launch {
            lock.withLock {
                if (entry != null) return@withLock // already recording
                try {
                    beginRecording(startedAt)
                } catch (e: Exception) {
                    Log.e(TAG, "Recording failed to start", e)
                    Notifications.showError(this@RecordingService, "Recording failed to start: ${e.message}")
                    cleanupFailedStart()
                    stopEverything()
                }
            }
        }
    }

    private suspend fun beginRecording(startedAt: Long) {
        val zone = ZoneId.systemDefault()
        val id = UUID.randomUUID().toString()
        val file = File(recordingsDir(this), "$id.aac")
        val newEntry = Entry(
            id = id,
            recordedAt = startedAt,
            zoneId = zone.id,
            localDate = LocalDate.now(zone).toString(),
            audioPath = file.absolutePath,
            state = EntryState.RECORDING,
        )
        // Mark this id as live *before* inserting, so crash recovery never touches it.
        activeEntryId = id
        entry = newEntry
        Graph.db.entries().insert(newEntry)

        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        rec.setAudioSource(MediaRecorder.AudioSource.MIC)
        // ADTS is a stream of self-contained frames: a file cut off mid-write stays playable.
        rec.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        rec.setAudioChannels(Config.AUDIO_CHANNELS)
        rec.setAudioSamplingRate(Config.AUDIO_SAMPLE_RATE)
        rec.setAudioEncodingBitRate(Config.AUDIO_BIT_RATE)
        rec.setOutputFile(file.absolutePath)
        rec.setOnErrorListener { _, what, extra ->
            Log.e(TAG, "MediaRecorder error what=$what extra=$extra")
            scope.launch { lock.withLock { finish(reason = "recorder error $what/$extra") } }
        }
        rec.prepare()
        rec.start()
        recorder = rec
        startedElapsed = SystemClock.elapsedRealtime()
        peakAmplitude = 0
        acquireWakeLock()
        _recordingSince.value = startedAt
        amplitudeJob = scope.launch {
            while (isActive) {
                runCatching { recorder?.maxAmplitude ?: 0 }.getOrNull()?.let { if (it > peakAmplitude) peakAmplitude = it }
                delay(500)
            }
        }
        Log.i(TAG, "Recording $id to $file")
    }

    /** Stops the recorder and hands the entry to the pipeline. Caller holds [lock]. */
    private suspend fun finish(reason: String) {
        val current = entry
        if (current == null) {
            stopEverything()
            return
        }
        amplitudeJob?.cancel()
        // One last amplitude sample before stopping.
        runCatching { recorder?.maxAmplitude ?: 0 }.getOrNull()?.let { if (it > peakAmplitude) peakAmplitude = it }
        val rec = recorder
        recorder = null
        try {
            rec?.stop()
        } catch (e: RuntimeException) {
            // stop() throws if no valid audio was captured (e.g. Stop pressed instantly).
            Log.w(TAG, "MediaRecorder.stop failed", e)
        } finally {
            rec?.release()
        }
        val durationMs = SystemClock.elapsedRealtime() - startedElapsed
        val file = File(current.audioPath)
        val dao = Graph.db.entries()
        if (!file.exists() || file.length() == 0L) {
            dao.delete(current.id)
            file.delete()
            Notifications.showStatus(this, Notifications.ID_SAVED, "Nothing was recorded", timeoutMs = 15_000)
            entry = null
            activeEntryId = null
            ReminderScheduler.catchUp(this)
        } else {
            dao.update(current.copy(state = EntryState.RECORDED, durationMs = durationMs))
            entry = null
            activeEntryId = null
            Notifications.cancel(this, Notifications.ID_REMINDER)
            val warning = if (peakAmplitude == 0) {
                "Warning: the audio was silent. Android may have blocked the microphone."
            } else null
            Notifications.showStatus(
                this, Notifications.ID_SAVED, "Entry saved",
                warning ?: "It will be added to your journal when you're online.",
                timeoutMs = if (warning == null) 30_000 else null,
            )
            Pipeline.enqueue(this)
            Log.i(TAG, "Saved ${current.id} (${durationMs}ms, peak=$peakAmplitude, reason=$reason)")
        }
        stopEverything()
    }

    private suspend fun cleanupFailedStart() {
        val current = entry ?: return
        runCatching { recorder?.release() }
        recorder = null
        Graph.db.entries().delete(current.id)
        File(current.audioPath).delete()
        entry = null
        activeEntryId = null
    }

    private fun stopEverything() {
        _recordingSince.value = null
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DailyJournal:recording").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        // If the system tears the service down mid-recording, finalize what we have.
        if (entry != null) {
            kotlinx.coroutines.runBlocking { lock.withLock { finish(reason = "service destroyed") } }
        }
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RecordingService"
        const val ACTION_START = "io.github.justoplane.dailyjournal.RECORD_START"
        const val ACTION_STOP = "io.github.justoplane.dailyjournal.RECORD_STOP"

        /** Id of the entry currently being recorded in this process, if any. */
        @Volatile
        var activeEntryId: String? = null
            private set

        val isRecording: Boolean get() = activeEntryId != null

        private val _recordingSince = MutableStateFlow<Long?>(null)
        /** Start time (epoch ms) of the current recording, or null; for the settings screen. */
        val recordingSince: StateFlow<Long?> = _recordingSince

        fun recordingsDir(context: Context): File =
            File(context.filesDir, "recordings").apply { mkdirs() }

        /** "Record now" from the settings screen (app is in the foreground). */
        fun start(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, RecordingService::class.java).setAction(ACTION_START),
        )

        fun stop(context: Context) = context.startService(
            Intent(context, RecordingService::class.java).setAction(ACTION_STOP),
        )
    }
}
