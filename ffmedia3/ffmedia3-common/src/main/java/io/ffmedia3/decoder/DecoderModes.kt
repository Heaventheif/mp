package io.ffmedia3.decoder

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * The decoder modes of a player, which may be changed while it plays. A renderers factory
 * built with them (`FfmpegRenderersFactory.setDecoderModes` in the aggregate module, or
 * `FfmpegVideoRenderers.build` / `FfmpegAudioRenderers.build`) makes its renderers read them whenever
 * Media3 asks which format they support, so a change takes effect as soon as the player selects
 * its tracks again.
 *
 * ```
 * val modes = DecoderModes()
 * val player = ExoPlayer.Builder(context, FfmpegRenderersFactory(context).setDecoderModes(modes)).build()
 * // Later, on the player's application thread:
 * modes.video = DecoderMode.PREFER_FFMPEG
 * modes.applyTo(player)
 * ```
 */
@UnstableApi
class DecoderModes {
    /** The video mode; see [DecoderMode]. */
    @Volatile
    var video: DecoderMode = DecoderMode.AUTO

    /** The audio mode; see [DecoderMode]. */
    @Volatile
    var audio: DecoderMode = DecoderMode.AUTO

    /**
     * Makes [player] follow the modes as they are now. Media3 selects tracks when it prepares an
     * item, so the current item is prepared again where it is: playback buffers briefly and
     * continues from the current position. Call it on the player's application thread.
     */
    fun applyTo(player: Player) {
        val index = player.currentMediaItemIndex
        val positionMs = player.currentPosition
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        if (items.isEmpty()) {
            player.setMediaItems(items)
        } else {
            player.setMediaItems(items, index, positionMs)
        }
    }

    /**
     * Whether the platform video renderers may claim a video format that FFmpeg can decode as
     * well (`ffmpegDecoderName`): in [DecoderMode.PREFER_FFMPEG] they leave it to FFmpeg, in
     * every other mode they are asked first. A format FFmpeg cannot decode is always theirs.
     */
    fun platformVideoMayClaim(mimeType: String?, ffmpegDecoderName: String?): Boolean =
        !(video == DecoderMode.PREFER_FFMPEG && ffmpegDecoderName != null)
}

