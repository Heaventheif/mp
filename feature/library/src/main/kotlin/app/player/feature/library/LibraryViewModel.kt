package app.player.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.core.model.FolderCount
import app.player.core.model.LibraryFeedItem
import app.player.core.model.UiMedia
import app.player.core.model.MediaPosition
import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.core.model.PlaybackQueueContext
import app.player.domain.MediaLibraryRepository
import app.player.domain.PlaybackHistoryRepository
import app.player.domain.StorageSettingsRepository
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

data class LibraryPlayRequest(
    val type: MediaType,
    val sort: SortField,
    val asc: Boolean,

    val index: Int,

    val startOver: Boolean = false,

    val displayItems: List<UiMedia>,

    val searching: Boolean,

    val browsePath: String?,
    val browseVolume: String?,

    val debouncedQuery: String
)

class LibraryViewModel(
    private val libraryRepo: MediaLibraryRepository,
    private val playbackStateRepo: PlaybackHistoryRepository,
    private val settings: StorageSettingsRepository,
    private val appScope: CoroutineScope,

    private val conn: PlayerConnection,

    // M9: pull-to-refresh clears the thumb decode-failure cache.
    private val thumbs: app.player.core.android.gates.ThumbGate? = null
) : ViewModel() {

    val scanning: StateFlow<Boolean> get() = libraryRepo.scanning

    fun sortFlow(type: MediaType): Flow<Pair<SortField, Boolean>> =
        settings.sortFlow(type)

    fun setSort(type: MediaType, field: SortField, asc: Boolean) {
        appScope.launch { settings.setSort(type, field, asc) }
    }

    fun folders(type: MediaType, showCopies: Boolean = true): Flow<List<FolderCount>> =
        libraryRepo.foldersFlow(type, showCopies)

    fun allFilesCount(type: MediaType, showCopies: Boolean = true): Flow<Int> =
        libraryRepo.allFilesCountFlow(type, showCopies)

    fun items(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String?,
        volume: String?,
        showCopies: Boolean
    ): Flow<List<LibraryFeedItem>> =
        libraryRepo.libraryFeedFlow(type, sort, asc, query, folder, volume, showCopies)
            .flowOn(Dispatchers.Default)

    fun positions(keys: List<String>): Flow<List<MediaPosition>> =
        playbackStateRepo.positionsFlow(keys)

    suspend fun folderItems(
        type: MediaType, sort: SortField, asc: Boolean, folder: String?, volume: String?
    ): List<UiMedia> =
        libraryRepo.libraryNow(type, sort, asc, null, folder, volume = volume, collapseCopies = true)

    suspend fun selectedMedia(
        type: MediaType, sort: SortField, asc: Boolean,
        visible: List<UiMedia>,
        selectedKeys: Set<String>,
        selectedFolders: Set<String>
    ): List<UiMedia> {
        val files = visible.filter { it.key in selectedKeys }
        val fromFolders = selectedFolders.flatMap { raw ->
            val query = folderSelectionQuery(parseBrowse(raw)) ?: return@flatMap emptyList()
            folderItems(type, sort, asc, query.first, query.second)
        }
        return (files + fromFolders).distinctBy { it.key }
    }

    fun playAt(request: LibraryPlayRequest, onQueued: (Boolean) -> Unit = {}) {
        val displayItems = request.displayItems
        if (request.index < 0 || request.index >= displayItems.size) return
        val type = request.type
        val sort = request.sort
        val asc = request.asc

        conn.launchDurable {
            // H6: queue exactly the displayed (already collapsed) list for audio and
            // video alike. The old code silently swapped the audio queue for the
            // file's folder, diverging from both the UI list and video behavior.
            val entities = displayItems
            val startIndex = request.index

            val context = PlaybackQueueContext.Library(
                type = type,
                sort = sort,
                asc = asc,
                folder = if (request.searching) null else request.browsePath,
                volume = if (!request.searching) request.browseVolume else null,
                query = if (request.searching) request.debouncedQuery else null
            )

            val ok = conn.playItems(entities, startIndex, context.encode(), request.startOver)
            // H6: report the accepted/rejected queue so the caller navigates only
            // after the player accepted it (no stuck black spinner screen).
            onQueued(ok)
        }
    }

    private val _refreshing = MutableStateFlow(false)

    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    fun refresh() {
        if (scanning.value || !_refreshing.compareAndSet(false, true)) return
        // M9: transient thumbnail decode failures must not survive a refresh.
        thumbs?.resetFailures()
        appScope.launch {
            try {
                libraryRepo.refresh()
            } finally {
                _refreshing.value = false
            }
        }
    }

    companion object {

        fun factory(
            libraryRepo: MediaLibraryRepository,
            playbackStateRepo: PlaybackHistoryRepository,
            settings: StorageSettingsRepository,
            appScope: CoroutineScope,
            conn: PlayerConnection,
            thumbs: app.player.core.android.gates.ThumbGate? = null
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LibraryViewModel(libraryRepo, playbackStateRepo, settings, appScope, conn, thumbs)
            }
        }
    }
}
