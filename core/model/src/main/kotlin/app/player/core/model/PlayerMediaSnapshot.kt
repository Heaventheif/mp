package app.player.core.model

data class PlayerMediaSnapshot(
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Float? = null,
    val videoMimeType: String? = null,
    val audioLangs: List<String> = emptyList(),
    val embeddedSubLangs: List<String> = emptyList()
)
