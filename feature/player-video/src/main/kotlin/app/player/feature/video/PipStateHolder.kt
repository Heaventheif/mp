package app.player.feature.video

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PipStateHolder {

    companion object {
        const val MIN_ASPECT = 0.42f
        const val MAX_ASPECT = 2.38f

        fun clampAspect(value: Float): Float =
            if (value.isNaN() || value <= 0f) 16f / 9f else value.coerceIn(MIN_ASPECT, MAX_ASPECT)
    }

    private val _inPip = MutableStateFlow(false)

    val inPip: StateFlow<Boolean> = _inPip.asStateFlow()

    fun setInPip(value: Boolean) {
        _inPip.value = value
    }

    @Volatile
    var videoActive = false

    @Volatile
    var aspect: Float = 16f / 9f
}
