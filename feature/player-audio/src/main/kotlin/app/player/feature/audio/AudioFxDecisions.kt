package app.player.feature.audio

import app.player.core.model.AudioFxState
import app.player.core.model.AudioFxPresets
import app.player.core.model.EqualizerInfo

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

/** M5: converts the service Bundle into the immutable EqualizerInfo snapshot. */
internal fun parseEqualizerInfo(b: android.os.Bundle?): EqualizerInfo? {
    if (b == null) return null
    val freqs = b.getFloatArray("freqs")
    val range = b.getIntArray("range")
    if (freqs != null && freqs.isNotEmpty() && range != null && range.size >= 2) {
        return EqualizerInfo(
            freqs = freqs.toList(),
            rangeMin = range[0],
            rangeMax = range[1],
            bassSupported = b.getBoolean("bassSupported"),
            virtSupported = b.getBoolean("virtSupported"),
            preampSupported = b.getBoolean("preampSupported"),
            voiceFallback = b.getBoolean("voiceFallback"),
            voiceFallbackReason = b.getString("voiceFallbackReason")
        )
    }
    // The no-equalizer base bundle: capability flags only.
    return EqualizerInfo(
        voiceFallback = b.getBoolean("voiceFallback"),
        voiceFallbackReason = b.getString("voiceFallbackReason")
    )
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
    voiceIntensity = if (local.voiceIntensity == base.voiceIntensity) fresh.voiceIntensity else local.voiceIntensity,
    // Master switch and preamp must merge too, or a persist() from this screen
    // silently clobbers concurrent changes made elsewhere (e.g. the player's
    // pitch slider writing enabled/preamp to the store).
    enabled = if (local.enabled == base.enabled) fresh.enabled else local.enabled,
    preamp = if (local.preamp == base.preamp) fresh.preamp else local.preamp
)
