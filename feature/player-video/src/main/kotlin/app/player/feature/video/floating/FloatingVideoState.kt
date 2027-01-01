package app.player.feature.video.floating

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** UI flags only; playback state stays in PlayerConnection / MediaSession. */
class FloatingVideoState {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Subtitle distance from the bottom, as a fraction of the video frame. */
    var subtitleBottom = 0.08f
        private set

    /** Aspect mode of the full-screen player when the window opened. */
    var aspectMode = 0
        private set

    /** Long side / short side of the player area, used by zoom and stretch. */
    var screenRatio = 16f / 9f
        private set

    private var returnRequested = false

    fun open(subtitleBottomFraction: Float, aspectMode: Int = 0, screenRatio: Float = 16f / 9f) {
        this.aspectMode = aspectMode
        this.screenRatio = screenRatio
        subtitleBottom = subtitleBottomFraction
        returnRequested = false
        _active.value = true
    }

    fun closed() { _active.value = false }

    fun requestReturn() { returnRequested = true }

    fun consumeReturnRequest(): Boolean = returnRequested.also { returnRequested = false }
}
