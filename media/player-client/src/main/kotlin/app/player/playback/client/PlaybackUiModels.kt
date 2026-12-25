package app.player.playback.client

import androidx.media3.common.C

data class PlayerVideoSize(
    val width: Int,
    val height: Int,
    val pixelWidthHeightRatio: Float = 1f
) {

    val aspectRatio: Float?
        get() = if (width > 0 && height > 0) width * pixelWidthHeightRatio / height else null
}

data class MediaTrackInfo(
    val id: Int,
    val type: Int,
    val label: String?,
    val language: String?,
    val channels: Int?,
    val sampleRate: Int?,
    val sampleMimeType: String?,
    val codecs: String?,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Float? = null,
    val selected: Boolean,
    val supported: Boolean
)

data class MediaTrackGroup(
    val groupId: Int,
    val type: Int,
    val tracks: List<MediaTrackInfo>
)

/** Mirrors Media3 track types; `MediaTrackGroup.type` carries `Tracks.Group.type` unchanged. */
object MediaTrackTypes {
    const val VIDEO = C.TRACK_TYPE_VIDEO
    const val AUDIO = C.TRACK_TYPE_AUDIO
    const val TEXT = C.TRACK_TYPE_TEXT
}

enum class PlaybackErrorKind { ACCESS, DECODER, VIDEO_DECODER, FORMAT }

data class PlaybackError(
    val kind: PlaybackErrorKind,
    val code: Int,
    val message: String?
)

private val VIDEO_CODEC_MARKERS = arrayOf(
    "VideoRenderer", "video/", ".avc", ".hevc", ".vp8", ".vp9", ".av1",
    ".mpeg2", ".mpeg4", ".h263", ".h264", ".h265"
)

private fun isVideoRendererMessage(message: String?, cause: Throwable? = null): Boolean {
    var current: Throwable? = cause
    while (current != null) {
        val m = current.message
        if (m != null && VIDEO_CODEC_MARKERS.any { m.contains(it, ignoreCase = true) }) return true
        current = current.cause
    }
    return message != null &&
        VIDEO_CODEC_MARKERS.any { message.contains(it, ignoreCase = true) }
}

fun playbackErrorOf(e: androidx.media3.common.PlaybackException): PlaybackError {
    val kind = when (e.errorCode) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        androidx.media3.common.PlaybackException.ERROR_CODE_PERMISSION_DENIED,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            PlaybackErrorKind.ACCESS

        androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->

            if (isVideoRendererMessage(e.message, e.cause)) PlaybackErrorKind.VIDEO_DECODER
            else PlaybackErrorKind.DECODER

        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED ->
            PlaybackErrorKind.DECODER

        else -> PlaybackErrorKind.FORMAT
    }
    return PlaybackError(kind, e.errorCode, e.message)
}

interface HoldPlayback {

    suspend fun awaitEnd()

    fun stop()
}

fun subtitleTrackKey(language: String?, label: String?, index: Int = 0): String =
    if (index == 0) "${language.orEmpty()}|${label.orEmpty()}"
    else "${language.orEmpty()}|${label.orEmpty()}|$index"
