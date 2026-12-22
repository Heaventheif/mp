package app.player.playback.engine

import androidx.media3.common.util.UnstableApi

@UnstableApi
internal data class DelayReloadDecision(
    val needsSeekReset: Boolean,
    val needsReload: Boolean,
    val pausedBackwardShift: Boolean
)

@UnstableApi
internal fun subtitleDelayReloadDecision(
    changed: Boolean,
    forwardMovedBack: Boolean,
    backward: Boolean,
    paused: Boolean,
    covered: Boolean,
    isBitmapTrack: Boolean
): DelayReloadDecision {

    val needsSeekReset = changed && !isBitmapTrack && (forwardMovedBack || paused)

    val needsReload = changed && !covered && (isBitmapTrack || backward)

    val pausedBackwardShift = paused && backward
    return DelayReloadDecision(
        needsSeekReset = needsSeekReset,
        needsReload = needsReload,
        pausedBackwardShift = pausedBackwardShift
    )
}

@UnstableApi
internal fun delayReloadStillNeeded(
    stillApplied: Boolean,
    hasTextTrackGroup: Boolean,
    hasTextParsers: Boolean,
    hasTextCues: Boolean,
    covered: Boolean,
    wasBackward: Boolean
): Boolean = when {

    !stillApplied -> false

    !hasTextTrackGroup -> false

    hasTextCues -> wasBackward && !covered

    else -> !hasTextParsers
}
