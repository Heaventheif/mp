package app.player.core.model

import kotlin.math.roundToInt

/** Sizes are fractions of the displayed video height, so they scale with any window. */
data class SubtitleStyle(
    val sizeFraction: Float = DEFAULT_SIZE,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val outlineFraction: Float = DEFAULT_OUTLINE,
    val outlineColor: Int = 0xFF000000.toInt()
) {
    companion object {
        /** The fractions shown to the user as 100%. */
        const val DEFAULT_SIZE = 0.0553f
        const val DEFAULT_OUTLINE = 0.008f

        val SIZE_PERCENT = 50..220
        const val SIZE_STEP = 10
        val OUTLINE_PERCENT = 0..400
        const val OUTLINE_STEP = 25

        fun percentOf(fraction: Float, base: Float): Int = (fraction / base * 100f).roundToInt()

        /** Moves to the next multiple of [step] percent, clamped to [range]. */
        fun stepFraction(fraction: Float, base: Float, up: Boolean, step: Int, range: IntRange): Float {
            val now = percentOf(fraction, base)
            val next = if (up) (now / step + 1) * step else (now + step - 1) / step * step - step
            return base * next.coerceIn(range.first, range.last) / 100f
        }
    }
}
