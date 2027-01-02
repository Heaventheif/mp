package io.ffmedia3.video

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.ffmedia3.decoder.DecoderMode
import io.ffmedia3.decoder.DecoderModes

/**
 * Adds FFmpeg video decoding to a renderers factory. The aggregate module's
 * `FfmpegRenderersFactory` calls it, and so does a project that depends on this module alone:
 *
 * ```
 * val renderersFactory = object : DefaultRenderersFactory(context) {
 *     override fun buildVideoRenderers(
 *         context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
 *         enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
 *         allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
 *     ) {
 *         FfmpegVideoRenderers.build(
 *             context, mediaCodecSelector, eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
 *         ) { platformRenderers ->
 *             super.buildVideoRenderers(
 *                 context, extensionRendererMode, platformRenderers, enableDecoderFallback,
 *                 eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
 *             )
 *         }
 *     }
 * }
 * ```
 *
 * [platformRenderers] adds Media3's own video renderers, with the selector they are to use. The
 * software renderer is placed before or after them according to [mode] and [modes]; see
 * [addInOrder]. When FFmpeg is not to be used ([DecoderMode.OFF], or the native library of this
 * module is not packaged for the device), only the platform renderers are added.
 */
@UnstableApi
object FfmpegVideoRenderers {

    @JvmStatic
    @JvmOverloads
    fun build(
        context: Context,
        mediaCodecSelector: MediaCodecSelector,
        eventHandler: Handler?,
        eventListener: VideoRendererEventListener?,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
        platformRenderers: (MediaCodecSelector) -> Unit,
        /** See [DecoderMode]. Default: [DecoderMode.AUTO]. */
        mode: DecoderMode = DecoderMode.AUTO,
        /** Modes that may change while the player runs; they take precedence over [mode]. */
        modes: DecoderModes? = null,
    ) {
        // With [modes] the mode can change while playing, and they take precedence over [mode]:
        // the renderer then exists whatever `mode` says (OFF included), or a later
        // PREFER_FFMPEG would find no FFmpeg renderer while the platform decoders stand aside.
        val ffmpegRenderer: FfmpegVideoRenderer? =
            if ((mode == DecoderMode.OFF && modes == null) || !FfmpegVideo.isAvailable) {
                null
            } else {
                // The dropped-frame notification threshold is the renderer's default.
                FfmpegVideoRenderer(context, allowedVideoJoiningTimeMs, eventHandler, eventListener, mode = mode, modes = modes)
            }
        addInOrder(mediaCodecSelector, mode, modes, ffmpegRenderer, out, platformRenderers)
    }

    /**
     * The order that decides which renderer plays a format, since a player consults its renderers
     * in order and the first that supports a format takes it:
     *
     * * [DecoderMode.PREFER_FFMPEG], fixed: software decoding comes first, and takes every format
     *   it can decode.
     * * [DecoderMode.AUTO], fixed: the software renderer comes last. It only claims formats no
     *   platform decoder fully supports, so the hardware renderers keep the others.
     * * With [modes] (whatever [mode] says): the software renderer comes last and the platform
     *   renderers get a selector that answers "no decoder" whenever the current mode says FFmpeg
     *   should take the format ([DecoderModeMediaCodecSelector]); they then report it
     *   unsupported and the software renderer, asked next, takes it.
     */
    internal fun <T> addInOrder(
        mediaCodecSelector: MediaCodecSelector,
        mode: DecoderMode,
        modes: DecoderModes?,
        ffmpegRenderer: T?,
        out: ArrayList<T>,
        platformRenderers: (MediaCodecSelector) -> Unit,
    ) {
        if (ffmpegRenderer != null && mode == DecoderMode.PREFER_FFMPEG && modes == null) {
            out.add(ffmpegRenderer)
        }
        // The platform decoders only stand aside for FFmpeg when there is an FFmpeg renderer.
        val selector =
            if (modes != null && ffmpegRenderer != null)
                DecoderModeMediaCodecSelector(mediaCodecSelector, modes) { type -> type != null && FfmpegVideo.videoDecoderName(type) != null }
            else mediaCodecSelector
        platformRenderers(selector)
        if (ffmpegRenderer != null && (mode == DecoderMode.AUTO || modes != null)) {
            out.add(ffmpegRenderer)
        }
    }
}
