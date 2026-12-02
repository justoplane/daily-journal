package io.github.justoplane.dailyjournal.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

enum class EntryState {
    RECORDING,
    RECORDED,
    AUDIO_UPLOADED,
    TRANSCRIBED,
    FORMATTED,
    APPENDED,
}

/** One row per recording. The id is used for idempotency in Drive. */
@Entity(tableName = "entries", indices = [Index("localDate"), Index("state")])
data class Entry(
    @PrimaryKey val id: String,
    /** Epoch millis when recording started. */
    val recordedAt: Long,
    /** Zone the recording was made in; the date heading and file names use it. */
    val zoneId: String,
    /** yyyy-MM-dd in [zoneId]; used for "today's entry recorded" and same-day headings. */
    val localDate: String,
    val durationMs: Long = 0,
    /** Local ADTS (.aac) file. */
    val audioPath: String,
    val state: EntryState,
    val driveAudioFileId: String? = null,
    val driveAudioLink: String? = null,
    val rawTranscript: String? = null,
    val formattedJson: String? = null,
    val attempts: Int = 0,
    val lastError: String? = null,
    /** True if the recording was cut short by a crash or the process dying. */
    val recovered: Boolean = false,
    /** Set when the entry hit [io.github.justoplane.dailyjournal.Config.MAX_ENTRY_ATTEMPTS]
     *  entry-specific failures and is skipped until "Retry now". */
    val skipped: Boolean = false,
    /** Epoch millis when the entry was added to journal.md. */
    val appendedAt: Long? = null,
) {
    val zone: ZoneId get() = ZoneId.of(zoneId)
    val recordedTime: ZonedDateTime get() = Instant.ofEpochMilli(recordedAt).atZone(zone)
    val date: LocalDate get() = LocalDate.parse(localDate)
}
