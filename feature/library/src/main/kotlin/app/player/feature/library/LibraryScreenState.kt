package app.player.feature.library

import app.player.core.model.MediaType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

class LibraryScreenState(
    private val _browse: MutableState<String?>,
    private val _searchOpen: MutableState<Boolean>,
    private val _query: MutableState<String>,
    private val _debounced: MutableState<String>,

    private val _selectedKeys: MutableState<Set<String>>,
    private val _selectedFolders: MutableState<Set<String>>
) {

    var browse: String? by _browse

    var searchOpen: Boolean by _searchOpen

    var query: String by _query

    var debounced: String by _debounced

    // Duplicate copies are always collapsed: the list is not user-toggleable any more.
    val showCopies: Boolean get() = false

    var selectedKeys: Set<String> by _selectedKeys

    var selectedFolders: Set<String> by _selectedFolders

    val selecting: Boolean get() = selectedKeys.isNotEmpty() || selectedFolders.isNotEmpty()

    fun toggleKey(key: String) {
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    fun toggleFolder(key: String) {
        selectedFolders = if (key in selectedFolders) selectedFolders - key else selectedFolders + key
    }

    fun clearSelection() {
        selectedKeys = emptySet()
        selectedFolders = emptySet()
    }

    val browseTarget: BrowseTarget? get() = parseBrowse(browse)

    val searching: Boolean get() = debounced.isNotEmpty()

    fun openFolder(volume: String?, folderPath: String) {
        clearSelection()
        browse = encodeBrowse(volume, folderPath)
    }

    fun closeFolder() {
        clearSelection()
        browse = null
    }

    fun closeSearch() {
        clearSelection()
        searchOpen = false
        query = ""
        debounced = ""
    }

    fun openSearch() {
        clearSelection()
        searchOpen = true
    }
}

@Composable
fun rememberLibraryScreenState(type: MediaType): LibraryScreenState {

    val browse = rememberSaveable(type) { mutableStateOf<String?>(null) }
    // M6: keyed by type so audio/video search state never leaks across tabs.
    val searchOpen = rememberSaveable(type) { mutableStateOf(false) }
    val query = rememberSaveable(type) { mutableStateOf("") }
    val debounced = rememberSaveable(type) { mutableStateOf("") }
    val setSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })
    val selectedKeys = rememberSaveable(type, stateSaver = setSaver) { mutableStateOf(emptySet<String>()) }
    val selectedFolders = rememberSaveable(type, stateSaver = setSaver) { mutableStateOf(emptySet<String>()) }
    // Keyed like its inputs: a reused composable switching type must not keep the
    // previous type's MutableState objects.
    val state = remember(type) {
        LibraryScreenState(browse, searchOpen, query, debounced, selectedKeys, selectedFolders)
    }

    LaunchedEffect(query.value) {
        delay(150)
        state.debounced = query.value.trim()
    }
    return state
}
