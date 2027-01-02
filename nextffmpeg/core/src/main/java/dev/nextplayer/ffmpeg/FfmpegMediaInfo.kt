package dev.nextplayer.ffmpeg

/** Metadata, streams and chapters reported by FFmpeg for one media source. */
data class FfmpegMediaInfo(
    val formatName: String,
    val formatLongName: String,
    val durationMs: Long,
    val bitRate: Long,
    val sizeBytes: Long,
    val streams: List<MediaStream>,
    val chapters: List<Chapter>,
    val metadata: Map<String, String>,
) {
    val videoStreams: List<VideoStream> get() = streams.filterIsInstance<VideoStream>()
    val audioStreams: List<AudioStream> get() = streams.filterIsInstance<AudioStream>()
    val subtitleStreams: List<SubtitleStream> get() = streams.filterIsInstance<SubtitleStream>()

    /** First video stream, or null for audio-only files. */
    val primaryVideoStream: VideoStream? get() = videoStreams.firstOrNull()

    /** First audio stream, or null when the file has no audio. */
    val primaryAudioStream: AudioStream? get() = audioStreams.firstOrNull()
}

/** Common fields of an FFmpeg stream. [index] is the container stream index. */
sealed interface MediaStream {
    val index: Int
    val codecName: String
    val codecLongName: String
    val profile: String?
    val language: String?
    val title: String?
    val bitRate: Long
    /** Raw FFmpeg `AVDisposition` bit mask. */
    val disposition: Int
    val isDefault: Boolean get() = (disposition and DISPOSITION_DEFAULT) != 0
    val isForced: Boolean get() = (disposition and DISPOSITION_FORCED) != 0
    val isBitmapSubtitle: Boolean get() = false
}

data class VideoStream(
    override val index: Int,
    override val codecName: String,
    override val codecLongName: String,
    override val profile: String?,
    override val language: String?,
    override val title: String?,
    override val bitRate: Long,
    override val disposition: Int,
    val width: Int,
    val height: Int,
    /** Display rotation in degrees clockwise (0, 90, 180 or 270). */
    val rotationDegrees: Int,
    val frameRate: Double,
    val pixelFormat: String?,
) : MediaStream

data class AudioStream(
    override val index: Int,
    override val codecName: String,
    override val codecLongName: String,
    override val profile: String?,
    override val language: String?,
    override val title: String?,
    override val bitRate: Long,
    override val disposition: Int,
    val sampleRate: Int,
    val channels: Int,
    val channelLayout: String?,
    val sampleFormat: String?,
) : MediaStream

data class SubtitleStream(
    override val index: Int,
    override val codecName: String,
    override val codecLongName: String,
    override val profile: String?,
    override val language: String?,
    override val title: String?,
    override val bitRate: Long,
    override val disposition: Int,
    /** True for image subtitles such as PGS, VobSub and DVB. */
    override val isBitmapSubtitle: Boolean,
) : MediaStream

data class Chapter(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val title: String?,
)

private const val DISPOSITION_DEFAULT = 0x0001
private const val DISPOSITION_FORCED = 0x0040
