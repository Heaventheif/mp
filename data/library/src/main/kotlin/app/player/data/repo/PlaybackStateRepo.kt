package app.player.data.repo

import app.player.core.database.HistoryEntry
import app.player.core.database.MediaDao
import app.player.core.database.PlaybackStateDao
import app.player.core.database.PlaybackStateEntity
import app.player.core.model.MediaPosition
import app.player.core.model.SavedPlaybackPosition
import app.player.core.model.UiHistoryEntry
import app.player.domain.PlaybackHistoryRepository
import app.player.domain.PlaybackStateRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class PlaybackStateRepo(
    private val dao: PlaybackStateDao,
    private val mediaDao: MediaDao
) : PlaybackStateRepository, PlaybackHistoryRepository {

    override suspend fun get(key: String): SavedPlaybackPosition? =
        dao.byKey(key)?.let { SavedPlaybackPosition(it.positionMs, it.speed) }

    override suspend fun saved(key: String): SavedPlaybackPosition? = get(key)

    override suspend fun save(key: String, positionMs: Long, speed: Float) {
        val now = System.currentTimeMillis()
        val inserted = dao.insertIfAbsent(
            PlaybackStateEntity(
                mediaKey = key,
                positionMs = positionMs,
                speed = speed,
                lastPlayedAt = now,
                playCount = if (positionMs > 5_000) 1 else 0
            )
        )
        if (inserted == -1L) dao.updatePosition(key, positionMs, speed, now)
    }

    override suspend fun bumpPlayCount(key: String) {
        val now = System.currentTimeMillis()
        val inserted = dao.insertIfAbsent(
            PlaybackStateEntity(
                mediaKey = key,
                positionMs = 0L,
                speed = 1f,
                lastPlayedAt = now,
                playCount = 1
            )
        )
        if (inserted == -1L) dao.incrementPlayCount(key, now)
    }

    override suspend fun delete(key: String) = dao.deleteByKey(key)

    override suspend fun clearAll() = dao.clearAll()

    override suspend fun recentMediaKeys(limit: Int): List<String> =
        dao.recentNow(limit).map { it.mediaKey }

    override fun positionsFlow(keys: List<String>): Flow<List<MediaPosition>> =
        if (keys.isEmpty()) flowOf(emptyList())
        else combine(keys.chunked(500).map { dao.positionsFor(it) }) { rows ->
            rows.toList().flatten()
        }

    override fun historyFlowUi(limit: Int): Flow<List<UiHistoryEntry>> =
        mediaDao.historyEntries(limit).map { list -> list.map { it.toUiHistoryEntry() } }
}

fun HistoryEntry.toUiHistoryEntry(): UiHistoryEntry =
    UiHistoryEntry(media = media.toUiMedia(), lastPlayedAt = lastPlayedAt)
