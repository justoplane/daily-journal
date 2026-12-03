package io.github.justoplane.dailyjournal.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryDao {
    @Insert
    suspend fun insert(entry: Entry)

    @Update
    suspend fun update(entry: Entry)

    @Query("DELETE FROM entries WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM entries WHERE id = :id")
    suspend fun get(id: String): Entry?

    @Query("SELECT * FROM entries WHERE state = 'RECORDING'")
    suspend fun inRecordingState(): List<Entry>

    /** Entries the pipeline still has to finish, oldest first. */
    @Query("SELECT * FROM entries WHERE state NOT IN ('RECORDING', 'APPENDED') ORDER BY recordedAt ASC")
    suspend fun pending(): List<Entry>

    @Query("SELECT COUNT(*) FROM entries WHERE recordedAt >= :since")
    suspend fun countRecordedSince(since: Long): Int

    /** Entries on the same local date that were recorded before [recordedAt]. */
    @Query("SELECT COUNT(*) FROM entries WHERE localDate = :date AND recordedAt < :recordedAt")
    suspend fun countEarlierOnDate(date: String, recordedAt: Long): Int

    /** Entries recorded in the same minute and before this one (for _2, _3 file suffixes). */
    @Query(
        "SELECT COUNT(*) FROM entries WHERE recordedAt >= :minuteStart AND recordedAt < :minuteStart + 60000 " +
            "AND (recordedAt < :recordedAt OR (recordedAt = :recordedAt AND id < :id))"
    )
    suspend fun countEarlierInMinute(minuteStart: Long, recordedAt: Long, id: String): Int

    @Query("UPDATE entries SET skipped = 0, attempts = 0 WHERE state != 'APPENDED'")
    suspend fun clearSkipped()

    @Query("SELECT COUNT(*) FROM entries WHERE state NOT IN ('RECORDING', 'APPENDED')")
    fun observePendingCount(): Flow<Int>

    @Query(
        "SELECT * FROM entries WHERE state != 'APPENDED' AND lastError IS NOT NULL " +
            "ORDER BY recordedAt DESC LIMIT 1"
    )
    fun observeLatestError(): Flow<Entry?>

    @Query("SELECT * FROM entries ORDER BY recordedAt DESC LIMIT 1")
    fun observeLatest(): Flow<Entry?>

    @Query("SELECT * FROM entries ORDER BY recordedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<Entry>>
}
