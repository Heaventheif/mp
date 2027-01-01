package app.player.playback.engine.transcode

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Player
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.suspendCatching

internal class DegradedPlaybackRecoverer(
    private val player: Player,

    inheritedVideoDisabledUri: Uri? = null,
    inheritedSilentUri: Uri? = null,

    private val videoFallbackPending: (Uri) -> Boolean,

    private val log: AppLogger = NoopAppLogger
) {

    internal var videoDisabledUri: Uri? = inheritedVideoDisabledUri
        private set

    internal var silentUri: Uri? = inheritedSilentUri
        private set

    fun isSilentPlayback(): Boolean {
        val uri = silentUri ?: return false
        return player.currentMediaItem?.localConfiguration?.uri == uri
    }

    fun playWithoutAudio() {
        val uri = player.currentMediaItem?.localConfiguration?.uri
        // Keep a user pause: only resume when the item was playing or buffering to play.
        val resume = player.playWhenReady
        suspendCatching {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            player.prepare()
            if (resume) player.play()
        }.onSuccess {
            silentUri = uri
        }.onFailure { log.warn("Transcode", "playWithoutAudio failed", it) }
    }

    fun clearAudioOverrides() {
        silentUri = null
        videoDisabledUri = null
        suspendCatching {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .build()
        }.onFailure { log.warn("Transcode", "clearAudioOverrides failed", it) }
    }

    fun clearRecoveryGuards() {
        videoDisabledUri = null
        silentUri = null
    }

    /** Clears sticky audio/video track-type disables so a replayed URI is not
     * stuck silent or video-less after playback was stopped. */
    fun clearTrackTypeDisables() {
        suspendCatching {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .build()
        }.onFailure { log.warn("Transcode", "clearTrackTypeDisables failed", it) }
    }

    fun recoverWithoutVideo(): Boolean {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return false
        if (videoFallbackPending(uri)) {

            return true
        }
        if (videoDisabledUri == uri) return false
        videoDisabledUri = uri
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        val resume = player.playWhenReady
        val result = suspendCatching {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
            player.prepare()
            player.seekTo(index, position)
            if (resume) player.play()
        }
        result.onFailure { log.warn("Transcode", "recoverWithoutVideo failed", it) }
        return result.isSuccess
    }
}
