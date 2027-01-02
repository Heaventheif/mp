package io.ffmedia3.audio

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import io.ffmedia3.decoder.DecoderMode
import io.ffmedia3.decoder.DecoderModes

/**
 * Adds FFmpeg audio decoding to a renderers factory. The aggregate module's
 * `FfmpegRenderersFactory` calls it, and so does a project that depends on this module alone:
 *
 * ```
 * val renderersFactory = object : DefaultRenderersFactory(context) {
 *     override fun buildAudioRenderers(
 *         context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
 *         enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
 *         eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
 *     ) {
 *         FfmpegAudioRenderers.build(
 *             context, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
 *         ) { platformRenderers ->
 *             super.buildAudioRenderers(
 *                 context, extensionRendererMode, platformRenderers, enableDecoderFallback,
 *                 audioSink, eventHandler, eventListener, out,
 *             )
 *         }
 *     }
 * }
 * ```
 *
 * One of two things happens. When FFmpeg is in use, a single renderer is added that handles
 * platform codecs and FFmpeg decoders alike, with FFmpeg as one more candidate in Media3's
 * decoder fallback (see [FfmpegAudioRenderer]). Otherwise, which is when [mode] is
 * [DecoderMode.OFF] or the native library of this module is not packaged for the device,
 * [platformRenderers] is invoked to add Media3's own audio renderers, with the selector they
 * are to use.
 */
@UnstableApi
object FfmpegAudioRenderers {

    @JvmStatic
    @JvmOverloads
    fun build(
        context: Context,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        out: ArrayList<Renderer>,
        platformRenderers: (MediaCodecSelector) -> Unit,
        /** See [DecoderMode]. Default: [DecoderMode.AUTO]. */
        mode: DecoderMode = DecoderMode.AUTO,
        /** Modes that may change while the player runs; they take precedence over [mode]. */
        modes: DecoderModes? = null,
        /**
         * The PCM encoding FFmpeg decoders produce: [C.ENCODING_PCM_16BIT] (the default) is what
         * every AudioTrack plays; [C.ENCODING_PCM_FLOAT] keeps the resolution of 24-bit and
         * 32-bit sources. The renderer only claims a format for FFmpeg when the audio sink
         * supports the output on the device.
         */
        pcmEncoding: Int = C.ENCODING_PCM_16BIT,
    ) {
        require(pcmEncoding == C.ENCODING_PCM_16BIT || pcmEncoding == C.ENCODING_PCM_FLOAT) {
            "Unsupported PCM encoding $pcmEncoding"
        }
        // `null` when the mode is OFF (and no runtime modes are given: they take precedence over
        // `mode`, so with them the adapter exists whatever `mode` says) or the native library
        // did not load.
        val adapterFactory =
            if (mode == DecoderMode.OFF && modes == null) null else FfmpegCodecAdapterFactory.maybeCreate(context, pcmEncoding)
        if (adapterFactory != null) {
            out.add(
                FfmpegAudioRenderer(
                    context,
                    adapterFactory,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink,
                    mode,
                    modes,
                ),
            )
        } else {
            platformRenderers(mediaCodecSelector)
        }
    }
}
