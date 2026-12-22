package app.player.feature.audio

import app.player.core.model.AudioFxState
import app.player.core.model.AudioFxPresets

internal fun audioFxBands(
    state: AudioFxState,
    freqs: FloatArray?
): List<Int> = when {
    state.preset == "custom" && state.customBands.size == freqs?.size -> state.customBands
    freqs != null && freqs.isNotEmpty() -> AudioFxPresets.interpolatedBands(
        state.preset, IntArray(freqs.size) { freqs[it].toInt() }
    ).toList()
    else -> emptyList()
}

internal fun mergeExternalAudioFx(
    local: AudioFxState,
    base: AudioFxState,
    fresh: AudioFxState
): AudioFxState = local.copy(
    preset = if (local.preset == base.preset) fresh.preset else local.preset,
    customBands = if (local.customBands == base.customBands) fresh.customBands else local.customBands,
    bass = if (local.bass == base.bass) fresh.bass else local.bass,
    virt = if (local.virt == base.virt) fresh.virt else local.virt,
    pitch = if (local.pitch == base.pitch) fresh.pitch else local.pitch,
    voicePreset = if (local.voicePreset == base.voicePreset) fresh.voicePreset else local.voicePreset,
    voiceIntensity = if (local.voiceIntensity == base.voiceIntensity) fresh.voiceIntensity else local.voiceIntensity
)
