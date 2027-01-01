package app.player.core.database

import androidx.room.Dao
import app.player.core.model.FolderCount
import app.player.core.model.MediaPosition
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

data class HistoryEntry(
    @Embedded val media: MediaEntity,
    val lastPlayedAt: Long
)

data class DupHashRow(
    val dupKey: String,
    val contentHash: String
)

data class DupCandidate(
    val key: String,
    val uri: String,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val dupKey: String?,
    val contentHash: String?
)

data class SyncFingerprint(
    val key: String,
    val type: Int,
    val displayName: String,
    val folderPath: String,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val durationMs: Long,
    val searchKey: String,
    val sortKey: String,
    val mime: String?,
    val artist: String?,
    val available: Boolean,
    val contentHash: String?,
    val dupKey: String?
)

data class ContentFingerprint(
    val key: String,
    val folderPath: String,
    val displayName: String,
    val sizeBytes: Long,
    val volume: String
)

data class SafProbeRow(
    val key: String,
    val uri: String,
    val sizeBytes: Long
)

@Dao
interface MediaDao {

    @Upsert
    suspend fun upsertAll(items: List<MediaEntity>)

    @Upsert
    suspend fun upsert(item: MediaEntity)

    @Query(
        "SELECT folderPath AS folderPath, volume AS volume, COUNT(*) AS count FROM media " +
                "WHERE type = :type AND available = 1 " +
                "GROUP BY volume, folderPath ORDER BY folderPath COLLATE NOCASE ASC"
    )
    fun folders(type: Int): Flow<List<FolderCount>>

    // Same grouping as collapseCopies(): one logical item per contentHash (or key when unhashed).
    @Query(
        "SELECT folderPath AS folderPath, volume AS volume, " +
                "COUNT(DISTINCT COALESCE(NULLIF(contentHash, ''), `key`)) AS count FROM media " +
                "WHERE type = :type AND available = 1 " +
                "GROUP BY volume, folderPath ORDER BY folderPath COLLATE NOCASE ASC"
    )
    fun foldersDistinct(type: Int): Flow<List<FolderCount>>

    @Query("SELECT COUNT(*) FROM media WHERE type = :type AND available = 1")
    fun allCount(type: Int): Flow<Int>

    // Global distinct count: the same grouping as collapseCopies() over the whole library.
    @Query(
        "SELECT COUNT(DISTINCT COALESCE(NULLIF(contentHash, ''), `key`)) FROM media " +
                "WHERE type = :type AND available = 1"
    )
    fun allCountDistinct(type: Int): Flow<Int>

    @RawQuery(observedEntities = [MediaEntity::class])
    fun queryRaw(query: SupportSQLiteQuery): Flow<List<MediaEntity>>

    @RawQuery
    suspend fun queryNow(query: SupportSQLiteQuery): List<MediaEntity>

    @Query("SELECT * FROM media WHERE `key` = :key")
    suspend fun byKey(key: String): MediaEntity?

    /**
     * Rename-crash recovery (D-1): finds the row the scanner produced for a file that
     * was renamed on disk before its journal record could record the new key.
     * The same folder/name can exist on another volume or source, so match those too.
     */
    @Query(
        "SELECT * FROM media WHERE folderPath = :folderPath AND displayName = :displayName " +
                "AND source = :source AND volume = :volume AND type = :type LIMIT 1"
    )
    suspend fun byFolderAndDisplayName(
        folderPath: String,
        displayName: String,
        source: Int,
        volume: String,
        type: Int
    ): MediaEntity?

    @Query("SELECT * FROM media WHERE `key` IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<MediaEntity>

    @Query(
        "SELECT `key`, uri, sizeBytes, dateModifiedSec, dupKey, contentHash " +
                "FROM media WHERE available = 1 AND dupKey IS NOT NULL"
    )
    suspend fun dupCandidates(): List<DupCandidate>

    @Query(
        "SELECT `key`, type, displayName, folderPath, sizeBytes, dateModifiedSec, " +
                "durationMs, searchKey, sortKey, mime, artist, available, contentHash, dupKey " +
                "FROM media WHERE source = :source AND volume = :volume"
    )
    suspend fun syncFingerprints(source: Int, volume: String): List<SyncFingerprint>

    @Query(
        "UPDATE media SET available = 0, " +
                "missingAt = CASE WHEN available = 0 AND missingAt > 0 THEN missingAt " +
                "ELSE CAST(strftime('%s','now') AS INTEGER) * 1000 END WHERE `key` IN (:keys)"
    )
    suspend fun markMissingKeys(keys: List<String>)

    @Query("DELETE FROM media WHERE `key` IN (:keys)")
    suspend fun deleteKeys(keys: List<String>)

    @Query(
        "SELECT `key` FROM media WHERE available = 0 AND missingAt > 0 AND missingAt <= :cutoff " +
                "AND NOT EXISTS (SELECT 1 FROM playback_state WHERE playback_state.mediaKey = media.`key`) " +
                "AND NOT EXISTS (SELECT 1 FROM video_prefs WHERE video_prefs.mediaKey = media.`key`)"
    )
    suspend fun staleMissingKeys(cutoff: Long): List<String>

    @Query(
        "DELETE FROM media WHERE `key` IN (:keys) AND available = 0 AND missingAt > 0 " +
                "AND missingAt <= :cutoff " +
                "AND NOT EXISTS (SELECT 1 FROM playback_state WHERE playback_state.mediaKey = media.`key`) " +
                "AND NOT EXISTS (SELECT 1 FROM video_prefs WHERE video_prefs.mediaKey = media.`key`)"
    )
    suspend fun deleteStaleMissingKeysIfStillStale(keys: List<String>, cutoff: Long): Int

    @Query(
        // An empty hash marks a transient read failure and must be retried like NULL.
        "SELECT EXISTS(SELECT 1 FROM media WHERE available = 1 AND dupKey IS NOT NULL " +
                "AND (contentHash IS NULL OR contentHash = '') AND dupKey IN " +
                "(SELECT dupKey FROM media WHERE available = 1 AND dupKey IS NOT NULL " +
                "GROUP BY dupKey HAVING COUNT(*) > 1 " +
                "AND SUM(CASE WHEN contentHash IS NULL OR contentHash = '' THEN 1 ELSE 0 END) > 0))"
    )
    suspend fun hasUnhashedDupCandidates(): Boolean

    @Query("SELECT `key`, folderPath, displayName, sizeBytes, volume FROM media WHERE source = 0 AND available = 1")
    suspend fun mediaStoreFingerprints(): List<ContentFingerprint>

    @Query("UPDATE media SET durationMs = :durationMs, dupKey = :dupKey, contentHash = NULL WHERE `key` = :key AND durationMs <= 0")
    suspend fun updateDurationIfUnknown(key: String, durationMs: Long, dupKey: String?)

    @Query("UPDATE media SET durationMs = -1 WHERE `key` = :key AND durationMs = 0")
    suspend fun markDurationProbeFailed(key: String)

    @Query("SELECT * FROM media WHERE dupKey = :dupKey AND available = 1")
    suspend fun byDupKey(dupKey: String): List<MediaEntity>

    @Query(
        "SELECT dupKey AS dupKey, contentHash AS contentHash FROM media " +
                "WHERE dupKey IN (:dupKeys) AND available = 1 AND contentHash IS NOT NULL AND contentHash != ''"
    )
    suspend fun hashedByDupKeys(dupKeys: List<String>): List<DupHashRow>

    @Query(
        "SELECT `key`, uri, sizeBytes FROM media " +
                // M10: probe ANY unknown-duration row (SAF and unindexed MediaStore
                // alike); API 26-28 MediaStore rows otherwise stay duration=0 forever.
                "WHERE available = 1 AND durationMs = 0 AND sizeBytes > 0 " +
                "ORDER BY dateModifiedSec DESC LIMIT :limit"
    )

    suspend fun safZeroDurationKeys(limit: Int): List<SafProbeRow>

    @Query("DELETE FROM media WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query(
        "UPDATE media SET available = 0, " +
                "missingAt = CASE WHEN available = 0 AND missingAt > 0 THEN missingAt " +
                "ELSE CAST(strftime('%s','now') AS INTEGER) * 1000 END " +
                "WHERE source = :source AND volume = :volume AND type = :type"
    )
    suspend fun markAllMissing(source: Int, volume: String, type: Int)

    @Query("UPDATE media SET available = 1, missingAt = 0 WHERE `key` IN (:keys)")
    suspend fun markAvailable(keys: List<String>)

    @Query("DELETE FROM media WHERE source = 1 AND volume = :tree")
    suspend fun deleteTree(tree: String)

    /** Keys of every media row belonging to a SAF tree; collected BEFORE the rows are deleted. */
    @Query("SELECT `key` FROM media WHERE source = 1 AND volume = :tree")
    suspend fun keysOfTree(tree: String): List<String>

    @Query("SELECT DISTINCT volume FROM media WHERE source = :source")
    suspend fun volumesOf(source: Int): List<String>

    /**
     * Stores a computed hash ONLY if the row still matches the metadata the hash
     * was computed from (file replaced/re-tagged between read and write => 0
     * rows updated, stale hash discarded). Returns the number of updated rows.
     */
    @Query(
        "UPDATE media SET contentHash = :hash WHERE `key` = :key " +
                "AND uri = :uri AND sizeBytes = :sizeBytes AND dateModifiedSec = :dateModifiedSec"
    )
    suspend fun updateHashIfUnchanged(
        key: String,
        uri: String,
        sizeBytes: Long,
        dateModifiedSec: Long,
        hash: String
    ): Int

    @Query(
        "SELECT media.*, playback_state.lastPlayedAt AS lastPlayedAt " +
                "FROM playback_state JOIN media ON media.`key` = playback_state.mediaKey " +
                "WHERE media.available = 1 " +
                "ORDER BY playback_state.lastPlayedAt DESC LIMIT :limit"
    )
    fun historyEntries(limit: Int): Flow<List<HistoryEntry>>
}
@Dao
interface PlaybackStateDao {

    @Query("SELECT * FROM playback_state WHERE mediaKey = :key")
    suspend fun byKey(key: String): PlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(s: PlaybackStateEntity): Long

    @Query("UPDATE playback_state SET playCount = playCount + 1, lastPlayedAt = :at WHERE mediaKey = :key")
    suspend fun incrementPlayCount(key: String, at: Long)

    @Query("UPDATE playback_state SET positionMs = :positionMs, speed = :speed, lastPlayedAt = :at WHERE mediaKey = :key")
    suspend fun updatePosition(key: String, positionMs: Long, speed: Float, at: Long)

    /** Resets speeds of audio tracks (media.type != 1, i.e. not video). */
    @Query("UPDATE playback_state SET speed = 1.0 WHERE mediaKey IN (SELECT `key` FROM media WHERE type != 1)")
    suspend fun resetAudioSpeeds()

    @Query("DELETE FROM playback_state")
    suspend fun clearAll()

    @Query("DELETE FROM playback_state WHERE mediaKey = :key")
    suspend fun deleteByKey(key: String)

    @Query("SELECT * FROM playback_state ORDER BY lastPlayedAt DESC LIMIT :limit")
    suspend fun recentNow(limit: Int): List<PlaybackStateEntity>

    @Query("SELECT mediaKey, positionMs FROM playback_state WHERE mediaKey IN (:keys)")
    fun positionsFor(keys: List<String>): Flow<List<MediaPosition>>

    /** Moves state without letting an older row overwrite a newer target row. */
    @Transaction
    suspend fun rekey(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        val old = byKey(oldKey) ?: return
        val target = byKey(newKey)
        when {
            target == null -> moveKey(oldKey, newKey)
            old.lastPlayedAt > target.lastPlayedAt -> {
                deleteByKey(newKey)
                moveKey(oldKey, newKey)
            }
            else -> deleteByKey(oldKey)
        }
    }

    @Query("UPDATE playback_state SET mediaKey = :newKey WHERE mediaKey = :oldKey")
    suspend fun moveKey(oldKey: String, newKey: String)

    @Query("DELETE FROM playback_state WHERE mediaKey IN (:keys)")
    suspend fun deleteStatesByKeys(keys: List<String>)
}
