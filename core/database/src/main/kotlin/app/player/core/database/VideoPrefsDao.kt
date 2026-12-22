package app.player.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface VideoPrefsDao {

    @Query("SELECT * FROM video_prefs WHERE mediaKey = :key")
    suspend fun byKey(key: String): VideoPrefsEntity?

    @Query("SELECT * FROM video_prefs WHERE mediaKey IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<VideoPrefsEntity>

    @Upsert
    suspend fun upsert(e: VideoPrefsEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(e: VideoPrefsEntity): Long

    /** Moves prefs without letting an older row overwrite a newer target row. */
    @Transaction
    suspend fun rekey(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        val old = byKey(oldKey) ?: return
        val target = byKey(newKey)
        when {
            target == null -> moveKey(oldKey, newKey)
            old.modifiedAt > target.modifiedAt -> {
                deleteByKey(newKey)
                moveKey(oldKey, newKey)
            }
            else -> deleteByKey(oldKey)
        }
    }

    @Query("UPDATE video_prefs SET mediaKey = :newKey WHERE mediaKey = :oldKey")
    suspend fun moveKey(oldKey: String, newKey: String)

    @Query("DELETE FROM video_prefs WHERE mediaKey = :key")
    suspend fun deleteByKey(key: String)

    @Query("UPDATE video_prefs SET extSubUri = :extSubUri WHERE mediaKey = :key AND extSubUri = :expected")
    suspend fun updateExtSubUriIf(key: String, expected: String, extSubUri: String): Int

    @Query(
        "SELECT mediaKey FROM video_prefs " +
                "WHERE modifiedAt <= :cutoff " +
                "AND NOT EXISTS (SELECT 1 FROM media WHERE media.`key` = video_prefs.mediaKey) " +
                "AND NOT EXISTS (SELECT 1 FROM playback_state WHERE playback_state.mediaKey = video_prefs.mediaKey)"
    )
    suspend fun staleOrphanKeys(cutoff: Long): List<String>

    @Query(
        "DELETE FROM video_prefs WHERE mediaKey IN (:keys) AND modifiedAt <= :cutoff " +
                "AND NOT EXISTS (SELECT 1 FROM media WHERE media.`key` = video_prefs.mediaKey) " +
                "AND NOT EXISTS (SELECT 1 FROM playback_state WHERE playback_state.mediaKey = video_prefs.mediaKey)"
    )
    suspend fun deleteKeysIfStillStale(keys: List<String>, cutoff: Long): Int

    @Query("SELECT mediaKey FROM video_prefs WHERE mediaKey IN (:keys)")
    suspend fun existingKeys(keys: List<String>): List<String>

    /** Unconditional row delete; used when a key is known to be gone for good. */
    @Query("DELETE FROM video_prefs WHERE mediaKey IN (:keys)")
    suspend fun deleteKeys(keys: List<String>)
}
