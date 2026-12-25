package app.player.playback.client

import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerSurfaceBinder internal constructor(

    private val controller: () -> MediaController?
) {

    private val surfaces = mutableListOf<PlayerView>()

    private val _cues = MutableStateFlow<List<SubtitleCue>>(emptyList())

    val cues: StateFlow<List<SubtitleCue>> = _cues.asStateFlow()

    private val cueObserver = object : Player.Listener {

        override fun onCues(cueGroup: CueGroup) {
            _cues.value = cueGroup.cues.toSubtitleCues()
        }
    }

    internal fun onConnected(c: MediaController) {
        synchronized(this) {
            surfaces.forEach { v -> v.player = c }
            runCatching { c.addListener(cueObserver) }
        }
    }

    internal fun onDisconnected(c: MediaController) {
        synchronized(this) {
            surfaces.forEach { v -> if (v.player === c) v.player = null }
            runCatching { c.removeListener(cueObserver) }
            // Never leave stale subtitle text frozen across a controller reconnect.
            _cues.value = emptyList()

        }
    }

    fun attachSurface(view: PlayerView) {
        controller()?.let { view.player = it }
        synchronized(this) { if (view !in surfaces) surfaces += view }
    }

    fun detachSurface(view: PlayerView) {
        if (view.player != null) view.player = null
        synchronized(this) { surfaces -= view }
    }

    fun currentPositionMs(): Long = controller()?.currentPosition ?: 0L

    fun isPlayingNow(): Boolean = controller()?.isPlaying ?: false
}
