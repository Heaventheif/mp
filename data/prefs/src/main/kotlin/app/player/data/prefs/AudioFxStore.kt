package app.player.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.player.core.model.AudioFxPresets
import app.player.core.model.AudioFxState
import app.player.core.model.Pitch
import app.player.core.model.VoicePresets
import app.player.domain.AudioFxRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.audioFxDataStore by preferencesDataStore(
    name = "audiofx",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class AudioFxStore

internal constructor(
    private val ds: DataStore<Preferences>,
    private val writeScope: CoroutineScope
) : AudioFxRepository {

    constructor(
        context: Context,
        writeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ) : this(context.audioFxDataStore, writeScope)

    private object K {
        val preset = stringPreferencesKey("preset")
        val bands = stringPreferencesKey("bands")
        val bass = intPreferencesKey("bass")
        val virt = intPreferencesKey("virt")
        val pitch = floatPreferencesKey("pitch")
        val voicePreset = stringPreferencesKey("voice_preset")
        val voiceIntensity = intPreferencesKey("voice_intensity")
        val enabled = androidx.datastore.preferences.core.booleanPreferencesKey("enabled")
        val preamp = intPreferencesKey("preamp")
    }

    private val pendingLock = Any()
    private var pendingPitch: Job? = null

    private val writeMutex = Mutex()

    override val flow: Flow<AudioFxState> = ds.data.map { p ->
        val pitch = Pitch.clamp(p[K.pitch] ?: 1f)
        val rawPreset = p[K.preset] ?: "flat"
        AudioFxState(
            preset = rawPreset.takeIf { it in AudioFxPresets.PRESETS } ?: "flat",
            customBands = p[K.bands]?.split(',')?.mapNotNull { it.toIntOrNull() } ?: emptyList(),
            bass = (p[K.bass] ?: 0).coerceIn(0, 1000),
            virt = (p[K.virt] ?: 0).coerceIn(0, 1000),
            pitch = pitch,

            voicePreset = when {
                p[K.voicePreset] == null ->
                    if (kotlin.math.abs(pitch - 1f) > 0.001f) VoicePresets.MANUAL
                    else VoicePresets.NORMAL
                VoicePresets.isKnown(p[K.voicePreset]) -> p[K.voicePreset]!!
                else -> VoicePresets.NORMAL
            },
            voiceIntensity = (p[K.voiceIntensity] ?: 100).coerceIn(0, 100),
            enabled = p[K.enabled] ?: true,
            preamp = (p[K.preamp] ?: 0).coerceIn(0, PREAMP_MAX_MB)
        )
    }

    private fun cancelPendingPitch() {
        synchronized(pendingLock) {
            pendingPitch?.cancel()
            pendingPitch = null
        }
    }

    override suspend fun set(state: AudioFxState) {
        cancelPendingPitch()
        writeMutex.withLock {
            ds.edit {
                it[K.preset] = state.preset
                it[K.bands] = state.customBands.joinToString(",")
                it[K.bass] = state.bass
                it[K.virt] = state.virt
                it[K.pitch] = Pitch.clamp(state.pitch)
                it[K.voicePreset] = if (VoicePresets.isKnown(state.voicePreset)) {
                    state.voicePreset
                } else {
                    VoicePresets.NORMAL
                }
                it[K.voiceIntensity] = state.voiceIntensity.coerceIn(0, 100)
                it[K.enabled] = state.enabled
                it[K.preamp] = state.preamp.coerceIn(0, PREAMP_MAX_MB)
            }
        }
    }

    override suspend fun setPitch(pitch: Float) {
        cancelPendingPitch()
        writeMutex.withLock { persistPitch(pitch) }
    }

    private suspend fun persistPitch(pitch: Float) {
        ds.edit {
            it[K.pitch] = Pitch.clamp(pitch)
            it[K.voicePreset] = VoicePresets.MANUAL
        }
    }

    override fun postPitch(pitch: Float) {
        val clamped = Pitch.clamp(pitch)
        synchronized(pendingLock) {
            pendingPitch?.cancel()
            pendingPitch = writeScope.launch {
                delay(MANUAL_PITCH_DEBOUNCE_MS)
                writeMutex.withLock {
                    ensureActive()
                    persistPitch(clamped)
                }
            }
        }
    }

    companion object {

        const val MANUAL_PITCH_DEBOUNCE_MS = 180L

        /** LoudnessEnhancer gain ceiling, ~+6 dB (about 2x). */
        const val PREAMP_MAX_MB = 6000
    }
}
