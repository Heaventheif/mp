package app.player.core.model

data class FolderCount(
    val folderPath: String,
    val volume: String,
    val count: Int
)

data class MediaPosition(val mediaKey: String, val positionMs: Long)
