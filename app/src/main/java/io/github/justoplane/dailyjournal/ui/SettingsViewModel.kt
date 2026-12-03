package io.github.justoplane.dailyjournal.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.drive.DriveClient
import io.github.justoplane.dailyjournal.drive.DriveFile
import io.github.justoplane.dailyjournal.notify.Notifications
import io.github.justoplane.dailyjournal.notify.ReminderScheduler
import io.github.justoplane.dailyjournal.pipeline.Pipeline
import io.github.justoplane.dailyjournal.record.RecordingService
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.justoplane.dailyjournal.pipeline.ProgressTracker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FolderBrowserState(
    /** Path from My Drive down to the folder being shown. */
    val path: List<DriveFile> = listOf(DriveFile(id = "root", name = "My Drive")),
    val children: List<DriveFile> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = Graph.settings
    private val dao = Graph.db.entries()

    val snapshot = settings.snapshots
    val pendingCount = dao.observePendingCount()
    val latestError = dao.observeLatestError()
    val recordingSince = RecordingService.recordingSince
    val recent = dao.observeRecent(RECENT_LIMIT)
    val progress = ProgressTracker.current

    /** Plain-words state of the WorkManager queue (null when idle). */
    val queueStatus: Flow<String?> = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWorkFlow(Pipeline.WORK_NAME)
        .map(::describeQueue)

    private fun describeQueue(infos: List<WorkInfo>): String? {
        val active = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            ?: infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
            ?: infos.firstOrNull { it.state == WorkInfo.State.BLOCKED }
            ?: return null
        return when (active.state) {
            WorkInfo.State.RUNNING -> "working"
            WorkInfo.State.ENQUEUED -> {
                val next = active.nextScheduleTimeMillis
                if (active.runAttemptCount > 0 && next != Long.MAX_VALUE && next > System.currentTimeMillis()) {
                    val at = Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                    "will retry at $at (attempt ${active.runAttemptCount + 1})"
                } else {
                    "waiting for a network connection"
                }
            }
            else -> "queued"
        }
    }

    private val _message = MutableStateFlow<String?>(null)
    /** One-line feedback for the last action (test key, connect, etc.). */
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _keyTest = MutableStateFlow<String?>(null)
    val keyTest: StateFlow<String?> = _keyTest.asStateFlow()

    private val _browser = MutableStateFlow<FolderBrowserState?>(null)
    val browser: StateFlow<FolderBrowserState?> = _browser.asStateFlow()

    fun clearMessage() { _message.value = null }

    /** Something the owner fixed may have unblocked the queue. */
    private suspend fun unblockAndEnqueue() {
        settings.setBlocked(null)
        Notifications.cancel(getApplication(), Notifications.ID_ERROR)
        Pipeline.enqueue(getApplication())
    }

    // --- OpenAI key ------------------------------------------------------------------------

    fun saveKey(key: String) = viewModelScope.launch {
        settings.setOpenAiKey(key)
        _keyTest.value = if (key.isBlank()) "Key removed" else "Saved"
        if (key.isNotBlank()) unblockAndEnqueue()
    }

    fun testKey(typed: String) = viewModelScope.launch {
        _keyTest.value = "Testing…"
        val key = typed.ifBlank { settings.openAiKey().orEmpty() }
        if (key.isBlank()) {
            _keyTest.value = "Enter a key first"
            return@launch
        }
        _keyTest.value = Graph.openAi.testKey(key)?.let { "Error: $it" } ?: "OK"
    }

    // --- Google ----------------------------------------------------------------------------

    /** Starts authorization; [launch] is called if Google needs to show consent UI. */
    fun connectGoogle(launch: (PendingIntent) -> Unit) = viewModelScope.launch {
        try {
            val result = Graph.googleAuth.authorize(settings.current().accountEmail)
            if (result.hasResolution()) {
                launch(result.pendingIntent!!)
            } else {
                finishConnect(result.accessToken)
            }
        } catch (e: Exception) {
            Log.e(TAG, "connect failed", e)
            _message.value = "Google connect failed: ${e.message}"
        }
    }

    fun onAuthResult(data: Intent?) = viewModelScope.launch {
        try {
            val result = Graph.googleAuth.resultFromIntent(data)
            finishConnect(result.accessToken)
        } catch (e: Exception) {
            Log.e(TAG, "auth result failed", e)
            _message.value = "Google connect failed: ${e.message}"
        }
    }

    private suspend fun finishConnect(token: String?) {
        if (token == null) {
            _message.value = "Google returned no access token"
            return
        }
        val email = try {
            DriveClient(Graph.http) { token }.accountEmail()
        } catch (e: Exception) {
            _message.value = "Connected, but could not read the account email: ${e.message}"
            null
        }
        if (email != null) {
            settings.setAccountEmail(email)
            _message.value = "Connected as $email"
            unblockAndEnqueue()
        }
    }

    fun disconnectGoogle() = viewModelScope.launch {
        settings.current().accountEmail?.let { Graph.googleAuth.revoke(it) }
        settings.setAccountEmail(null)
        settings.clearDriveFolder()
        _message.value = "Disconnected"
    }

    // --- Folder browser ------------------------------------------------------------------

    fun openBrowser() {
        _browser.value = FolderBrowserState()
        loadCurrent()
    }

    fun closeBrowser() { _browser.value = null }

    private fun loadCurrent() = viewModelScope.launch {
        val state = _browser.value ?: return@launch
        _browser.value = state.copy(loading = true, error = null)
        try {
            val children = Graph.drive.listFolders(state.path.last().id)
            _browser.update { it?.copy(children = children, loading = false) }
        } catch (e: Exception) {
            _browser.update { it?.copy(loading = false, error = e.message ?: e.toString()) }
        }
    }

    fun enterFolder(folder: DriveFile) {
        _browser.update { it?.copy(path = it.path + folder, children = emptyList()) }
        loadCurrent()
    }

    fun browserBack() {
        val state = _browser.value ?: return
        if (state.path.size <= 1) closeBrowser()
        else {
            _browser.value = state.copy(path = state.path.dropLast(1), children = emptyList())
            loadCurrent()
        }
    }

    fun createFolder(name: String) = viewModelScope.launch {
        val state = _browser.value ?: return@launch
        try {
            val folder = Graph.drive.createFolder(name.trim(), state.path.last().id)
            enterFolder(folder)
        } catch (e: Exception) {
            _browser.update { it?.copy(error = e.message) }
        }
    }

    fun useCurrentFolder() = viewModelScope.launch {
        val state = _browser.value ?: return@launch
        val folder = state.path.last()
        settings.setDriveFolder(folder.id, if (folder.id == "root") "My Drive" else folder.name)
        _browser.value = null
        _message.value = "Journal folder set to ${state.path.joinToString(" / ") { it.name }}"
        unblockAndEnqueue()
    }

    // --- Reminder, status ------------------------------------------------------------------

    fun setReminderTime(hour: Int, minute: Int) = viewModelScope.launch {
        settings.setReminderTime(hour, minute)
        ReminderScheduler.schedule(getApplication())
        _message.value = "Reminder set for %d:%02d".format(hour, minute)
    }

    fun retryNow() = viewModelScope.launch {
        dao.clearSkipped()
        settings.setBlocked(null)
        Notifications.cancel(getApplication(), Notifications.ID_ERROR)
        Pipeline.enqueue(getApplication(), ExistingWorkPolicy.REPLACE)
        _message.value = "Retrying queued entries"
    }

    fun recordNow() = RecordingService.start(getApplication())
    fun stopRecording() = RecordingService.stop(getApplication())

    fun clearNotifications() = viewModelScope.launch {
        Notifications.clearAll(getApplication(), recording = RecordingService.isRecording)
        val s = settings.current()
        _message.value = "Notifications cleared. The next reminder comes at %d:%02d.".format(s.reminderHour, s.reminderMinute) +
            if (RecordingService.isRecording) " The recording notification stays until you stop recording." else ""
    }

    fun showTestReminder() = Notifications.showReminder(getApplication(), System.currentTimeMillis(), alert = true)

    companion object {
        private const val TAG = "SettingsViewModel"
        private const val RECENT_LIMIT = 10
    }
}
