package io.ffmedia3.audio

import androidx.media3.common.util.UnstableApi
import io.ffmedia3.common.NativeLibraryLoader
import io.ffmedia3.audio.internal.AudioNative

/**
 * Entry point for the native library of FFmpeg's audio decoding: `ffmedia3_audio`.
 *
 * The library is loaded lazily, once. A project ships it only when it depends on this module;
 * when it is missing (or not packaged for the device's ABI), [isAvailable] is `false` and the
 * feature reports nothing as supported, so the player keeps working without it.
 */
@UnstableApi
object FfmpegAudio {
    private const val LIBRARY = "ffmedia3_audio"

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
            ?: "FFMedia3 audio decoding native library not loaded: ${NativeLibraryLoader.failureOf(LIBRARY)?.message}"
    }

    /** Returns the name of the FFmpeg audio decoder that handles [mimeType], or `null` when this build has none. */
    @JvmStatic
    fun audioDecoderName(mimeType: String): String? = native()?.audioDecoderName(mimeType)

    @JvmStatic
    fun isAudioDecoderAvailable(mimeType: String): Boolean = audioDecoderName(mimeType) != null

    /** Names of the audio decoders compiled into this library. */
    @JvmStatic
    val availableAudioDecoders: List<String> by lazy {
        native()?.availableAudioDecoders()?.toList() ?: emptyList()
    }

    internal fun native(): AudioNative? = NativeLibraryLoader.load(LIBRARY) { AudioNative() }
}
