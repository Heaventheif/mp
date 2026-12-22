package app.player.feature.history

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.domain.MediaLibraryRepository
import app.player.domain.PlaybackHistoryRepository
import app.player.core.android.gates.ThumbGate
import kotlinx.coroutines.CoroutineScope

class HistoryFeature(
    private val history: PlaybackHistoryRepository,
    private val appScope: CoroutineScope,
    val info: MediaLibraryRepository,
    val thumbs: ThumbGate
) {

    fun viewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer { HistoryViewModel(history, appScope) }
    }
}
