package app.player.feature.video

import app.player.core.model.SubtitleStyle
import app.player.core.model.VideoPrefs

data class VideoSubtitleUiState(
    val subEnabled: Boolean? = null,
    val subSize: Float? = null,
    val subColor: Int? = null,
    val extSubUri: String? = null,
    val subTrack: String? = null,

    val trackAppliedFor: String? = null,

    val subDelayPerVideo: Long? = null,
    val delayUs: Long = 0L
)

internal fun VideoSubtitleUiState.resetForNewKey(): VideoSubtitleUiState =
    copy(trackAppliedFor = null)

internal fun VideoSubtitleUiState.loadedFrom(p: VideoPrefs): VideoSubtitleUiState =
    copy(
        subEnabled = p.subEnabled,
        subSize = p.subSize,
        subColor = p.subColor,
        extSubUri = p.extSubUri,
        subTrack = p.subTrack,
        subDelayPerVideo = p.subDelayUs,
        trackAppliedFor = null
    )

/** Updates only the active-session delay, e.g. when resolving the initial delay on media change. */
internal fun VideoSubtitleUiState.withInitialDelay(us: Long): VideoSubtitleUiState =
    copy(delayUs = us)

/** Persists a user-adjusted delay as a per-video override (survives reopen). */
internal fun VideoSubtitleUiState.withUserDelay(us: Long): VideoSubtitleUiState =
    copy(delayUs = us, subDelayPerVideo = us)

internal fun VideoSubtitleUiState.withTrackPicked(track: String): VideoSubtitleUiState =
    copy(subTrack = track, extSubUri = null)

internal fun VideoSubtitleUiState.withSubAttached(): VideoSubtitleUiState =
    copy(subEnabled = true, subTrack = null)

internal fun VideoSubtitleUiState.withStyleSavedForVideo(
    style: SubtitleStyle,
    base: SubtitleStyle = SubtitleStyle()
): VideoSubtitleUiState =
    copy(
        // Only persist fields the user actually changed; editing outline or
        // background opacity must not freeze global size/color for this video.
        // Matching the global value clears an older override so a reset back to
        // the global size/color is not silently replaced by the stale override.
        subSize = if (style.sizeFraction != base.sizeFraction) style.sizeFraction else null,
        subColor = if (style.textColor != base.textColor) style.textColor else null
    )
