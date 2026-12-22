package app.player.playback.client

import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
fun Cue.toSubtitleCue(): SubtitleCue {

    val positionFraction = position.takeIf { it != Cue.DIMEN_UNSET }
    val lineFraction = line.takeIf { it != Cue.DIMEN_UNSET && lineType == Cue.LINE_TYPE_FRACTION }
    return SubtitleCue(
        text = text,
        textAlignment = textAlignment,
        bitmap = bitmap,
        bitmapHeightFraction = bitmapHeight.takeIf { it != Cue.DIMEN_UNSET },
        positionFraction = positionFraction,
        positionAnchor = if (positionFraction != null) positionAnchor.toSubtitleAnchor() else null,

        lineFraction = lineFraction,
        lineAnchor = if (lineFraction != null) lineAnchor.toSubtitleAnchor() else null,
    )
}

fun List<Cue>.toSubtitleCues(): List<SubtitleCue> = map { it.toSubtitleCue() }

@OptIn(UnstableApi::class)
private fun Int.toSubtitleAnchor(): SubtitleAnchor? = when (this) {
    Cue.ANCHOR_TYPE_START -> SubtitleAnchor.START
    Cue.ANCHOR_TYPE_MIDDLE -> SubtitleAnchor.MIDDLE
    Cue.ANCHOR_TYPE_END -> SubtitleAnchor.END
    else -> null
}
