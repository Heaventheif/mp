package app.player.domain

import app.player.core.model.MediaPosition
import app.player.core.model.UiHistoryEntry
import kotlinx.coroutines.flow.Flow

interface PlaybackHistoryRepository {

    fun historyFlowUi(limit: Int = 200): Flow<List<UiHistoryEntry>>

    fun positionsFlow(keys: List<String>): Flow<List<MediaPosition>>

    suspend fun recentMediaKeys(limit: Int = 200): List<String>

    suspend fun clearAll()
}
