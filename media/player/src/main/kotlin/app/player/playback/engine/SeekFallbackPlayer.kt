package app.player.playback.engine

import android.content.Context
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.SubtitleParser
import app.player.media.dsp.PitchShiftAudioProcessor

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

    @Volatile
    private var videoSurface: android.view.Surface? = null

    /** Surface most recently handed to this player by the session controller, if any. */
    val currentVideoSurface: android.view.Surface? get() = videoSurface

    override fun setVideoSurface(surface: android.view.Surface?) {
        videoSurface = surface
        super.setVideoSurface(surface)
    }

    override fun clearVideoSurface() {
        videoSurface = null
        super.clearVideoSurface()
    }

    override fun clearVideoSurface(surface: android.view.Surface?) {
        if (surface === videoSurface) videoSurface = null
        super.clearVideoSurface(surface)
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
