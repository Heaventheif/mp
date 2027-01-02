package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shared state of the [DecoderManager] for one [FfmpegRenderersFactory].
 *
 * The factory can build several players. Each build wraps its renderer set so
 * the renderers of that player follow the current [videoMode] and [audioMode].
 */
@UnstableApi
internal class DecoderRendererController(
    @Volatile var videoMode: DecoderMode,
    @Volatile var audioMode: DecoderMode,
) {
    internal val decoderInfos = ConcurrentHashMap<String, MediaCodecInfo>()

    private class RendererSet(
        val renderers: Array<Renderer>,
        val hasFfmpegVideo: Boolean,
        val hasFfmpegAudio: Boolean,
    ) {
        fun owns(player: ExoPlayer): Boolean =
            player.rendererCount == renderers.size &&
                renderers.indices.all { player.getRenderer(it) === renderers[it] }
    }

    private val rendererSets = CopyOnWriteArrayList<RendererSet>()

    /**
     * The mode a decoder name belongs to, or null when it is neither an
     * FFmpeg decoder nor a platform decoder this controller has seen.
     *
     * Media3 marks known hardware and software codecs. A platform codec with
     * neither mark, which some devices report, still runs through MediaCodec,
     * so it counts as [DecoderMode.SYSTEM].
     */
    fun activeMode(decoderName: String): DecoderMode? {
        if (decoderName.startsWith("ffmpeg")) return DecoderMode.FFMPEG
        val info = decoderInfos[decoderName] ?: return null
        return platformDecoderMode(info.hardwareAccelerated, info.softwareOnly)
    }

    /** Whether any renderer set has the FFmpeg renderer for [trackType]. */
    fun hasFfmpegRenderer(trackType: Int): Boolean = rendererSets.any {
        if (trackType == C.TRACK_TYPE_VIDEO) it.hasFfmpegVideo else it.hasFfmpegAudio
    }

    /** Whether [player] was built with renderers wrapped by this controller. */
    fun owns(player: ExoPlayer): Boolean = rendererSets.any { it.owns(player) }

    fun mode(trackType: Int): DecoderMode =
        if (trackType == C.TRACK_TYPE_VIDEO) videoMode else audioMode

    /**
     * Wraps the video and audio renderers of one player so that each follows
     * the mode of its track type.
     *
     * [classification] holds the renderers before any subtitle or surface
     * forwarding wrapper; [delegates] holds the renderers to wrap and expose.
     * Only track types that have an FFmpeg renderer are wrapped. Without one,
     * the FFmpeg mode cannot be honoured and the platform renderers stay
     * enabled for every mode.
     */
    fun wrapRenderers(classification: Array<Renderer>, delegates: Array<Renderer>): Array<Renderer> {
        val hasFfmpegVideo = classification.any { it is FfmpegVideoRenderer }
        val hasFfmpegAudio = classification.any { it is FfmpegAudioRenderer }
        val wrapped = delegates.mapIndexed { index, delegate ->
            val original = classification[index]
            when (original.trackType) {
                C.TRACK_TYPE_VIDEO ->
                    if (hasFfmpegVideo) {
                        ModeAwareRenderer(delegate) { videoMode.enables(original is FfmpegVideoRenderer) }
                    } else {
                        delegate
                    }
                C.TRACK_TYPE_AUDIO ->
                    if (hasFfmpegAudio) {
                        ModeAwareRenderer(delegate) { audioMode.enables(original is FfmpegAudioRenderer) }
                    } else {
                        delegate
                    }
                else -> delegate
            }
        }.toTypedArray()
        rendererSets.add(RendererSet(wrapped, hasFfmpegVideo, hasFfmpegAudio))
        return wrapped
    }

    /** Applies the current modes to the track selector of a player this controller owns. */
    fun apply(player: ExoPlayer, trackSelector: DefaultTrackSelector) {
        val parameters = trackSelector.buildUponParameters()
        for (set in rendererSets) {
            if (!set.owns(player)) continue
            set.renderers.forEachIndexed { index, renderer ->
                if (renderer is ModeAwareRenderer) {
                    parameters.setRendererDisabled(index, !renderer.isEnabled())
                }
            }
        }
        trackSelector.setParameters(parameters)
    }
}

internal fun DecoderMode.enables(ffmpeg: Boolean): Boolean =
    this == DecoderMode.AUTO || (this == DecoderMode.FFMPEG) == ffmpeg

/**
 * The mode of a platform decoder from the two marks Media3 reports for it.
 * A codec with neither mark is still a MediaCodec decoder, so it belongs to
 * [DecoderMode.SYSTEM].
 */
internal fun platformDecoderMode(hardwareAccelerated: Boolean, softwareOnly: Boolean): DecoderMode =
    when {
        hardwareAccelerated -> DecoderMode.HARDWARE
        softwareOnly -> DecoderMode.SOFTWARE
        else -> DecoderMode.SYSTEM
    }

@UnstableApi
internal class DecoderMediaCodecSelector(
    private val controller: DecoderRendererController,
    private val delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val decoderInfos = delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        decoderInfos.forEach { controller.decoderInfos[it.name] = it }
        val mode = when {
            MimeTypes.isVideo(mimeType) -> controller.videoMode
            MimeTypes.isAudio(mimeType) -> controller.audioMode
            else -> return decoderInfos
        }
        return when (mode) {
            DecoderMode.AUTO -> decoderInfos.sortedBy(MediaCodecInfo::decoderPriority)
            DecoderMode.SYSTEM -> decoderInfos
            DecoderMode.HARDWARE -> decoderInfos.filter(MediaCodecInfo::hardwareAccelerated)
            DecoderMode.SOFTWARE -> decoderInfos.filter(MediaCodecInfo::softwareOnly)
            DecoderMode.FFMPEG -> emptyList()
        }
    }
}

@UnstableApi
internal class ModeAwareRenderer(
    delegate: Renderer,
    val isEnabled: () -> Boolean,
) : ForwardingRenderer(delegate) {
    // MappingTrackSelector maps tracks before it considers disabled renderer flags.
    // Kotlin's `by` delegation forwards only abstract members, so the two
    // default methods are forwarded here explicitly. Without them the player's
    // capability listener would be set on this wrapper and never on the
    // renderer, and capability changes would not reach the track selector.
    private val modeAwareCapabilities = object : RendererCapabilities by delegate.capabilities {
        override fun supportsFormat(format: Format): Int =
            if (isEnabled()) delegate.capabilities.supportsFormat(format)
            else RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)

        override fun setListener(listener: RendererCapabilities.Listener) {
            delegate.capabilities.setListener(listener)
        }

        override fun clearListener() {
            delegate.capabilities.clearListener()
        }
    }

    override fun getCapabilities(): RendererCapabilities = modeAwareCapabilities
}

@UnstableApi
private fun MediaCodecInfo.decoderPriority(): Int = when {
    hardwareAccelerated -> 0
    softwareOnly -> 1
    else -> 2
}
