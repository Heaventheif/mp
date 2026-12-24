package app.player.core.android.gates

import android.graphics.Bitmap
import app.player.core.android.TranscodeState
import app.player.core.model.UiMedia
import kotlinx.coroutines.flow.Flow

interface ThumbGate {
    suspend fun load(item: UiMedia, px: Int): Bitmap?

    /** M9: clears transient decode-failure state; no-op for gates without caching. */
    fun resetFailures() {}
}

interface ExternalPlayQueueGate {

    suspend fun folderQueue(
        type: app.player.core.model.MediaType, uri: android.net.Uri, name: String
    ): FolderQueue?
}

data class FolderQueue(
    val items: List<UiMedia>,
    val index: Int,
    val folder: String,
    val volume: String?
)

interface TranscodeEventsGate {
    val state: Flow<TranscodeState>

    /** Marks a terminal state as shown so recreation does not replay it. */
    fun acknowledgeTerminal(state: TranscodeState) {}
}
