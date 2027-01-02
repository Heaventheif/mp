package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/**
 * Maps FFmpeg codec names to the Media3 MIME types the [FfmpegExtractor]
 * publishes, and back to the FFmpeg decoder that plays them.
 *
 * A codec with a Media3 MIME type can go to a platform decoder as well as to
 * FFmpeg. Every other codec is published as `audio/x-ffmpeg-<decoder>` or
 * `video/x-ffmpeg-<decoder>`: [FfmpegLibrary.getCodecName] strips the prefix
 * and returns the decoder name, so such a track plays through FFmpeg when the
 * loaded pack contains that decoder, and is reported unsupported otherwise.
 */
@UnstableApi
internal object FfmpegCodecMapping {

    private const val AUDIO_FFMPEG_PREFIX = "audio/x-ffmpeg-"
    private const val VIDEO_FFMPEG_PREFIX = "video/x-ffmpeg-"

    /** Theora has no Media3 constant; this is the type registered with IANA. */
    const val VIDEO_THEORA = "video/theora"
    const val VIDEO_WMV = "video/x-ms-wmv"
    const val AUDIO_WMA = "audio/x-ms-wma"

    fun isFfmpegMimeType(mimeType: String?): Boolean =
        mimeType != null && (mimeType.startsWith(AUDIO_FFMPEG_PREFIX) || mimeType.startsWith(VIDEO_FFMPEG_PREFIX))

    /** The decoder named by an `x-ffmpeg-` MIME type, or null for any other type. */
    fun decoderNameForFfmpegMimeType(mimeType: String?): String? {
        var prefix = AUDIO_FFMPEG_PREFIX
        if (mimeType?.startsWith(VIDEO_FFMPEG_PREFIX) == true) prefix = VIDEO_FFMPEG_PREFIX
        if (mimeType == null || !mimeType.startsWith(prefix)) return null
        return mimeType.substring(prefix.length).takeIf { it.isNotEmpty() }
    }

    /** Media3 MIME type for an FFmpeg video codec name, or null to skip the stream. */
    fun videoMimeType(codecName: String): String? = when (codecName) {
        "h264" -> MimeTypes.VIDEO_H264
        "hevc" -> MimeTypes.VIDEO_H265
        "mpeg1video" -> MimeTypes.VIDEO_MPEG
        "mpeg2video" -> MimeTypes.VIDEO_MPEG2
        "mpeg4" -> MimeTypes.VIDEO_MP4V
        "vp8" -> MimeTypes.VIDEO_VP8
        "vp9" -> MimeTypes.VIDEO_VP9
        "av1" -> MimeTypes.VIDEO_AV1
        "h263" -> MimeTypes.VIDEO_H263
        "mjpeg" -> MimeTypes.VIDEO_MJPEG
        "flv1" -> MimeTypes.VIDEO_FLV
        "theora" -> VIDEO_THEORA
        "wmv1", "wmv2", "wmv3" -> VIDEO_WMV
        "vc1" -> MimeTypes.VIDEO_VC1
        "ffv1" -> VIDEO_FFMPEG_PREFIX + codecName
        // Still images (album art, picture containers) are not video tracks.
        "mjpeg_b", "apng", "png", "bmp", "tiff", "gif", "webp", "jpegls", "jpeg2000", "jpegxl" -> null
        else -> VIDEO_FFMPEG_PREFIX + codecName
    }

    /** Media3 MIME type for an FFmpeg audio codec name. */
    fun audioMimeType(codecName: String): String = when (codecName) {
        "aac" -> MimeTypes.AUDIO_AAC
        "mp3" -> MimeTypes.AUDIO_MPEG
        "mp1" -> MimeTypes.AUDIO_MPEG_L1
        "mp2" -> MimeTypes.AUDIO_MPEG_L2
        "ac3" -> MimeTypes.AUDIO_AC3
        "eac3" -> MimeTypes.AUDIO_E_AC3
        "truehd" -> MimeTypes.AUDIO_TRUEHD
        "dca" -> MimeTypes.AUDIO_DTS
        "vorbis" -> MimeTypes.AUDIO_VORBIS
        "opus" -> MimeTypes.AUDIO_OPUS
        "flac" -> MimeTypes.AUDIO_FLAC
        "alac" -> MimeTypes.AUDIO_ALAC
        "amrnb" -> MimeTypes.AUDIO_AMR_NB
        "amrwb" -> MimeTypes.AUDIO_AMR_WB
        "pcm_mulaw" -> MimeTypes.AUDIO_MLAW
        "pcm_alaw" -> MimeTypes.AUDIO_ALAW
        "gsm" -> MimeTypes.AUDIO_MSGSM
        "wmav2" -> AUDIO_WMA
        else -> when (pcmEncoding(codecName)) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_8BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT ->
                MimeTypes.AUDIO_RAW
            else -> AUDIO_FFMPEG_PREFIX + codecName
        }
    }

    /**
     * Media3 PCM encoding for little-endian linear PCM codecs that Android's
     * `audio/raw` decoders play, or [C.ENCODING_INVALID] for every other codec.
     * Big-endian and unsigned PCM go through FFmpeg instead (see [audioMimeType]).
     */
    fun pcmEncoding(codecName: String): Int = when (codecName) {
        "pcm_s16le" -> C.ENCODING_PCM_16BIT
        "pcm_u8" -> C.ENCODING_PCM_8BIT
        "pcm_s24le" -> C.ENCODING_PCM_24BIT
        "pcm_s32le" -> C.ENCODING_PCM_32BIT
        "pcm_f32le" -> C.ENCODING_PCM_FLOAT
        else -> C.ENCODING_INVALID
    }

    /**
     * Media3 MIME type for a text or bitmap subtitle codec whose packets
     * Media3's own parsers consume unchanged, or null to skip the stream.
     */
    fun subtitleMimeType(codecName: String): String? = when (codecName) {
        "subrip" -> MimeTypes.APPLICATION_SUBRIP
        "webvtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "mov_text" -> MimeTypes.APPLICATION_TX3G
        "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS
        else -> null
    }

    /** True when the stream is a subtitle codec that [subtitleMimeType] publishes. */
    fun isSubtitleCodec(codecName: String): Boolean = subtitleMimeType(codecName) != null

    /**
     * DTS-HD streams use the `audio/vnd.dts.hd` type, which selects the
     * HD-capable path of a platform decoder; the FFmpeg decoder is the same.
     */
    fun refineDtsMimeType(mimeType: String, profile: Int): String {
        if (mimeType != MimeTypes.AUDIO_DTS) return mimeType
        return when (profile) {
            FF_PROFILE_DTS_HD_HRA, FF_PROFILE_DTS_HD_MA, FF_PROFILE_DTS_EXPRESS -> MimeTypes.AUDIO_DTS_HD
            else -> mimeType
        }
    }

    // AVCodecProfile values of libavcodec (dca.h). Kept here so the Kotlin
    // side does not need the native headers.
    private const val FF_PROFILE_DTS_HD_HRA = 20
    private const val FF_PROFILE_DTS_HD_MA = 30
    private const val FF_PROFILE_DTS_EXPRESS = 70
}
