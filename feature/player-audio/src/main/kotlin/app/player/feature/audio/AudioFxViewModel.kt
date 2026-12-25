package app.player.feature.audio

import kotlinx.coroutines.sync.withLock
import android.os.Bundle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.player.core.model.AudioFxState
import app.player.core.model.EqualizerInfo
import app.player.domain.AudioFxRepository
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class AudioFxViewModel internal constructor(
    private val awaitConnected: suspend () -> Unit,
    private val equalizerInfo: suspend () -> Bundle?,
    private val currentKey: StateFlow<String?>,
    private val isConnected: StateFlow<Boolean>,
    private val isPlaying: StateFlow<Boolean>,
    private val setPitch: (Float) -> Unit,
    private val retryNativeEngine: () -> Unit = {},
    private val audioFxStore: AudioFxRepository,
    private val appScope: CoroutineScope,
    private val connectTimeoutMs: Long,
    private val refreshIntervalMs: Long
) : ViewModel() {

    constructor(
        conn: PlayerConnection,
        audioFxStore: AudioFxRepository,
        appScope: CoroutineScope
    ) : this(
        awaitConnected = { conn.awaitConnected() },
        equalizerInfo = { conn.equalizerInfo() },
        currentKey = conn.currentKey,
        isConnected = conn.isConnected,
        isPlaying = conn.isPlaying,
        // Live-only: this VM persists pitch through persist() (single writer).
        setPitch = { conn.setPitchLive(it) },
        retryNativeEngine = { conn.retryNativeVoiceEngine() },
        audioFxStore = audioFxStore,
        appScope = appScope,
        connectTimeoutMs = CONNECT_TIMEOUT_MS,
        refreshIntervalMs = EQ_REFRESH_INTERVAL_MS
    )

    data class UiState(

        val local: AudioFxState? = null,

        // Immutable, Compose-stable snapshot (M5) instead of a raw Bundle.
        val eqInfo: EqualizerInfo? = null,

        val eqRetrying: Boolean = true,

        // Bumped whenever a native-engine retry was requested; lets the screen
        // show feedback and the watcher refresh eqInfo even while paused.
        val nativeRetryTick: Long = 0L
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    // Written from Main and appScope; volatile for cross-thread visibility.
    @Volatile private var loadedState: AudioFxState? = null

    // Serializes read-merge-write so concurrent persists cannot overwrite each other.
    private val writeMutex = kotlinx.coroutines.sync.Mutex()

    // Bumped on every native-engine retry request; the eqInfo watcher wakes
    // immediately and refreshes even while paused.
    private val nativeRetryTick = MutableStateFlow(0L)

    private companion object {
        /** Wait slice before retrying a not-yet-connected player. */
        const val CONNECT_TIMEOUT_MS = 10_000L

        /** Slow eqInfo refresh cadence after the band layout is known. */
        const val EQ_REFRESH_INTERVAL_MS = 1_500L
    }

    init {
        loadSavedState()
        watchEqualizerInfo()
    }

    private fun loadSavedState() {
        viewModelScope.launch {
            val s = audioFxStore.flow.first()
            loadedState = s
            _ui.update { it.copy(local = s) }
        }
    }

    private fun watchEqualizerInfo() {
        viewModelScope.launch {
            watch@ while (isActive) {
                _ui.update { it.copy(eqRetrying = true) }

                // A timeout starts another wait. It must not end monitoring: a
                // player can connect after the first timeout in this VM's lifetime.
                while (isActive) {
                    if (withTimeoutOrNull(connectTimeoutMs) { awaitConnected() } != null) break
                }
                if (!isActive) return@launch

                // Fast retry phase: the Equalizer attaches once the audio session
                // exists, so poll quickly until the band layout is available.
                var attempts = 0
                var lostConnection = false
                while (attempts < 33 && isActive) {
                    val info = parseEqualizerInfo(equalizerInfo())
                    _ui.update { it.copy(eqInfo = info) }
                    if (info?.freqs != null) {
                        break
                    }
                    if (info == null &&
                        withTimeoutOrNull(connectTimeoutMs) { awaitConnected() } == null
                    ) {
                        lostConnection = true
                        break
                    }
                    attempts++
                    delay(300)
                }
                if (!isActive) return@launch
                if (lostConnection) continue@watch
                _ui.update { it.copy(eqRetrying = false) }

                // Slow refresh phase: refresh while playing, but skip IPC while
                // disconnected or idle with no media key change. A key change
                // refreshes immediately. A connection timeout restarts the wait.
                var lastKey = currentKey.value
                var lastRetryTick = nativeRetryTick.value
                while (isActive) {
                    if (!isConnected.value) {
                        if (withTimeoutOrNull(connectTimeoutMs) { awaitConnected() } == null) {
                            break
                        }
                    }
                    val retryTick = nativeRetryTick.value
                    val retryChanged = retryTick != lastRetryTick
                    lastRetryTick = retryTick
                    val keyChanged = currentKey.value != lastKey
                    lastKey = currentKey.value
                    if (retryChanged) _ui.update { it.copy(nativeRetryTick = retryTick) }
                    if (!keyChanged && !retryChanged) {
                        // Sleep one slice, but wake as soon as a native retry is
                        // requested so the banner refreshes even while paused.
                        withTimeoutOrNull(refreshIntervalMs) {
                            nativeRetryTick.first { it > retryTick }
                        }
                    }
                    if (!isConnected.value) continue
                    if (!keyChanged && !isPlaying.value && !retryChanged) continue

                    val info = parseEqualizerInfo(equalizerInfo())
                    // A transient null (controller reconnecting) must not clear a
                    // working snapshot.
                    if (info != null) _ui.update { it.copy(eqInfo = info) }
                }
            }
        }
    }

    // Persist jobs run strictly in submission order: each waits for the
    // previous one before taking writeMutex, so concurrent appScope launches
    // cannot reorder writes on Dispatchers.Default.
    @Volatile private var persistTail: kotlinx.coroutines.Job? = null

    private fun enqueuePersist(block: suspend () -> Unit) {
        val prev = persistTail
        val job = appScope.launch {
            prev?.join()
            writeMutex.withLock { block() }
        }
        persistTail = job
    }

    fun updateNow(new: AudioFxState) {
        _ui.update { it.copy(local = new) }
        enqueuePersist {
            audioFxStore.set(new)
            loadedState = new
        }
    }

    fun persist() {
        val current = _ui.value.local ?: return
        enqueuePersist {
            val base = loadedState
            val merged = if (base != null) {
                mergeExternalAudioFx(current, base, audioFxStore.flow.first())
            } else {
                current
            }
            audioFxStore.set(merged)
            loadedState = merged
        }
    }

    fun edit(transform: (AudioFxState) -> AudioFxState) {
        val cur = _ui.value.local ?: return
        _ui.update { it.copy(local = transform(cur)) }
    }

    fun setPitchLive(pitch: Float) {
        setPitch(pitch)
    }

    /**
     * Retries the native voice engine now (clears the in-process crash marker)
     * and forces an eqInfo refresh even while paused, so the availability
     * banner updates right away.
     */
    fun retryNativeVoiceEngine() {
        nativeRetryTick.value += 1L
        retryNativeEngine()
    }

    fun clearRetryFeedback() {
        _ui.update { it.copy(nativeRetryTick = 0L) }
    }
}
