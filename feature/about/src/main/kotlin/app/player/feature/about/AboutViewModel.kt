package app.player.feature.about

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AboutUiState(
    val appName: String = "",
    val versionName: String = ""
)

class AboutViewModel(

    private val packageInfo: PackageInfoReader,

    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val _state = MutableStateFlow(AboutUiState())
    val state: StateFlow<AboutUiState> = _state.asStateFlow()

    fun load() {
        if (_state.value.versionName.isNotEmpty()) return
        viewModelScope.launch {
            _state.value = withContext(io) { packageInfo.read() }
        }
    }
}

fun interface PackageInfoReader {

    fun read(): AboutUiState
}
