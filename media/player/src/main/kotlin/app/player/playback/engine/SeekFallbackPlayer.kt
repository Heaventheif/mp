package app.player.playback.engine

import android.content.Context
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.SubtitleParser
import app.player.media.dsp.PitchShiftAudioProcessor
import java.lang.ref.WeakReference

/**
 * Tracks the video output attached to a player by its exact set/attach
 * variant, holding only weak references so a destroyed Activity view is never
 * retained by the service-side player.
 *
 * Clearing only fires when the cleared target matches the tracked one, and
 * [transferTo] re-attaches the SAME variant on a rebuilt player so
 * Holder / SurfaceTextureListener callbacks are re-registered properly —
 * instead of reconstructing a raw Surface, which would leak the native object
 * and drop those callbacks.
 *
 * Extracted from SeekFallbackPlayer so the tracking semantics are testable.
 */
internal class VideoOutputTracker {

    sealed interface Target {
        val isValid: Boolean
    }

    class SurfaceRef(val surface: WeakReference<Surface>) : Target {
        override val isValid: Boolean get() = surface.get()?.isValid == true
    }

    class SurfaceViewRef(val view: WeakReference<SurfaceView>) : Target {
        override val isValid: Boolean get() = view.get()?.holder?.surface?.isValid == true
    }

    class SurfaceHolderRef(val holder: WeakReference<SurfaceHolder>) : Target {
        override val isValid: Boolean get() = holder.get()?.surface?.isValid == true
    }

    class TextureViewRef(val view: WeakReference<TextureView>) : Target {
        override val isValid: Boolean get() = view.get()?.isAvailable == true
    }

    @Volatile
    private var target: Target? = null

    /** Test hook: which variant is tracked right now ("surface", "surfaceView",
     * "surfaceHolder", "textureView") or null. */
    internal fun currentTargetVariant(): String? = when (target) {
        is SurfaceRef -> "surface"
        is SurfaceViewRef -> "surfaceView"
        is SurfaceHolderRef -> "surfaceHolder"
        is TextureViewRef -> "textureView"
        null -> null
    }

    fun set(surface: Surface?) {
        target = surface?.let { SurfaceRef(WeakReference(it)) }
    }

    fun setView(surfaceView: SurfaceView?) {
        target = surfaceView?.let { SurfaceViewRef(WeakReference(it)) }
    }

    fun setHolder(surfaceHolder: SurfaceHolder?) {
        target = surfaceHolder?.let { SurfaceHolderRef(WeakReference(it)) }
    }

    fun setTexture(textureView: TextureView?) {
        target = textureView?.let { TextureViewRef(WeakReference(it)) }
    }

    fun clear() {
        target = null
    }

    fun clear(surface: Surface?) {
        val t = target
        if (t is SurfaceRef && t.surface.get() === surface) target = null
    }

    fun clearView(surfaceView: SurfaceView?) {
        val t = target
        if (t is SurfaceViewRef && t.view.get() === surfaceView) target = null
    }

    fun clearHolder(surfaceHolder: SurfaceHolder?) {
        val t = target
        if (t is SurfaceHolderRef && t.holder.get() === surfaceHolder) target = null
    }

    fun clearTexture(textureView: TextureView?) {
        val t = target
        if (t is TextureViewRef && t.view.get() === textureView) target = null
    }

    /**
     * Moves the still-valid attached output to [newPlayer] during a fallback
     * rebuild: clears the matching variant here, then re-attaches the same
     * variant on [newPlayer].
     */
    fun transferTo(newPlayer: Player, clearOld: (Target) -> Unit = {}) {
        val t = target ?: return
        target = null
        clearOld(t)
        when (t) {
            is SurfaceRef -> t.surface.get()?.let { s ->
                if (s.isValid) newPlayer.setVideoSurface(s)
            }
            // View/holder/texture targets are re-attached even when the surface
            // is momentarily invalid: Media3 registers the holder/texture
            // listener and receives the surface once it becomes valid again.
            is SurfaceViewRef -> t.view.get()?.let { sv -> newPlayer.setVideoSurfaceView(sv) }
            is SurfaceHolderRef -> t.holder.get()?.let { h -> newPlayer.setVideoSurfaceHolder(h) }
            is TextureViewRef -> t.view.get()?.let { tv -> newPlayer.setVideoTextureView(tv) }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SeekFallbackPlayer private constructor(
    created: Created
) : ForwardingPlayer(created.exoPlayer) {

    val exoPlayer: ExoPlayer = created.exoPlayer

    val pitchProcessor: PitchShiftAudioProcessor = created.pitchProcessor

    constructor(
        context: Context,
        subtitleFactory: SubtitleParser.Factory,
        log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger,

        subtitleOffsetUs: () -> Long = { 0L },

        preferFfmpegAudio: Boolean = false,

        preferFfmpegVideo: Boolean = false
    ) : this(
        create(
            context, subtitleFactory, log, subtitleOffsetUs,
            preferFfmpegAudio, preferFfmpegVideo
        )
    )

    // M8: the exact attachment variant is tracked so rebuildPlayer() can
    // re-attach the same one; missing a form left the transfer empty whenever
    // the output arrived via View/Holder/TextureView.
    private val videoOutput = VideoOutputTracker()

    /** User seek step; also drives the notification and headset seek buttons. */
    @Volatile
    var seekStepMs: Long = 10_000L

    override fun getSeekBackIncrement(): Long = seekStepMs

    override fun getSeekForwardIncrement(): Long = seekStepMs

    override fun seekBack() = seekTo((currentPosition - seekStepMs).coerceAtLeast(0L))

    override fun seekForward() {
        val target = currentPosition + seekStepMs
        val end = duration
        seekTo(if (end != C.TIME_UNSET) target.coerceAtMost(end) else target)
    }

    override fun setVideoSurface(surface: Surface?) {
        videoOutput.set(surface)
        super.setVideoSurface(surface)
    }

    override fun setVideoSurfaceView(surfaceView: SurfaceView?) {
        videoOutput.setView(surfaceView)
        super.setVideoSurfaceView(surfaceView)
    }

    override fun setVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        videoOutput.setHolder(surfaceHolder)
        super.setVideoSurfaceHolder(surfaceHolder)
    }

    override fun setVideoTextureView(textureView: TextureView?) {
        videoOutput.setTexture(textureView)
        super.setVideoTextureView(textureView)
    }

    override fun clearVideoSurface() {
        videoOutput.clear()
        super.clearVideoSurface()
    }

    override fun clearVideoSurface(surface: Surface?) {
        videoOutput.clear(surface)
        super.clearVideoSurface(surface)
    }

    override fun clearVideoSurfaceView(surfaceView: SurfaceView?) {
        videoOutput.clearView(surfaceView)
        super.clearVideoSurfaceView(surfaceView)
    }

    override fun clearVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        videoOutput.clearHolder(surfaceHolder)
        super.clearVideoSurfaceHolder(surfaceHolder)
    }

    override fun clearVideoTextureView(textureView: TextureView?) {
        videoOutput.clearTexture(textureView)
        super.clearVideoTextureView(textureView)
    }

    /**
     * Moves the attached output to [newPlayer] during a fallback rebuild:
     * clears the matching variant on this player, then re-attaches the still
     * valid target on [newPlayer] using the SAME variant, so view-attached
     * callbacks (Holder / SurfaceTextureListener) are re-registered properly.
     */
    internal fun transferVideoTargetTo(newPlayer: Player) {
        videoOutput.transferTo(newPlayer) { target ->
            // Clear the OLD player's actual output, not just the tracker.
            when (target) {
                is VideoOutputTracker.SurfaceRef ->
                    target.surface.get()?.let { clearVideoSurface(it) }
                is VideoOutputTracker.SurfaceViewRef ->
                    target.view.get()?.let { clearVideoSurfaceView(it) }
                is VideoOutputTracker.SurfaceHolderRef ->
                    target.holder.get()?.let { clearVideoSurfaceHolder(it) }
                is VideoOutputTracker.TextureViewRef ->
                    target.view.get()?.let { clearVideoTextureView(it) }
            }
        }
    }

    override fun getAvailableCommands(): Player.Commands {
        val builder = Player.Commands.Builder().addAll(super.getAvailableCommands())
        builder.add(Player.COMMAND_SEEK_TO_NEXT)
        builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        when (command) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS -> true
            else -> super.isCommandAvailable(command)
        }

    override fun seekToNext() {
        when {
            hasNextMediaItem() -> super.seekToNextMediaItem()
            mediaItemCount > 1 -> Unit
            else -> seekForward()
        }
    }

    override fun seekToPrevious() {
        when {
            hasPreviousMediaItem() -> super.seekToPreviousMediaItem()
            mediaItemCount > 1 -> seekTo(0L)
            else -> seekBack()
        }
    }

    private class Created(
        val exoPlayer: ExoPlayer,
        val pitchProcessor: PitchShiftAudioProcessor
    )

    private companion object {
        fun create(
            context: Context,
            subtitleFactory: SubtitleParser.Factory,
            log: app.player.core.log.AppLogger,
            subtitleOffsetUs: () -> Long,
            preferFfmpegAudio: Boolean = false,
            preferFfmpegVideo: Boolean = false
        ): Created {
            val processor = PitchShiftAudioProcessor(log)
            val player = PlayerFactory.create(
                context, subtitleFactory, processor, log,
                preferFfmpegAudio = preferFfmpegAudio,
                preferFfmpegVideo = preferFfmpegVideo,
                subtitleOffsetUs = subtitleOffsetUs
            )
            return Created(player, processor)
        }
    }
}
