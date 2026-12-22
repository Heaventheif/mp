package app.player.core.model

data class UiMedia(
    val key: String,
    val type: MediaType,
    val uri: String,
    val displayName: String,
    val artist: String? = null,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val mime: String? = null,
    val volume: String,

    val source: MediaSource,
    val folderPath: String = ""
)

data class UiHistoryEntry(
    val media: UiMedia,
    val lastPlayedAt: Long
)
