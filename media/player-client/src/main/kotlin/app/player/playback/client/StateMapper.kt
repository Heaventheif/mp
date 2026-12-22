package app.player.playback.client

import androidx.media3.common.C
import androidx.media3.common.Tracks
import app.player.core.model.MediaFormats
import app.player.playback.client.UnsupportedFormat
import app.player.playback.client.friendlyFormatName

object StateMapper {

    fun guessMime(name: String): String? = MediaFormats.guessMime(name)

    fun unsupportedVideoFormats(
        tracks: Tracks,
        videoDisabled: Boolean = false
    ): UnsupportedFormat? {
        if (videoDisabled) return null
        if (tracks.groups.isEmpty()) return null
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (groups.isEmpty()) return null
        val anySupported = groups.any { g ->
            (0 until g.length).any { g.isTrackSupported(it,  true) }
        }
        if (anySupported) return null
        val names = groups.flatMap { g ->
            (0 until g.length).map { friendlyFormatName(g.getTrackFormat(it)) }
        }.distinct()
        return UnsupportedFormat(C.TRACK_TYPE_VIDEO, names)
    }
}
