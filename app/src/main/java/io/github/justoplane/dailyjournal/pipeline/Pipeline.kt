package io.github.justoplane.dailyjournal.pipeline

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import io.github.justoplane.dailyjournal.Config
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.data.BlockedReason
import io.github.justoplane.dailyjournal.data.Entry
import io.github.justoplane.dailyjournal.data.EntryState
import io.github.justoplane.dailyjournal.drive.DriveClient
import io.github.justoplane.dailyjournal.record.AudioRemuxer
import io.github.justoplane.dailyjournal.record.RecordingService
import kotlinx.serialization.json.Json
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Moves each entry through RECORDED → AUDIO_UPLOADED → TRANSCRIBED → FORMATTED → APPENDED.
 * Each step saves its result before the next begins, so a retry resumes where it left off.
 */
object Pipeline {
    private const val TAG = "Pipeline"
    const val WORK_NAME = "process-queue"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * One queue worker processes entries strictly oldest first, so journal.md always ends up
     * newest-on-top even after a long offline stretch.
     *  - APPEND_OR_REPLACE (after a new recording) chains a fresh run after any running one,
     *    so an entry saved mid-run is never missed.
     *  - KEEP (app start / boot safety net) only makes sure a run exists.
     *  - REPLACE ("Retry now") restarts immediately, skipping any backoff.
     */
    fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        val request = OneTimeWorkRequestBuilder<ProcessQueueWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Config.BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            policy,
            request,
        )
    }

    /**
     * Runs every pending entry; returns how many were added to the journal.
     * Throws Transient/Blocked to stop the whole queue.
     */
    suspend fun processAll(context: Context): Int {
        val dao = Graph.db.entries()
        var appended = 0
        for (pending in dao.pending()) {
            if (pending.skipped) continue
            var entry = pending
            try {
                entry = process(context, entry)
                if (entry.state == EntryState.APPENDED) appended++
            } catch (e: EntryException) {
                val latest = dao.get(entry.id) ?: entry
                val attempts = latest.attempts + 1
                val skip = attempts >= Config.MAX_ENTRY_ATTEMPTS
                dao.update(latest.copy(attempts = attempts, lastError = e.message, skipped = skip))
                Log.e(TAG, "Entry ${entry.id} failed (attempt $attempts, skip=$skip)", e)
                if (skip) continue
                // Retry the queue later; don't let a newer entry jump ahead of this one.
                throw TransientException(e.message ?: "entry error", e)
            } catch (e: TransientException) {
                (dao.get(entry.id) ?: entry).let { dao.update(it.copy(lastError = e.message)) }
                throw e
            } finally {
                ProgressTracker.clear()
            }
        }
        return appended
    }

    private suspend fun process(context: Context, start: Entry): Entry {
        val dao = Graph.db.entries()
        var e = start
        if (e.state == EntryState.RECORDED) {
            e = uploadAudio(context, e)
            dao.update(e)
        }
        if (e.state == EntryState.AUDIO_UPLOADED) {
            e = transcribe(context, e)
            dao.update(e)
        }
        if (e.state == EntryState.TRANSCRIBED) {
            ProgressTracker.set(e.id, "Cleaning up the text")
            e = format(e)
            dao.update(e)
        }
        if (e.state == EntryState.FORMATTED) {
            ProgressTracker.set(e.id, "Adding to journal.md")
            e = append(e)
            dao.update(e)
        }
        return e
    }

    // --- Step 1: remux + upload audio ---------------------------------------------------

    fun m4aFile(context: Context, entry: Entry) = File(RecordingService.recordingsDir(context), "${entry.id}.m4a")

    private suspend fun ensureM4a(context: Context, entry: Entry): Pair<File, Entry> {
        val m4a = m4aFile(context, entry)
        var e = entry
        if (!m4a.exists() || m4a.length() == 0L) {
            ProgressTracker.set(entry.id, "Preparing audio")
            val src = File(entry.audioPath)
            if (!src.exists()) throw EntryException("Local audio file is missing: ${src.name}")
            val result = try {
                AudioRemuxer.toM4a(src, m4a)
            } catch (ex: Exception) {
                throw EntryException("Could not convert audio: ${ex.message}", ex)
            }
            if (e.durationMs == 0L || e.recovered) e = e.copy(durationMs = result.durationUs / 1000)
        }
        return m4a to e
    }

    private suspend fun uploadAudio(context: Context, entry: Entry): Entry {
        val (m4a, e) = ensureM4a(context, entry)
        val drive = Graph.drive
        ProgressTracker.set(e.id, "Uploading audio to Drive", 0f)
        val existing = drive.findByAppProperty(APP_PROP_ENTRY, e.id)
        val file = existing ?: run {
            val folder = audioFolder()
            drive.uploadFile(
                m4a, audioFileName(e), "audio/mp4", folder, mapOf(APP_PROP_ENTRY to e.id),
                onProgress = ProgressTracker.uploadReporter(e.id, "Uploading audio to Drive"),
            )
        }
        val link = file.webViewLink ?: drive.getFile(file.id)?.webViewLink
            ?: "https://drive.google.com/file/d/${file.id}/view"
        return e.copy(state = EntryState.AUDIO_UPLOADED, driveAudioFileId = file.id, driveAudioLink = link, lastError = null)
    }

    private val fileNameFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")

    suspend fun audioFileName(e: Entry): String {
        val minuteStart = e.recordedAt - Math.floorMod(e.recordedAt, 60_000L)
        val earlier = Graph.db.entries().countEarlierInMinute(minuteStart, e.recordedAt, e.id)
        val base = e.recordedTime.format(fileNameFormat)
        return if (earlier == 0) "$base.m4a" else "${base}_${earlier + 1}.m4a"
    }

    /** The chosen folder, verified to still exist. */
    private suspend fun rootFolder(): String {
        val s = Graph.settings.current()
        val id = s.driveFolderId ?: throw BlockedException(BlockedReason.DRIVE_FOLDER_MISSING)
        val f = Graph.drive.getFile(id)
        if (f == null || f.trashed) throw BlockedException(BlockedReason.DRIVE_FOLDER_MISSING)
        return id
    }

    private suspend fun audioFolder(): String {
        val root = rootFolder()
        val drive = Graph.drive
        Graph.settings.current().audioFolderId?.let { cached ->
            val f = drive.getFile(cached)
            if (f != null && !f.trashed) return cached
        }
        val folder = drive.findChild(root, Config.AUDIO_FOLDER_NAME, DriveClient.FOLDER_MIME)
            ?: drive.createFolder(Config.AUDIO_FOLDER_NAME, root)
        Graph.settings.setAudioFolderId(folder.id)
        return folder.id
    }

    private suspend fun journalFile(): String {
        val root = rootFolder()
        val drive = Graph.drive
        Graph.settings.current().journalFileId?.let { cached ->
            val f = drive.getFile(cached)
            if (f != null && !f.trashed) return cached
        }
        val file = drive.findChild(root, Config.JOURNAL_FILE_NAME)
            ?: drive.createTextFile(Config.JOURNAL_FILE_NAME, root, "", MARKDOWN_MIME)
        Graph.settings.setJournalFileId(file.id)
        return file.id
    }

    // --- Step 2: transcribe ---------------------------------------------------------------

    private suspend fun transcribe(context: Context, entry: Entry): Entry {
        val (m4a, e) = ensureM4a(context, entry)
        val chunkUs = Config.CHUNK_MINUTES * 60L * 1_000_000L
        val chunkDir = File(context.cacheDir, "chunks/${e.id}").apply { deleteRecursively(); mkdirs() }
        try {
            val chunks: List<File> = if (e.durationMs * 1000 > chunkUs) {
                try {
                    AudioRemuxer.split(m4a, chunkDir, chunkUs).map { it.first }
                } catch (ex: Exception) {
                    throw EntryException("Could not split audio: ${ex.message}", ex)
                }
            } else listOf(m4a)
            val parts = mutableListOf<String>()
            for ((i, chunk) in chunks.withIndex()) {
                val label = if (chunks.size > 1) " (part ${i + 1} of ${chunks.size})" else ""
                val previous = parts.lastOrNull()?.takeLast(Config.CHUNK_CONTEXT_CHARS)
                val upload = ProgressTracker.uploadReporter(e.id, "Sending audio to OpenAI$label")
                parts += Graph.openAi.transcribe(chunk, previous) { written, total ->
                    upload(written, total)
                    // Once the audio is sent, the wait is for transcription itself.
                    if (written >= total) ProgressTracker.set(e.id, "Transcribing$label")
                }.trim()
            }
            val text = parts.filter { it.isNotEmpty() }.joinToString(" ")
            return e.copy(state = EntryState.TRANSCRIBED, rawTranscript = text, lastError = null)
        } finally {
            chunkDir.deleteRecursively()
        }
    }

    // --- Step 3: format ---------------------------------------------------------------------

    private suspend fun format(e: Entry): Entry {
        val transcript = e.rawTranscript.orEmpty()
        val words = transcript.split(Regex("\\s+")).count { it.any(Char::isLetterOrDigit) }
        val formatted = if (words < Config.MIN_TRANSCRIPT_WORDS) {
            FormattedEntry.noSpeech()
        } else {
            Graph.openAi.format(transcript, e.recordedTime.toLocalDate().toString())
        }
        return e.copy(
            state = EntryState.FORMATTED,
            formattedJson = json.encodeToString(FormattedEntry.serializer(), formatted),
            lastError = null,
        )
    }

    // --- Step 4: add to journal.md --------------------------------------------------------

    private suspend fun append(e: Entry): Entry {
        val drive = Graph.drive
        val fileId = journalFile()
        val current = try {
            drive.downloadText(fileId)
        } catch (_: DriveClient.NotFound) {
            Graph.settings.setJournalFileId(null)
            throw TransientException("journal.md disappeared; will look for it again")
        }
        if (!JournalDocument.contains(current, e.id)) {
            val formatted = json.decodeFromString(FormattedEntry.serializer(), e.formattedJson!!)
            val includeTime = Graph.db.entries().countEarlierOnDate(e.localDate, e.recordedAt) > 0
            val md = EntryMarkdown.assemble(
                entryId = e.id,
                recordedAt = e.recordedTime,
                includeTime = includeTime,
                formatted = formatted,
                audioLink = e.driveAudioLink ?: "https://drive.google.com/file/d/${e.driveAudioFileId}/view",
                recovered = e.recovered,
            )
            drive.updateText(fileId, JournalDocument.insert(current, md), MARKDOWN_MIME)
        }
        return e.copy(state = EntryState.APPENDED, lastError = null, appendedAt = System.currentTimeMillis())
    }

    const val APP_PROP_ENTRY = "entryId"
    const val MARKDOWN_MIME = "text/markdown"
}
