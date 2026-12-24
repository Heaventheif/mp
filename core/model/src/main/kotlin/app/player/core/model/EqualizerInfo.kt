package app.player.core.model

/**
 * Immutable snapshot of the playback-service equalizer capabilities, replacing
 * the raw Bundle crossing the UI boundary (M5): untyped string keys force
 * recomposition and hide the contract.
 */
data class EqualizerInfo(
    // Band center frequencies in kHz; null while the Equalizer is not attached yet.
    val freqs: List<Float>? = null,
    val rangeMin: Int = 0,
    val rangeMax: Int = 0,
    val bassSupported: Boolean = false,
    val virtSupported: Boolean = false,
    val preampSupported: Boolean = false,
    val voiceFallback: Boolean = false,
    val voiceFallbackReason: String? = null
)
