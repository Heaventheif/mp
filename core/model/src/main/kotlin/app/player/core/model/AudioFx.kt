package app.player.core.model

/** LoudnessEnhancer gain ceiling in millibels: 600 mB = +6 dB. */
const val PREAMP_MAX_MB = 600

object Pitch {
    const val MIN = 0.4f
    // D-25 (owner-approved 2026-12-21): raised 1.6f -> 1.85f so presets up to
    // child_very (~1.80) display without slider pinning. Grid step 0.05, stored
    // values <= 1.6 stay valid, no DB migration (AudioFxStore clamps through Pitch).
    const val MAX = 1.85f
    const val DEFAULT = 1f
    private const val STEPS_PER_UNIT = 20

    fun clamp(p: Float): Float {
        if (!p.isFinite()) return DEFAULT
        val stepped = Math.round(p * STEPS_PER_UNIT) / STEPS_PER_UNIT.toFloat()
        return stepped.coerceIn(MIN, MAX)
    }

    fun toFraction(p: Float): Float = ((clamp(p) - MIN) / (MAX - MIN)).coerceIn(0f, 1f)

    fun fromFraction(f: Float): Float = clamp(MIN + f.coerceIn(0f, 1f) * (MAX - MIN))

    /** Intermediate stops between MIN and MAX, derived so it cannot drift from the bounds. */
    val SLIDER_STEPS: Int = Math.round((MAX - MIN) * STEPS_PER_UNIT) - 1
}

data class AudioFxState(
    val preset: String = "flat",
    val customBands: List<Int> = emptyList(),
    val bass: Int = 0,
    val virt: Int = 0,
    val pitch: Float = 1f,
    val voicePreset: String = VoicePresets.NORMAL,
    val voiceIntensity: Int = 100,
    // Master bypass switch for A/B comparison; false disables every effect.
    val enabled: Boolean = true,
    // LoudnessEnhancer gain in millibels (0..PREAMP_MAX_MB, i.e. up to +6 dB).
    val preamp: Int = 0
) {

    val isActive: Boolean
        get() = isActiveFor(isVideo = false)

    val effectivePitch: Float
        get() = if (enabled) VoicePresets.effectivePitch(voicePreset, pitch, voiceIntensity) else 1f

    fun voiceParams(): VoiceParams? =
        if (!enabled) null else VoicePresets.paramsFor(voicePreset, voiceIntensity)

    fun isActiveFor(isVideo: Boolean): Boolean = enabled && (
        bass > 0 || virt > 0 || preamp > 0 ||
                (!isVideo && kotlin.math.abs(effectivePitch - 1f) > 0.001f) ||
                (!isVideo && voiceParams() != null) ||
                (preset != "flat" && preset != "custom") ||
                (preset == "custom" && customBands.any { it != 0 })
    )
}
