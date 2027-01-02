package dev.nextplayer.ffmpeg

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Drop-in [DefaultRenderersFactory] that adds FFmpeg audio, video and ASS
 * renderers.
 *
 * With the default mode (`ON`) platform decoders keep priority and FFmpeg is
 * used when no platform decoder handles a track. Call [setPreferFfmpeg] with
 * `true` to try FFmpeg first, or the inherited
 * `setExtensionRendererMode(EXTENSION_RENDERER_MODE_OFF)` to disable additions.
 *
 * To switch between hardware, software and FFmpeg decoders at runtime, set a
 * [DecoderManager] with [setDecoderManager] and attach the manager to the
 * player after it is built.
 *
 * The class is open: an app that customises Media3's renderers (its own audio
 * sink, a subtitle delay around the text renderers) subclasses this factory
 * instead of [DefaultRenderersFactory] and keeps the FFmpeg renderers.
 *
 * ```kotlin
 * val player = ExoPlayer.Builder(context, FfmpegRenderersFactory(context)).build()
 * ```
 */
@UnstableApi
open class FfmpegRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    private var ffmpegAudioEnabled = true
    private var ffmpegVideoEnabled = true
    private var decoderManager: DecoderManager? = null

    // ASS renderers built by buildTextRenderers for the player being created.
    // A subclass may wrap the text renderers it returns (a subtitle delay), so
    // they are collected here instead of being looked up in the finished list.
    private val assRenderers = ArrayList<FfmpegAssRenderer>()

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
    }

    /** Enables FFmpeg audio decoding. Enabled by default. */
    fun setFfmpegAudioEnabled(enabled: Boolean): FfmpegRenderersFactory = apply {
        ffmpegAudioEnabled = enabled
    }

    /** Enables FFmpeg video decoding. Enabled by default. */
    fun setFfmpegVideoEnabled(enabled: Boolean): FfmpegRenderersFactory = apply {
        ffmpegVideoEnabled = enabled
    }

    /**
     * When [prefer] is true, FFmpeg renderers are tried before platform
     * renderers. When false, platform renderers are tried first and FFmpeg is
     * the fallback.
     *
     * This has no effect while a [DecoderManager] is set. [DecoderMode.AUTO]
     * must try hardware decoders first, so the manager keeps platform
     * renderers ahead of FFmpeg and selects the FFmpeg renderer itself.
     */
    fun setPreferFfmpeg(prefer: Boolean): FfmpegRenderersFactory = apply {
        setExtensionRendererMode(if (prefer) EXTENSION_RENDERER_MODE_PREFER else EXTENSION_RENDERER_MODE_ON)
    }

    /**
     * Attaches a [DecoderManager] for runtime decoder switching and enables
     * MediaCodec fallback.
     *
     * With a manager, platform renderers stay ahead of FFmpeg renderers even
     * after [setPreferFfmpeg] or `setExtensionRendererMode(PREFER)`, so
     * [DecoderMode.AUTO] prefers hardware decoding. `EXTENSION_RENDERER_MODE_OFF`
     * is still honoured: no FFmpeg renderer is built and [DecoderMode.FFMPEG]
     * is rejected by the manager.
     */
    fun setDecoderManager(decoderManager: DecoderManager): FfmpegRenderersFactory = apply {
        this.decoderManager = decoderManager
        setEnableDecoderFallback(true)
    }

    /**
     * The extension renderer mode that places this factory's own renderers.
     * With a [DecoderManager], `PREFER` would make [DecoderMode.AUTO] pick
     * FFmpeg before hardware decoders, so the mode becomes `ON`.
     */
    private fun extensionRendererModeForPlacement(requested: Int): Int =
        if (decoderManager != null && requested != EXTENSION_RENDERER_MODE_OFF) EXTENSION_RENDERER_MODE_ON else requested

    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput,
    ): Array<Renderer> {
        assRenderers.clear()
        val renderers = super.createRenderers(
            eventHandler,
            videoRendererEventListener,
            audioRendererEventListener,
            textRendererOutput,
            metadataRendererOutput,
        )
        val textRenderers = assRenderers.toList()
        val delegates = if (textRenderers.isEmpty()) {
            renderers
        } else {
            renderers.map { renderer ->
                if (renderer.trackType == C.TRACK_TYPE_VIDEO) {
                    VideoSizeForwardingRenderer(renderer, textRenderers)
                } else {
                    renderer
                }
            }.toTypedArray()
        }
        return decoderManager?.controller?.wrapRenderers(renderers, delegates) ?: delegates
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
        if (!FfmpegAss.isAvailable()) return
        // Add first so ASS sidecar scripts go here. Other text formats are
        // reported unsupported and fall through to Media3's TextRenderer.
        out.add(0, FfmpegAssRenderer(output, outputLooper).also { assRenderers += it })
        Log.i(TAG, "Loaded FfmpegAssRenderer.")
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val manager = decoderManager
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            if (manager != null) DecoderMediaCodecSelector(manager.controller, mediaCodecSelector) else mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val placement = extensionRendererModeForPlacement(extensionRendererMode)
        if (placement == EXTENSION_RENDERER_MODE_OFF || !ffmpegAudioEnabled) return
        try {
            val index = if (placement == EXTENSION_RENDERER_MODE_PREFER) {
                out.indexOfFirst { it is MediaCodecAudioRenderer }
            } else {
                out.size
            }
            out.add(index.coerceAtLeast(0), FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            Log.i(TAG, "Loaded FfmpegAudioRenderer.")
        } catch (e: RuntimeException) {
            throw RuntimeException("Error instantiating the FFmpeg audio renderer", e)
        }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val manager = decoderManager
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            if (manager != null) DecoderMediaCodecSelector(manager.controller, mediaCodecSelector) else mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        val placement = extensionRendererModeForPlacement(extensionRendererMode)
        if (placement == EXTENSION_RENDERER_MODE_OFF || !ffmpegVideoEnabled) return
        try {
            val index = if (placement == EXTENSION_RENDERER_MODE_PREFER) {
                out.indexOfFirst { it is MediaCodecVideoRenderer }
            } else {
                out.size
            }
            out.add(
                index.coerceAtLeast(0),
                FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener),
            )
            Log.i(TAG, "Loaded FfmpegVideoRenderer.")
        } catch (e: RuntimeException) {
            throw RuntimeException("Error instantiating the FFmpeg video renderer", e)
        }
    }

    /**
     * Forwards the real video output size to the ASS renderer so libass uses
     * the correct storage size and pixel aspect for the current video.
     */
    private class VideoSizeForwardingRenderer(
        delegate: Renderer,
        private val textRenderers: List<FfmpegAssRenderer>,
    ) : ForwardingRenderer(delegate) {
        override fun handleMessage(messageType: Int, message: Any?) {
            super.handleMessage(messageType, message)
            if (messageType == Renderer.MSG_SET_VIDEO_OUTPUT_RESOLUTION && message is Size) {
                for (renderer in textRenderers) {
                    renderer.handleMessage(messageType, message)
                }
            }
        }
    }

    private companion object {
        const val TAG = "FfmpegRenderersFactory"
    }
}
