package app.player.feature.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.player.core.model.UiHistoryEntry
import app.player.domain.PlaybackHistoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HistoryViewModel(

    private val history: PlaybackHistoryRepository,

    private val appScope: CoroutineScope
) : ViewModel() {

    val entries: StateFlow<List<UiHistoryEntry>> = history.historyFlowUi()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun positions(keys: List<String>) = history.positionsFlow(keys)

    fun clearAll(onCleared: () -> Unit = {}) {
        appScope.launch {
            history.clearAll()
            withContext(Dispatchers.Main) { onCleared() }
        }
    }
}
