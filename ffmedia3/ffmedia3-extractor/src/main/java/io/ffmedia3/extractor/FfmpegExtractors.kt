package io.ffmedia3.extractor

import androidx.media3.common.util.UnstableApi
import io.ffmedia3.common.NativeLibraryLoader
import io.ffmedia3.extractor.internal.ExtractorNative
/**
 * Entry point for the native library of FFmpeg's containers (demuxers and parsers): `ffmedia3_extractor`.
 *
 * The library is loaded lazily, once. A project ships it only when it depends on this module;
 * when it is missing (or not packaged for the device's ABI), [isAvailable] is `false` and the
 * feature reports nothing as supported, so the player keeps working without it.
 */
@UnstableApi
object FfmpegExtractors {
    private const val LIBRARY = "ffmedia3_extractor"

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
            ?: "FFMedia3 containers (demuxers and parsers) native library not loaded: ${NativeLibraryLoader.failureOf(LIBRARY)?.message}"
    }

    /** Names of all container demuxers compiled into this library, as `configure --list-demuxers` prints them. */
    @JvmStatic
    val availableDemuxers: List<String> by lazy {
        native()?.availableDemuxers()?.toList() ?: emptyList()
    }

    /** Names of the subtitle decoders compiled into this library (`dvdsub`, `xsub`). */
    @JvmStatic
    val availableSubtitleDecoders: List<String> by lazy {
        native()?.availableSubtitleDecoders()?.toList() ?: emptyList()
    }

    internal fun native(): ExtractorNative? = NativeLibraryLoader.load(LIBRARY) { ExtractorNative() }
}
