package dev.nextplayer.ffmpeg

import androidx.annotation.Nullable
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.LibraryLoader
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import java.util.Locale

/**
 * Reports the native library state and maps Media3 MIME types to FFmpeg decoders.
 *
 * Call [setLibraries] before any other member if the application renames the
 * packaged native library.
 */
@UnstableApi
object FfmpegLibrary {
    private const val TAG = "FfmpegLibrary"

    private val loader: LibraryLoader = object : LibraryLoader("nextffmpeg") {
        override fun loadLibrary(name: String) {
            System.loadLibrary(name)
        }
    }

    @Volatile private var cachedVersion: String? = null
    @Volatile private var paddingSize: Int = C.LENGTH_UNSET
    @Volatile private var cachedDecoders: List<String>? = null
    private val decoderAvailability = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Overrides the native library names loaded by the library. */
    @JvmStatic
    fun setLibraries(vararg libraries: String) {
        loader.setLibraries(*libraries)
    }

    /** Returns whether the native library could be loaded. */
    @JvmStatic
    fun isAvailable(): Boolean = loader.isAvailable()

    /** Returns the FFmpeg build identifier, or null when the library is unavailable. */
    @JvmStatic
    @Nullable
    fun getVersion(): String? {
        if (!isAvailable()) return null
        cachedVersion?.let { return it }
        return FfmpegNative.nativeGetVersion().also { cachedVersion = it }
    }

    /** Returns the input padding FFmpeg requires in bytes. */
    @JvmStatic
    fun getInputBufferPaddingSize(): Int {
        if (!isAvailable()) return C.LENGTH_UNSET
        if (paddingSize == C.LENGTH_UNSET) {
            paddingSize = FfmpegNative.nativeGetInputBufferPaddingSize()
        }
        return paddingSize
    }

    /**
     * Returns the names of every decoder compiled into the loaded pack, sorted.
     * Returns an empty list when no FFmpeg pack is present.
     */
    @JvmStatic
    fun listAvailableDecoders(): List<String> {
        if (!isAvailable()) return emptyList()
        cachedDecoders?.let { return it }
        return synchronized(this) {
            cachedDecoders ?: FfmpegNative.nativeListDecoders().toList().sorted().also { cachedDecoders = it }
        }
    }

    /** Returns whether libass ASS/SSA rendering is available (loaded pack or pack-ass). */
    @JvmStatic
    fun isAssAvailable(): Boolean = FfmpegAss.isAvailable()

    @Volatile private var cachedDemuxers: List<String>? = null

    /**
     * Returns the names of every demuxer compiled into the loaded pack, as
     * `"name\text1,ext2"`, sorted. Returns an empty list when no FFmpeg pack
     * is present. See [supportedExtensions] for the file extensions.
     */
    @JvmStatic
    fun listAvailableDemuxers(): List<String> {
        if (!isAvailable()) return emptyList()
        cachedDemuxers?.let { return it }
        return synchronized(this) {
            cachedDemuxers ?: FfmpegNative.nativeListDemuxers().toList().also { cachedDemuxers = it }
        }
    }

    /**
     * Lower-case file extensions the FFmpeg demuxers of the loaded pack
     * declare, such as `aiff`, `caf`, `wmv`, `tta`. Apps that keep a list of
     * playable extensions can add these to it. Formats without an extension
     * or a header (raw PCM) are not listed.
     */
    @JvmStatic
    fun supportedExtensions(): Set<String> = listAvailableDemuxers().flatMap { it.substringAfter('\t', "").split(',') }
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .toSet()

    /**
     * Returns the FFmpeg decoder name for a Media3 [MimeTypes] value, for an
     * `audio/x-ffmpeg-<decoder>` or `video/x-ffmpeg-<decoder>` type published
     * by [FfmpegExtractor], or null when this library has no mapping for it.
     */
    @JvmStatic
    @Nullable
    fun getCodecName(mimeType: String): String? = when (mimeType) {
        // Audio
        MimeTypes.AUDIO_AAC -> "aac"
        MimeTypes.AUDIO_MPEG -> "mp3"
        // The mp3 decoder rejects Layer I and Layer II; they need their own decoder.
        MimeTypes.AUDIO_MPEG_L1 -> "mp1"
        MimeTypes.AUDIO_MPEG_L2 -> "mp2"
        MimeTypes.AUDIO_AC3 -> "ac3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "eac3"
        MimeTypes.AUDIO_TRUEHD -> "truehd"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "dca"
        MimeTypes.AUDIO_VORBIS -> "vorbis"
        MimeTypes.AUDIO_OPUS -> "opus"
        MimeTypes.AUDIO_AMR_NB -> "amrnb"
        MimeTypes.AUDIO_AMR_WB -> "amrwb"
        MimeTypes.AUDIO_FLAC -> "flac"
        MimeTypes.AUDIO_ALAC -> "alac"
        MimeTypes.AUDIO_MLAW -> "pcm_mulaw"
        MimeTypes.AUDIO_ALAW -> "pcm_alaw"
        MimeTypes.AUDIO_MSGSM -> "gsm"
        "audio/x-ms-wma", "audio/x-ms-wmav2" -> "wmav2"

        // Video. The video decoder uses dav1d for AV1 when it is compiled in.
        MimeTypes.VIDEO_H264 -> "h264"
        MimeTypes.VIDEO_H265 -> "hevc"
        MimeTypes.VIDEO_AV1 -> "av1"
        MimeTypes.VIDEO_VP8 -> "vp8"
        MimeTypes.VIDEO_VP9 -> "vp9"
        MimeTypes.VIDEO_MPEG -> "mpeg1video"
        MimeTypes.VIDEO_MPEG2 -> "mpeg2video"
        MimeTypes.VIDEO_MP4V -> "mpeg4"
        MimeTypes.VIDEO_H263 -> "h263"
        MimeTypes.VIDEO_MJPEG -> "mjpeg"
        "video/x-ms-wmv", "video/x-ms-wmv2" -> "wmv2"
        FfmpegCodecMapping.VIDEO_THEORA -> "theora"

        // Tracks the FFmpeg extractor publishes for codecs without a Media3
        // type name the decoder of this library, for example
        // "audio/x-ffmpeg-tta" or "video/x-ffmpeg-ffv1".
        else -> FfmpegCodecMapping.decoderNameForFfmpegMimeType(mimeType)
    }

    /**
     * Returns whether this library can decode [format]. Handles Dolby Vision
     * profile 7 with an HDR10-compatible base layer, which the video decoder
     * decodes as HEVC.
     */
    @JvmStatic
    fun supportsFormat(format: Format): Boolean {
        val mimeType = resolveDecoderMimeType(format) ?: return false
        return supportsFormat(mimeType)
    }

    /** Returns whether a compiled FFmpeg decoder exists for [mimeType]. */
    @JvmStatic
    fun supportsFormat(mimeType: String): Boolean {
        if (!isAvailable()) return false
        val codec = getCodecName(mimeType) ?: return false
        if (mimeType == MimeTypes.VIDEO_AV1) {
            return hasDecoder(codec) || hasDecoder("libdav1d")
        }
        return hasDecoder(codec)
    }

    private fun hasDecoder(codec: String): Boolean = decoderAvailability.getOrPut(codec) {
        (codec in listAvailableDecoders()).also {
            if (!it) Log.w(TAG, "No FFmpeg decoder for $codec. Check the selected pack or native build configuration.")
        }
    }

    /** Whether the loaded pack contains the FFmpeg demuxer [formatName]. */
    @JvmStatic
    fun supportsDemuxer(formatName: String): Boolean =
        listAvailableDemuxers().any { it.substringBefore('\t') == formatName }
}
