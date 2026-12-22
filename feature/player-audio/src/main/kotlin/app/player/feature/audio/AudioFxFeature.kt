package app.player.feature.audio

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.domain.AudioFxRepository
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope

class AudioFxFeature(
    private val fxGate: AudioFxRepository,
    private val appScope: CoroutineScope
) {

    fun viewModelFactory(conn: PlayerConnection): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            AudioFxViewModel(conn, fxGate, appScope)
        }
    }
}
