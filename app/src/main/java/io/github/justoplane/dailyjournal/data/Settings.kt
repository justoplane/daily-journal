package io.github.justoplane.dailyjournal.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.justoplane.dailyjournal.Config
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Why the pipeline is paused until the owner fixes something in settings. */
enum class BlockedReason(val message: String) {
    OPENAI_KEY_MISSING("OpenAI API key is missing. Add it in settings."),
    OPENAI_KEY_INVALID("OpenAI rejected the API key. Check it in settings."),
    OPENAI_BILLING("OpenAI says the account has no credit or hit its budget limit."),
    GOOGLE_NOT_CONNECTED("Google account is not connected. Connect it in settings."),
    GOOGLE_NEEDS_CONSENT("Google needs you to re-authorize Drive access. Open settings and tap Connect."),
    DRIVE_FOLDER_MISSING("No Drive folder chosen, or the chosen folder was deleted. Choose one in settings."),
}

data class SettingsSnapshot(
    val reminderHour: Int,
    val reminderMinute: Int,
    val accountEmail: String?,
    val driveFolderId: String?,
    val driveFolderName: String?,
    val journalFileId: String?,
    val audioFolderId: String?,
    val blocked: BlockedReason?,
    val blockedDetail: String?,
    val hasOpenAiKey: Boolean,
)

class Settings(private val context: Context) {
    private object Keys {
        val reminderHour = intPreferencesKey("reminder_hour")
        val reminderMinute = intPreferencesKey("reminder_minute")
        val accountEmail = stringPreferencesKey("account_email")
        val driveFolderId = stringPreferencesKey("drive_folder_id")
        val driveFolderName = stringPreferencesKey("drive_folder_name")
        val journalFileId = stringPreferencesKey("journal_file_id")
        val audioFolderId = stringPreferencesKey("audio_folder_id")
        val blocked = stringPreferencesKey("blocked_reason")
        val blockedDetail = stringPreferencesKey("blocked_detail")
        val openAiKeyCipher = stringPreferencesKey("openai_key_cipher")
    }

    val snapshots: Flow<SettingsSnapshot> = context.dataStore.data.map { p ->
        SettingsSnapshot(
            reminderHour = p[Keys.reminderHour] ?: Config.DEFAULT_REMINDER_HOUR,
            reminderMinute = p[Keys.reminderMinute] ?: Config.DEFAULT_REMINDER_MINUTE,
            accountEmail = p[Keys.accountEmail],
            driveFolderId = p[Keys.driveFolderId],
            driveFolderName = p[Keys.driveFolderName],
            journalFileId = p[Keys.journalFileId],
            audioFolderId = p[Keys.audioFolderId],
            blocked = p[Keys.blocked]?.let { runCatching { BlockedReason.valueOf(it) }.getOrNull() },
            blockedDetail = p[Keys.blockedDetail],
            hasOpenAiKey = p[Keys.openAiKeyCipher] != null,
        )
    }

    suspend fun current(): SettingsSnapshot = snapshots.first()

    suspend fun setReminderTime(hour: Int, minute: Int) = context.dataStore.edit {
        it[Keys.reminderHour] = hour
        it[Keys.reminderMinute] = minute
    }

    suspend fun setAccountEmail(email: String?) = context.dataStore.edit {
        if (email == null) it.remove(Keys.accountEmail) else it[Keys.accountEmail] = email
    }

    /** Choosing a new folder forgets the cached journal/audio IDs of the old one. */
    suspend fun setDriveFolder(id: String, name: String) = context.dataStore.edit {
        it[Keys.driveFolderId] = id
        it[Keys.driveFolderName] = name
        it.remove(Keys.journalFileId)
        it.remove(Keys.audioFolderId)
    }

    suspend fun clearDriveFolder() = context.dataStore.edit {
        it.remove(Keys.driveFolderId)
        it.remove(Keys.driveFolderName)
        it.remove(Keys.journalFileId)
        it.remove(Keys.audioFolderId)
    }

    suspend fun setJournalFileId(id: String?) = context.dataStore.edit {
        if (id == null) it.remove(Keys.journalFileId) else it[Keys.journalFileId] = id
    }

    suspend fun setAudioFolderId(id: String?) = context.dataStore.edit {
        if (id == null) it.remove(Keys.audioFolderId) else it[Keys.audioFolderId] = id
    }

    suspend fun setBlocked(reason: BlockedReason?, detail: String? = null) = context.dataStore.edit {
        if (reason == null) {
            it.remove(Keys.blocked)
            it.remove(Keys.blockedDetail)
        } else {
            it[Keys.blocked] = reason.name
            if (detail == null) it.remove(Keys.blockedDetail) else it[Keys.blockedDetail] = detail
        }
    }

    suspend fun setOpenAiKey(key: String?) = context.dataStore.edit {
        if (key.isNullOrBlank()) it.remove(Keys.openAiKeyCipher)
        else it[Keys.openAiKeyCipher] = SecretCipher.encrypt(key.trim())
    }

    suspend fun openAiKey(): String? {
        val cipher = context.dataStore.data.first()[Keys.openAiKeyCipher] ?: return null
        return runCatching { SecretCipher.decrypt(cipher) }.getOrNull()
    }
}
