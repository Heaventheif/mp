package app.player.feature.video

import app.player.core.model.SubtitleStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

internal suspend fun resolveInitialSubDelay(
    perVideoUs: Long?,
    globalDefaultDelay: Flow<Long>
): Long = perVideoUs ?: globalDefaultDelay.first()

internal fun shouldPauseOnScreenOff(
    isVideo: Boolean,
    backgroundAudioEnabled: Boolean?
): Boolean = isVideo && backgroundAudioEnabled == false

/**
 * Fields of an in-video style-sheet edit that are saved globally when the
 * user saves the sheet (per-video fields go through onStyleSavedForVideo).
 * backgroundOpacity MUST be included or the sheet's opacity slider snaps
 * back to 0% after saving.
 */
internal fun mergeGlobalSubtitleStyle(global: SubtitleStyle, edited: SubtitleStyle): SubtitleStyle =
    global.copy(
        outlineFraction = edited.outlineFraction,
        outlineColor = edited.outlineColor,
        backgroundOpacity = edited.backgroundOpacity,
        ignoreEmbedded = edited.ignoreEmbedded
    )

/** Drawn block bounds: [anchored] blocks (\anN top cues) are excluded from hit tests. */
internal data class SubtitleBlockBounds(
    val top: Float,
    val bottom: Float,
    val anchored: Boolean
)

/**
 * Gesture hit-test band over drawn subtitle blocks: only BOTTOM-FLOW blocks
 * contribute, so a simultaneous \an8 top cue plus bottom dialogue never
 * stretches the band across the whole screen height (which turned brightness
 * and volume drags into subtitle drags).
 */
internal fun subtitleHitBand(blocks: List<SubtitleBlockBounds>): Pair<Int, Int>? {
    val flow = blocks.filter { !it.anchored }
    if (flow.isEmpty()) return null
    val top = flow.minOf { it.top }.toInt()
    val bottom = flow.maxOf { it.bottom }.toInt()
    return if (bottom > top) top to bottom else null
}
