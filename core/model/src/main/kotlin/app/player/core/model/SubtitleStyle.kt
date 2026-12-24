package app.player.core.model

data class SubtitleStyle(
    val sizeFraction: Float = 0.0553f,
    val textColor: Int = 0xFFFFFFFF.toInt(),

    val outlineFraction: Float = 0.008f,

    val outlineColor: Int = 0xFF000000.toInt(),
    val bottomMarginFraction: Float = 0.08f,
    // M3/H6: default false so embedded italics/bold/colors survive unless the
    // user explicitly opts out.
    val ignoreEmbedded: Boolean = false,
    val backgroundOpacity: Float = 0f
)
