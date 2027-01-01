package dev.nextplayer.ffmpeg

import android.graphics.Bitmap
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi

/**
 * Builds a bitmap [Cue] from the bounds that `nativeAssRender` reports.
 *
 * [bounds] is `[left, top, width, height, canvasWidth, canvasHeight]` in
 * pixels of the libass canvas. The cue keeps the position and size as
 * fractions of that canvas, so the bitmap scales with the video view.
 */
@UnstableApi
internal fun assBitmapCue(bitmap: Bitmap, bounds: IntArray): Cue =
    assCueBuilder(bounds).setBitmap(bitmap).build()

/** A [Cue.Builder] with the position and size of [bounds] applied. */
@UnstableApi
internal fun assCueBuilder(bounds: IntArray): Cue.Builder {
    require(bounds.size >= 6) { "ASS bounds need six values" }
    val canvasWidth = bounds[4].coerceAtLeast(1)
    val canvasHeight = bounds[5].coerceAtLeast(1)
    return Cue.Builder()
        .setPosition(bounds[0].toFloat() / canvasWidth)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(bounds[1].toFloat() / canvasHeight, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .setSize(bounds[2].toFloat() / canvasWidth)
        .setBitmapHeight(bounds[3].toFloat() / canvasHeight)
}
