package io.ffmedia3.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import io.ffmedia3.audio.internal.AudioNative
import java.io.IOException

/**
 * A [MediaCodecAdapter.Factory] that instantiates [FfmpegMediaCodecAdapter] for FFMedia3's
 * synthetic codecs and delegates every real platform codec to Media3's default factory.
 */
@UnstableApi
class FfmpegCodecAdapterFactory private constructor(
    context: Context,
    private val native: AudioNative,
    private val delegate: MediaCodecAdapter.Factory,
    /** The PCM encoding FFmpeg decoders produce; see [FfmpegAudioRenderers.build]. */
    pcmEncoding: Int,
) : MediaCodecAdapter.Factory {

    init {
        requireSupportedPcmEncoding(pcmEncoding)
    }

    /** [C.ENCODING_PCM_16BIT] or [C.ENCODING_PCM_FLOAT]; the encoding the adapters decode to. */
    @Volatile
    var pcmEncoding: Int = pcmEncoding
        set(value) {
            requireSupportedPcmEncoding(value)
            field = value
        }

    constructor(context: Context) : this(
        context.applicationContext,
        requireNotNull(FfmpegAudio.native()) { "FFmpeg native library is not available" },
        MediaCodecAdapter.Factory.getDefault(context),
        C.ENCODING_PCM_16BIT,
    )

    @Throws(IOException::class)
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val codecInfo: MediaCodecInfo = configuration.codecInfo
        return if (FfmpegCodecInfo.isFfmpegCodec(codecInfo)) {
            FfmpegMediaCodecAdapter.create(native, configuration, pcmEncoding)
        } else {
            delegate.createAdapter(configuration)
        }
    }

    @OptIn(UnstableApi::class)
    internal companion object {
        /** Returns a factory, or `null` when the native library is unavailable. */
        fun maybeCreate(context: Context, pcmEncoding: Int = C.ENCODING_PCM_16BIT): FfmpegCodecAdapterFactory? {
            val native = FfmpegAudio.native() ?: return null
            return FfmpegCodecAdapterFactory(
                context.applicationContext, native, MediaCodecAdapter.Factory.getDefault(context), pcmEncoding,
            )
        }
    }

    private fun requireSupportedPcmEncoding(value: Int) {
        require(value == C.ENCODING_PCM_16BIT || value == C.ENCODING_PCM_FLOAT) { "Unsupported PCM encoding $value" }
    }
}
