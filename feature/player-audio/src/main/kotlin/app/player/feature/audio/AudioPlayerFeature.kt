package app.player.feature.audio

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.core.android.gates.ThumbGate
import app.player.domain.MediaLibraryRepository
import app.player.playback.client.PlayerConnection

class AudioPlayerFeature(
    val info: MediaLibraryRepository,
    val thumbs: ThumbGate
) {

    fun viewModelFactory(conn: PlayerConnection): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            AudioPlayerViewModel(conn, info)
        }
    }
}
