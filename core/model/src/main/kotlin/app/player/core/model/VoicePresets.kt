package app.player.core.model

import kotlin.math.abs
import kotlin.math.pow

data class EqBand(
    val freqHz: Float,
    val gainDb: Float,
    val q: Float,
    val type: Int
)

data class VoiceParams(
    val id: String,
    val pitchSemitones: Float,
    val formantSemitones: Float,
    val tonalityHz: Float,
    val gainDb: Float,
    val bands: List<EqBand>
) {

    val pitchFactor: Float
        get() = 2f.pow(pitchSemitones / 12f)

    val active: Boolean
        get() = abs(pitchFactor - 1f) > 1e-4f ||
                abs(formantSemitones) > 1e-3f ||
                abs(gainDb) > 1e-3f ||
                bands.any { abs(it.gainDb) > 1e-3f }

    fun scaled(intensity: Float): VoiceParams {
        val i = intensity.coerceIn(0f, 1f)
        if (i >= 1f) return this
        return copy(
            pitchSemitones = pitchSemitones * i,
            formantSemitones = formantSemitones * i,
            gainDb = gainDb * i,
            bands = bands.map { it.copy(gainDb = it.gainDb * i) }
        )
    }

    companion object {

        const val MIN_FACTOR = 0.4f
        const val MAX_FACTOR = 1.85f
    }
}

object VoicePresets {

    const val NORMAL = "normal"
    const val MANUAL = "manual"

    val ALL: List<VoiceParams> = VoicePresetTable.PRESETS

    private val byId: Map<String, VoiceParams> = ALL.associateBy { it.id }

    val SELECTABLE: List<VoiceParams> = ALL

    fun resolve(id: String?): VoiceParams =
        byId[id] ?: byId[NORMAL] ?: ALL.first()

    fun isKnown(id: String?): Boolean = id == MANUAL || byId.containsKey(id)

    fun paramsFor(id: String?, intensityPercent: Int): VoiceParams? {
        if (id == MANUAL) return null
        val scaled = resolve(id).scaled(intensityPercent.coerceIn(0, 100) / 100f)
        return scaled.takeIf { it.active }
    }

    fun effectivePitch(id: String?, manualPitch: Float, intensityPercent: Int = 100): Float {
        if (id != MANUAL) {
            val scaled = resolve(id).scaled(intensityPercent.coerceIn(0, 100) / 100f)
            return scaled.pitchFactor.coerceIn(VoiceParams.MIN_FACTOR, VoiceParams.MAX_FACTOR)
        }
        return Pitch.clamp(manualPitch)
    }
}
