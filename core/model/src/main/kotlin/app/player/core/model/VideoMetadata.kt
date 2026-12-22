package app.player.core.model

data class VideoMetadata(
    val filename: String,
    val sizeBytes: Long? = null,
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Float? = null,

    val videoCodec: String? = null,
    val audioLangs: List<String> = emptyList(),

    val embeddedSubLangs: List<String> = emptyList(),

    val hash: String? = null
) {

    companion object {

        const val PROTOCOL_VERSION = 3
    }
}
