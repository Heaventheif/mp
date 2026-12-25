package app.player.playback.engine

import app.player.core.suspendCatching
import androidx.media3.common.C
import androidx.media3.common.Player
import app.player.media.subtitle.OffsetSubtitleParserFactory

internal fun selectedBitmapNow(player: Player): Boolean =
    player.currentTracks.groups.any { g ->
        g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { i ->
            g.isTrackSelected(i) &&
                app.player.media.subtitle.OffsetSubtitleParserFactory
                    .isBitmapMime(g.getTrackFormat(i).sampleMimeType)
        }
    }

internal class SubtitleDelayHandler(

    val factory: OffsetSubtitleParserFactory,
) {

    /** Current subtitle delay in microseconds; read by the text renderer. */
    @Volatile
    var offsetUs: Long = 0L
        private set

    private var lastTransitionMediaId: String? = null

    private var player: Player? = null
    private var reloadCoord: ReloadCoordinator? = null

    fun bind(player: Player, reloadCoordinator: ReloadCoordinator) {
        this.player = player
        this.reloadCoord = reloadCoordinator
    }

    fun onItemTransitioned(mediaId: String?, initialDelayUs: Long? = null) {

        factory.resetCueStore()

        if (mediaId != lastTransitionMediaId) {
            lastTransitionMediaId = mediaId
            offsetUs = initialDelayUs ?: 0L
        }
    }

    fun resetDelay() {
        offsetUs = 0L
    }

    fun onSetDelay(newUs: Long) {
        val player = player ?: return
        val reloadCoord = reloadCoord ?: return
        val oldUs = offsetUs
        val changed = oldUs != newUs
        offsetUs = newUs

        val forwardMovedBack = newUs > oldUs
        val paused = !player.playWhenReady ||
            player.playbackState == Player.STATE_IDLE ||
            player.playbackState == Player.STATE_ENDED
        val shiftedPosUs = player.currentPosition * 1000 - newUs
        val covered = factory.cueStore.hasTextCues &&
            factory.cueStore.covers(shiftedPosUs)

        val hasTextTrackGroup =
            player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        // The selected track decides first; parser stores can be stale after a text -> bitmap switch.
        val selectedBitmap = player.currentTracks.groups.any { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { i ->
                g.isTrackSelected(i) &&
                    app.player.media.subtitle.OffsetSubtitleParserFactory
                        .isBitmapMime(g.getTrackFormat(i).sampleMimeType)
            }
        }
        val isBitmapTrack = hasTextTrackGroup &&
            (selectedBitmap || (!factory.cueStore.hasTextCues && !factory.hasTextParsers))
        val decision = subtitleDelayReloadDecision(
            changed = changed,
            forwardMovedBack = forwardMovedBack,
            backward = newUs < oldUs,
            paused = paused,
            covered = covered,
            isBitmapTrack = isBitmapTrack
        )
        if (decision.needsSeekReset) {

            suspendCatching { player.seekTo(player.currentPosition) }
        }
        if (decision.needsReload &&
            (!decision.needsSeekReset || decision.pausedBackwardShift)
        ) {

            val wasBackward = newUs < oldUs
            reloadCoord.scheduleSubtitleReload(stillNeeded = {
                delayReloadStillNeeded(
                    stillApplied = offsetUs == newUs,
                    hasTextTrackGroup = player.currentTracks.groups
                        .any { it.type == C.TRACK_TYPE_TEXT },
                    // Re-check the selected track: parser stores can be stale after
                    // a text -> bitmap switch inside the same item.
                    hasTextParsers = !selectedBitmapNow(player) && factory.hasTextParsers,
                    hasTextCues = !selectedBitmapNow(player) && factory.cueStore.hasTextCues,
                    covered = factory.cueStore.hasTextCues &&
                        factory.cueStore.covers(
                            player.currentPosition * 1000 - newUs
                        ),
                    wasBackward = wasBackward
                )
            })
        }
    }
}
