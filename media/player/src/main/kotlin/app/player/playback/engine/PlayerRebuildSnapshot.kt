package app.player.playback.engine

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import app.player.core.model.AudioFxState
import app.player.core.suspendCatching
import app.player.playback.client.EXTRA_MEDIA_TYPE
import app.player.playback.client.withInitialSpeed
import app.player.playback.engine.transcode.FallbackBookkeeping
import app.player.playback.engine.transcode.SmartMediaPlayerManager

/**
 * Immutable copy of everything a player rebuild must carry over. [capture] must run before any
 * old collaborator is released; [restoreQueueInto] only touches the new player, so
 * [PlayerEngineHost.rebuildPlayer] keeps sole ownership of releasing and rebinding players.
 */
internal class PlayerRebuildSnapshot private constructor(
    val items: List<MediaItem>,
    val index: Int,
    val position: Long,
    val playWhenReady: Boolean,
    val repeat: Int,
    val shuffle: Boolean,
    val trackSelectionParameters: TrackSelectionParameters,
    val fxState: AudioFxState?,
    val liveSpeed: Float,
    val wasVideo: Boolean,
    val fallbacks: FallbackBookkeeping?,
    val lastSeenUri: Uri?,
    val trackerState: ResumeTrackerDedupState?,
    val transcoded: Pair<Uri, Uri>?,
    val holdPreSpeed: Float?
) {
    val audioFxPitch: Float get() = fxState?.effectivePitch ?: 1f

    /** Re-queues the items with the old position, repeat, shuffle and play state. */
    fun restoreQueueInto(newPlayer: Player) {
        if (items.isEmpty()) return
        suspendCatching {
            val safeIndex = index.coerceIn(0, items.size - 1)

            val migrated = items.toMutableList()
            // Keep live speed for audio rebuilds (FFmpeg audio fallback) too; pitch
            // stays guarded by paramsFor(isVideo, ...).
            migrated[safeIndex] = migrated[safeIndex].withInitialSpeed(liveSpeed)
            newPlayer.setMediaItems(migrated, safeIndex, position)
            newPlayer.repeatMode = repeat
            newPlayer.shuffleModeEnabled = shuffle
            newPlayer.playWhenReady = playWhenReady
        }
    }

    companion object {
        /** Collaborators are null when they were never created. */
        fun capture(
            old: Player,
            audioFx: AudioFx?,
            smartManager: SmartMediaPlayerManager?,
            resumeTracker: ResumeTracker?,
            paramsAuthority: PlaybackParamsAuthority?
        ): PlayerRebuildSnapshot = PlayerRebuildSnapshot(
            items = (0 until old.mediaItemCount).map { old.getMediaItemAt(it) },
            index = old.currentMediaItemIndex,
            position = old.currentPosition,
            playWhenReady = old.playWhenReady,
            repeat = old.repeatMode,
            shuffle = old.shuffleModeEnabled,
            trackSelectionParameters = old.trackSelectionParameters,
            fxState = audioFx?.knownState(),
            liveSpeed = old.playbackParameters.speed,
            wasVideo = old.currentMediaItem?.mediaMetadata?.extras
                ?.getInt(EXTRA_MEDIA_TYPE) == 1,
            fallbacks = smartManager?.snapshotFallbacks(),
            lastSeenUri = smartManager?.currentLastSeenUri(),
            trackerState = resumeTracker?.snapshotDedupState(),
            transcoded = smartManager?.currentTranscoded(),
            holdPreSpeed = paramsAuthority?.holdSnapshotForMigration()
        )
    }
}
