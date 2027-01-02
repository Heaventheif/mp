package io.ffmedia3.video

import androidx.media3.common.util.UnstableApi
import io.ffmedia3.common.NativeLibraryLoader
import io.ffmedia3.video.internal.VideoNative

/**
 * Entry point for the native library of FFmpeg's video decoding: `ffmedia3_video`.
 *
 * The library is loaded lazily, once. A project ships it only when it depends on this module;
 * when it is missing (or not packaged for the device's ABI), [isAvailable] is `false` and the
 * feature reports nothing as supported, so the player keeps working without it.
 */
@UnstableApi
object FfmpegVideo {
    private const val LIBRARY = "ffmedia3_video"

    /** Whether the native library loaded successfully. */
    @JvmStatic
    val isAvailable: Boolean
        get() = native() != null

    /** The FFmpeg version this library was built against, e.g. "9.0.3", or `"unknown"`. */
    @JvmStatic
    val ffmpegVersion: String by lazy {
        native()?.ffmpegVersion() ?: "unknown"
    }

    /** A multi-line description of the FFmpeg build in this library (version, licence and configuration). */
    @JvmStatic
    val buildInfo: String by lazy {
        native()?.buildInfo()
            ?: "FFMedia3 video decoding native library not loaded: ${NativeLibraryLoader.failureOf(LIBRARY)?.message}"
    }

    /**
     * Returns the name of the FFmpeg video decoder that handles [mimeType] (`libdav1d` for AV1
     * when this build has it), or `null` when this build has none.
     */
    @JvmStatic
    fun videoDecoderName(mimeType: String): String? = native()?.videoDecoderName(mimeType)

    @JvmStatic
    fun isVideoDecoderAvailable(mimeType: String): Boolean = videoDecoderName(mimeType) != null

    /** Names of the video decoders compiled into this library. */
    @JvmStatic
    val availableVideoDecoders: List<String> by lazy {
        native()?.availableVideoDecoders()?.toList() ?: emptyList()
    }

    internal fun native(): VideoNative? = NativeLibraryLoader.load(LIBRARY) { VideoNative() }
}
