package dev.nextplayer.ffmpeg

import android.content.Context
import android.os.Handler
import androidx.annotation.Nullable
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.TraceUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Media3 video renderer backed by FFmpeg's software decoders.
 *
 * FFmpeg output is CPU-rendered, so prefer platform decoders when they work
 * (the renderers factory default) and use this renderer as a fallback or when
 * software decoding is requested explicitly.
 */
@UnstableApi
class FfmpegVideoRenderer @JvmOverloads constructor(
    allowedJoiningTimeMs: Long = 0,
    @Nullable eventHandler: Handler? = null,
    @Nullable eventListener: VideoRendererEventListener? = null,
    maxDroppedFramesToNotify: Int = MAX_DROPPED_FRAMES,
    private val threads: Int = 0,
    private val numInputBuffers: Int = DEFAULT_INPUT_BUFFERS,
    private val initialInputBufferSize: Int = DEFAULT_INPUT_BUFFER_SIZE,
    private val numOutputBuffers: Int = DEFAULT_OUTPUT_BUFFERS,
) : DecoderVideoRenderer(allowedJoiningTimeMs, eventHandler, eventListener, maxDroppedFramesToNotify) {

    private var decoder: FfmpegVideoDecoder? = null

    override fun getName(): String = TAG

    override fun supportsFormat(format: Format): Int {
        val mimeType = format.sampleMimeType ?: return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        if (!FfmpegLibrary.isAvailable() || !MimeTypes.isVideo(mimeType)) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        }
        val decoderMimeType = resolveDecoderMimeType(format)
            ?: return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        if (!FfmpegLibrary.supportsFormat(decoderMimeType)) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)
        }
        return RendererCapabilities.create(
            C.FORMAT_HANDLED,
            ADAPTIVE_NOT_SEAMLESS,
            TUNNELING_NOT_SUPPORTED,
        )
    }

    @Nullable
    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): FfmpegVideoDecoder {
        TraceUtil.beginSection("createFfmpegVideoDecoder")
        try {
            val inputSize = if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else initialInputBufferSize
            val threadCount = if (threads > 0) threads else defaultThreadCount()
            val newDecoder = FfmpegVideoDecoder(
                format,
                numInputBuffers,
                numOutputBuffers,
                inputSize,
                threadCount,
                format.rotationDegrees,
            )
            decoder = newDecoder
            return newDecoder
        } finally {
            TraceUtil.endSection()
        }
    }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: android.view.Surface) {
        try {
            val activeDecoder = decoder
                ?: throw FfmpegDecoderException("FFmpeg video decoder is not initialized.")
            activeDecoder.renderToSurface(outputBuffer, surface)
        } finally {
            outputBuffer.release()
        }
    }

    override fun setDecoderOutputMode(outputMode: Int) {
        decoder?.setOutputMode(outputMode)
    }

    override fun onDisabled() {
        super.onDisabled()
        // Release the Surface producer connection on disable, not on every
        // pause, so resuming does not have to set up the Surface again. A
        // disabled renderer must let go of it because the next decoder, for
        // example MediaCodec after a DecoderManager switch, receives the same
        // Surface.
        decoder?.releaseSurface()
    }

    private companion object {
        const val TAG = "FfmpegVideoRenderer"
        const val MAX_DROPPED_FRAMES = 16
        const val DEFAULT_INPUT_BUFFERS = 8
        const val DEFAULT_OUTPUT_BUFFERS = 8
        const val DEFAULT_INPUT_BUFFER_SIZE = 256 * 1024

        /**
         * Frame threads add latency after a seek. Keep the count near the
         * number of fast cores and never above 8.
         */
        @Volatile private var cachedFastCoreCount: Int = 0

        fun defaultThreadCount(): Int {
            val cached = cachedFastCoreCount
            if (cached > 0) return cached.coerceIn(1, 8)
            return fastCoreCount().also { cachedFastCoreCount = it }.coerceIn(1, 8)
        }

        private fun fastCoreCount(): Int {
            val fallback = Runtime.getRuntime().availableProcessors()
            val cpuDirectory = java.io.File("/sys/devices/system/cpu")
            val frequencies = cpuDirectory.listFiles()
                ?.filter { it.name.matches(Regex("cpu[0-9]+")) }
                ?.mapNotNull { cpu ->
                    runCatching {
                        java.io.File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
                    }.getOrNull()
                }
                .orEmpty()
            if (frequencies.isEmpty()) return fallback
            val highest = frequencies.max()
            val fast = frequencies.count { it * 10 >= highest * 8 }
            return if (fast > 0) fast else fallback
        }
    }
}
