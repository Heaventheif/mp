package app.player.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.player.core.model.LibraryFeedItem
import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.core.model.UiMedia
import app.player.ui.common.AppIcons
import app.player.ui.common.EmptyState
import app.player.ui.common.FileInfoDialog
import app.player.ui.common.LongPressSheet
import app.player.ui.common.MediaRow
import app.player.ui.common.SkeletonList
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    kotlinx.coroutines.FlowPreview::class

)
@Composable
fun LibraryScreen(
    type: MediaType,
    conn: PlayerConnection,
    feature: app.player.feature.library.LibraryFeature,
    shell: LibraryShell
) {
    val scope = rememberCoroutineScope()

    val vm: LibraryViewModel = viewModel(
        key = "library_${type.code}",
        factory = feature.viewModelFactory(conn)
    )

    val sortPair by remember(type) { vm.sortFlow(type) }
        .collectAsStateWithLifecycle(SortField.NAME to true)
    val sort = sortPair.first
    val asc = sortPair.second

    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val pullRefreshing by vm.refreshing.collectAsStateWithLifecycle()

    val state = rememberLibraryScreenState(type)

    val folders by remember(type, state.showCopies) {
        vm.folders(type, state.showCopies)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val allCount by remember(type, state.showCopies) {
        vm.allFilesCount(type, state.showCopies)
    }.collectAsStateWithLifecycle(initialValue = 0)

    val searching = state.searching

    val list by remember(type, sort, asc, state.debounced, state.browse, state.showCopies) {
        val target = if (searching) null else state.browseTarget
        // Folder list view does not use the item list: skip querying the whole library.
        if (state.browse == null && !searching) {
            kotlinx.coroutines.flow.flowOf(emptyList())
        } else vm.items(
            type, sort, asc,
            state.debounced.takeIf { it.isNotEmpty() },

            folder = browseFolderFilter(target),

            volume = target?.volume?.takeIf { it.isNotEmpty() },
            showCopies = state.showCopies
        )
    }.collectAsStateWithLifecycle(initialValue = null)

    val displayItems: List<LibraryFeedItem> = list ?: emptyList()
    val listLoading = list == null && (searching || state.browse != null)

    // U1: during the very first scan the root folder view would otherwise show an
    // "All files (0)" list that reads as an empty library. A scan in progress with
    // nothing indexed yet is a loading state, not an empty state.
    val firstScanLoading = libraryFirstScanLoading(
        browsing = state.browse != null,
        searching = searching,
        scanning = scanning,
        foldersEmpty = folders.isEmpty(),
        permissionGranted = shell.permissionGranted
    )

    val displayKeys = remember(displayItems) { displayItems.map { it.media.key } }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val visibleKeys by remember(listState, displayKeys) {
        androidx.compose.runtime.derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount == 0 || displayKeys.isEmpty()) emptyList()
            else {
                val first = (info.visibleItemsInfo.firstOrNull()?.index ?: 0) - 6
                val last = (info.visibleItemsInfo.lastOrNull()?.index ?: 0) + 6
                displayKeys.subList(
                    first.coerceIn(0, displayKeys.size),
                    (last + 1).coerceIn(0, displayKeys.size)
                )
            }
        }
    }

    val visibleKeyList by remember(listState, displayKeys) {
        snapshotFlow { visibleKeys.toList() }
            .debounce(100)
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val positionRows by remember(visibleKeyList) {
        vm.positions(visibleKeyList)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val positions = remember(positionRows) { positionRows.associate { it.mediaKey to it.positionMs } }

    var sheetItem by remember { mutableStateOf<UiMedia?>(null) }
    var infoItem by remember { mutableStateOf<UiMedia?>(null) }

    val selecting = state.selecting

    val foldersMode = state.browse == null && !searching
    val selectionCount = if (foldersMode) state.selectedFolders.size else state.selectedKeys.size
    val allFolderKeys = remember(folders) { folders.map { encodeBrowse(it.volume, it.folderPath) } }
    val allSelected = if (foldersMode) {
        allFolderKeys.isNotEmpty() && state.selectedFolders.containsAll(allFolderKeys)
    } else {
        displayItems.isNotEmpty() && displayItems.all { it.media.key in state.selectedKeys }
    }
    val selectionEmptyMsg = stringResource(R.string.selection_empty)

    suspend fun selectedMediaNow(): List<UiMedia> =
        vm.selectedMedia(
            type, sort, asc,
            visible = displayItems.map { it.media },
            selectedKeys = state.selectedKeys,
            selectedFolders = state.selectedFolders
        )

    fun playAt(index: Int, startOver: Boolean = false) {
        if (index < 0 || index >= displayItems.size) return
        val target = if (searching) null else state.browseTarget
        vm.playAt(
            LibraryPlayRequest(
                type = type,
                sort = sort,
                asc = asc,
                index = index,
                startOver = startOver,
                displayItems = displayItems.map { it.media },
                searching = searching,
                browsePath = browseFolderFilter(target),
                browseVolume = target?.volume?.takeIf { it.isNotEmpty() },
                debouncedQuery = state.debounced
            ),
            // H6: navigate only after the player accepted the queue; a rejected
            // request leaves the user on the library instead of a black screen.
            onQueued = { ok -> if (ok) shell.onOpenPlayer(type) }
        )
    }

    fun playEntity(entity: UiMedia, startOver: Boolean = false) {
        playAt(displayItems.indexOfFirst { it.media.key == entity.key }, startOver)
    }

    BackHandler(enabled = selecting || state.searchOpen || (state.browse != null && !searching)) {
        if (selecting) state.clearSelection()
        else if (state.searchOpen) state.closeSearch()
        else state.closeFolder()
    }

    Column(Modifier.fillMaxSize()) {

        if (selecting) {
            LibrarySelectionBar(
                count = selectionCount,
                allSelected = allSelected,
                onClose = { state.clearSelection() },
                onSelectAll = {
                    if (foldersMode) state.selectedFolders = allFolderKeys.toSet()
                    else state.selectedKeys = displayItems.map { it.media.key }.toSet()
                },
                onShare = {
                    scope.launch {
                        val items = selectedMediaNow()
                        if (items.isEmpty()) shell.onMessage(selectionEmptyMsg) else shell.onShareMany(items)
                        state.clearSelection()
                    }
                },
                onDelete = {
                    scope.launch {
                        val items = selectedMediaNow()
                        if (items.isEmpty()) shell.onMessage(selectionEmptyMsg)
                        else {

                            // Folder-selection mode: items are not in displayItems, so resolve copy counts.
                            val visibleCounts = displayItems.associate { it.media.key to it.copyCount }
                            val counts = if (state.showCopies) emptyList() else {
                                val missing = items.filter { it.key !in visibleCounts }.map { it.key }
                                val fetched = if (missing.isEmpty()) emptyMap()
                                else feature.libraryRepo.copyCounts(missing)
                                items.map { visibleCounts[it.key] ?: fetched[it.key] ?: 0 }
                            }
                            val hiddenCopies = feature.delete.hiddenCopies(state.showCopies, counts)
                            shell.onDeleteMany(items, hiddenCopies)
                        }
                        state.clearSelection()
                    }
                }
            )
        } else LibraryToolbar(
            type = type,
            state = state,
            sort = sort,
            asc = asc,
            // Pull-to-refresh already shows its own indicator.
            scanning = scanning && !pullRefreshing,
            permissionGranted = shell.permissionGranted,
            partialVideoAccess = shell.partialVideoAccess,
            onReselectVideos = shell.onReselectVideos,
            onRegrant = shell.onRegrant,
            onMenu = shell.onMenu,
            onSort = { field, newAsc ->

                vm.setSort(type, field, newAsc)
            }
        )

        PullToRefreshBox(
            isRefreshing = pullRefreshing,

            onRefresh = { vm.refresh() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when {

                listLoading -> SkeletonList()

                firstScanLoading -> SkeletonList()

                state.browse == null && !searching -> FolderListView(
                    libraryRepo = feature.libraryRepo,
                    folders = folders,
                    allCount = allCount,
                    onOpen = { volume, folder -> state.openFolder(volume, folder) },
                    selectedFolders = state.selectedFolders,
                    selectionMode = selecting,
                    onToggle = { state.toggleFolder(it) },
                    onLongClick = { state.toggleFolder(it) }
                )

                displayItems.isEmpty() && searching ->
                    EmptyState(
                        stringResource(R.string.no_results),
                        icon = AppIcons.Search
                    )

                displayItems.isEmpty() ->
                    EmptyState(
                        stringResource(if (!shell.permissionGranted) R.string.perm_denied_hint else R.string.no_media),
                        icon = if (type == MediaType.AUDIO) AppIcons.Music else AppIcons.Video
                    )

                else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    itemsIndexed(displayItems, key = { _, item -> item.media.key }) { index, (entity, dupCount) ->
                        MediaRow(
                        thumbLoader = feature.thumbs,
                            entity = entity,
                            progress = positions[entity.key]
                                ?.takeIf { entity.durationMs > 0 }
                                ?.let { (it.toFloat() / entity.durationMs).coerceIn(0f, 1f) },

                            dupCount = dupCount,

                            onDupClick = { infoItem = entity },
                            onClick = {
                                if (selecting) state.toggleKey(entity.key) else playAt(index)
                            },
                            onLongClick = {

                                if (selecting) state.toggleKey(entity.key) else sheetItem = entity
                            },
                            selectionMode = selecting,
                            selected = entity.key in state.selectedKeys
                        )
                    }
                }
            }
        }
    }

    sheetItem?.let { entity ->

        val hiddenCopies = feature.delete.hiddenCopies(
            state.showCopies,
            displayItems.filter { it.media.key == entity.key }.map { it.copyCount }
        )
        LongPressSheet(
            entity = entity,
            onDismiss = { sheetItem = null },
            onPlay = { playEntity(entity); sheetItem = null },
            onPlayFromStart = { playEntity(entity, startOver = true); sheetItem = null },
            onPlayNext = {
                sheetItem = null
                conn.launchDurable { conn.playNext(entity) }
            },
            onDelete = { shell.onDelete(entity, hiddenCopies); sheetItem = null },
            onInfo = { infoItem = entity; sheetItem = null },
            onShare = { shell.onShare(entity); sheetItem = null },
            onRename = { shell.onRename(entity); sheetItem = null },
            onSelect = { state.toggleKey(entity.key); sheetItem = null }
        )
    }

    infoItem?.let { entity ->

        FileInfoDialog(entity = entity, loadDuplicates = { feature.libraryRepo.dupGroup(it.key) }, onDismiss = { infoItem = null })
    }
}

@Composable
internal fun volumeLabel(volume: String, libraryRepo: app.player.domain.MediaLibraryRepository): String {
    return if (libraryRepo.isPrimaryVolume(volume)) stringResource(R.string.folder_root)
    else stringResource(R.string.volume_sd)
}

/**
 * U1: the root folder view is a LOADING state (not an empty library) while a scan
 * is running and nothing has been indexed yet. Only applied when the storage
 * permission is granted - without it the folder view must keep showing the
 * permission explanation instead of a skeleton.
 */
internal fun libraryFirstScanLoading(
    browsing: Boolean,
    searching: Boolean,
    scanning: Boolean,
    foldersEmpty: Boolean,
    permissionGranted: Boolean
): Boolean = !browsing && !searching && scanning && foldersEmpty && permissionGranted
