package app.player.playback.client

import android.graphics.Bitmap
import android.text.Layout

data class SubtitleCue(
    val text: CharSequence? = null,
    val textAlignment: Layout.Alignment? = null,
    val bitmap: Bitmap? = null,

    val bitmapHeightFraction: Float? = null,

    val positionFraction: Float? = null,
    val positionAnchor: SubtitleAnchor? = null,

    val lineFraction: Float? = null,
    val lineAnchor: SubtitleAnchor? = null,
)

enum class SubtitleAnchor { START, MIDDLE, END }
