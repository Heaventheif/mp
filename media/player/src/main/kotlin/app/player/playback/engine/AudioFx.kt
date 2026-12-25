package app.player.playback.engine

import app.player.core.suspendCatching
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Player
import app.player.core.model.AudioFxPresets
import app.player.core.model.AudioFxState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import app.player.playback.client.EXTRA_MEDIA_TYPE
import app.player.media.dsp.PitchShiftNative

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioFx(
    private val player: SeekFallbackPlayer,

    private val params: PlaybackParamsAuthority,
    scope: CoroutineScope,
    stateFlow: Flow<AudioFxState>,
    private val onActiveChanged: (Boolean) -> Unit
) : Player.Listener {

    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null
    private var preamp: LoudnessEnhancer? = null

    @Volatile
    private var state = AudioFxState()

    @Volatile
    private var stateKnown = false

    internal fun knownState(): AudioFxState? = state.takeIf { stateKnown }

    private fun pushStateUpdate(s: AudioFxState, reportPitch: Boolean) {
        state = s
        stateKnown = true
        apply()
        if (reportPitch) {
            params.onAudioFxPitch(s.effectivePitch)
        }
    }

    internal fun adoptSnapshotAfterRebind(s: AudioFxState) {
        pushStateUpdate(s, reportPitch = true)
    }

    private val job = scope.launch(Dispatchers.Main.immediate) {
        stateFlow.collect {

            pushStateUpdate(it, reportPitch = true)
        }
    }

    init {
        player.addListener(this)
        attach(player.exoPlayer.audioSessionId)
    }

    fun destroy() {
        job.cancel()
        player.removeListener(this)
        release()
    }

    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
        apply()
    }

    override fun onAudioSessionIdChanged(sessionId: Int) {
        release()
        attach(sessionId)
    }

    private fun attach(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        eq = suspendCatching { Equalizer(0, sessionId) }.getOrNull()
        bass = suspendCatching { BassBoost(0, sessionId) }.getOrNull()
        virt = suspendCatching { Virtualizer(0, sessionId) }.getOrNull()
        preamp = suspendCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        apply()
    }

    private fun release() {
        suspendCatching { eq?.release() }
        suspendCatching { bass?.release() }
        suspendCatching { virt?.release() }
        suspendCatching { preamp?.release() }
        eq = null
        bass = null
        virt = null
        preamp = null
    }

    private fun apply() {
        val s = state
        val isVideo = player.currentMediaItem?.mediaMetadata
            ?.extras?.getInt(EXTRA_MEDIA_TYPE) == 1

        // Master bypass: voice params and every audio effect are disabled when off.
        val voice = if (isVideo || !s.enabled) null else s.voiceParams()
        // Push the matching pitch in the same step so voice and pitch stay paired.
        if (isVideo) {
            player.pitchProcessor.setVoiceParams(voice)
        } else {
            player.pitchProcessor.setVoiceAndPitch(voice, s.effectivePitch)
        }

        eq?.let { e ->
            suspendCatching {
                val range = e.bandLevelRange
                val min = range[0].toInt()
                val max = range[1].toInt()
                val levels = if (s.enabled) {
                    AudioFxPresets.clampedToRange(computeBandLevels(e, s), min, max)
                } else IntArray(e.numberOfBands.toInt())
                for (i in levels.indices) {
                    suspendCatching { e.setBandLevel(i.toShort(), levels[i].toShort()) }
                }
                suspendCatching { e.enabled = s.enabled && levels.any { it != 0 } }
            }
        }
        bass?.let { b ->
            suspendCatching {
                if (b.strengthSupported) {
                    b.setStrength((if (s.enabled) s.bass else 0).coerceIn(0, 1000).toShort())
                    b.enabled = s.enabled && s.bass > 0
                }
            }
        }
        virt?.let { v ->
            suspendCatching {
                if (v.strengthSupported) {
                    v.setStrength((if (s.enabled) s.virt else 0).coerceIn(0, 1000).toShort())
                    v.enabled = s.enabled && s.virt > 0
                }
            }
        }
        preamp?.let { p ->
            suspendCatching {
                p.setTargetGain((if (s.enabled) s.preamp else 0).coerceIn(0, PREAMP_MAX_MB))
                p.enabled = s.enabled && s.preamp > 0
            }
        }

        if (stateKnown) onActiveChanged(s.isActiveFor(isVideo))
    }

    private companion object {
        const val PREAMP_MAX_MB = 6000
    }

    private fun computeBandLevels(e: Equalizer, s: AudioFxState): IntArray {
        val n = e.numberOfBands.toInt()
        if (n == 0) return IntArray(0)
        val freqs = IntArray(n) { e.getCenterFreq(it.toShort()) / 1000 }
        return when (s.preset) {
            "custom" ->
                if (s.customBands.size == n) s.customBands.toIntArray()
                else IntArray(n)
            else -> AudioFxPresets.interpolatedBands(s.preset, freqs)
        }
    }

    fun equalizerInfo(): Bundle {
        player.pitchProcessor.clearStaleFallback()
        // Report the real fallback state even before the processor has
        // configured: without the native library the Sonic fallback is certain.
        val voiceFallback = resolvedVoiceFallback(
            player.pitchProcessor.fallback,
            PitchShiftNative.available
        )
        val base = Bundle().apply {
            putBoolean("voiceFallback", voiceFallback != null)
            putString("voiceFallbackReason", voiceFallback)
        }
        val e = eq ?: return base
        return suspendCatching {
            val n = e.numberOfBands.toInt()
            val freqs = FloatArray(n) { e.getCenterFreq(it.toShort()) / 1000f }
            val range = e.bandLevelRange
            Bundle().apply {
                putFloatArray("freqs", freqs)
                putIntArray("range", intArrayOf(range[0].toInt(), range[1].toInt()))
                putBoolean("bassSupported", bass?.strengthSupported == true)
                putBoolean("virtSupported", virt?.strengthSupported == true)
                putBoolean("preampSupported", preamp != null)
                putBoolean("voiceFallback", voiceFallback != null)
                putString("voiceFallbackReason", voiceFallback)
            }
        }.getOrNull() ?: base
    }
}
