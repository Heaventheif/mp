package app.player.feature.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.player.core.model.UiMedia
import app.player.domain.MediaLibraryRepository
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AudioPlayerViewModel(
    private val conn: PlayerConnection,
    private val libraryRepo: MediaLibraryRepository
) : ViewModel() {

    data class UiState(

        val entity: UiMedia? = null,

        val abStartMs: Long = -1L,
        val abEndMs: Long = -1L
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var abLoop: Job? = null

    init {

        viewModelScope.launch {
            conn.currentKey.collectLatest { key ->

                abLoop?.cancel()
                _ui.update { it.copy(abStartMs = -1L, abEndMs = -1L) }
                val entity = key?.let { libraryRepo.byKey(it) }

                _ui.update { it.copy(entity = entity) }
            }
        }
    }

    fun markAbPoint(positionMs: Long) {
        val s = _ui.value
        when {
            s.abStartMs < 0 -> _ui.value = s.copy(abStartMs = positionMs)

            s.abEndMs < 0 -> if (positionMs > s.abStartMs + 500) {
                _ui.value = s.copy(abEndMs = positionMs)
            }

            else -> {
                _ui.value = s.copy(abStartMs = -1L, abEndMs = -1L)
            }
        }
        restartAbLoop()
    }

    private fun restartAbLoop() {
        abLoop?.cancel()
        val s = _ui.value
        if (s.abStartMs < 0 || s.abEndMs <= s.abStartMs) return
        abLoop = viewModelScope.launch {
            while (true) {
                delay(60)

                if (!conn.isConnected.value) continue
                val ended = conn.isEnded.value
                // Read the live controller position instead of the mirrored
                // state, which updates only every 500 ms and stops while the
                // UI is hidden. This keeps the loop working with the screen off.
                val posMs = conn.bridge.currentPositionMs()

                if (ended && conn.durationMs.value >= s.abEndMs) {
                    conn.seekTo(s.abStartMs)
                    // A-B loop must keep playing after the track end.
                    conn.play()
                } else if ((conn.isPlaying.value || posMs > s.abStartMs) && posMs >= s.abEndMs) {
                    conn.seekTo(s.abStartMs)
                }
            }
        }
    }
}
