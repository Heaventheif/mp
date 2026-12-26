package app.player.shell.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import app.player.shell.AppMessagesHostContent
import app.player.shell.AppMessagesState
import app.player.shell.MediaActionsCoordinator
import app.player.shell.AppPermissionsState
import app.player.ui.common.SkeletonList
import app.player.shell.drawer.AppDrawer
import app.player.shell.mini.MiniPlayerBar
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class NavEntryViewModelStoreOwner(
    override val viewModelStore: ViewModelStore
) : ViewModelStoreOwner

// Retained in the activity ViewModelStore so entry ViewModels survive configuration
// changes but are cleared as soon as their navigation entry leaves the back stack.
internal class NavEntryViewModelHolder : ViewModel() {
    private val owners = LinkedHashMap<String, NavEntryViewModelStoreOwner>()

    fun owner(key: String): ViewModelStoreOwner =
        owners.getOrPut(key) { NavEntryViewModelStoreOwner(ViewModelStore()) }

    fun retain(activeKeys: Set<String>) {
        val iterator = owners.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeKeys) {
                entry.value.viewModelStore.clear()
                iterator.remove()
            }
        }
    }

    override fun onCleared() {
        owners.values.forEach { it.viewModelStore.clear() }
        owners.clear()
    }
}

@Composable
fun AppNavHost(
    backStack: AppBackStack,
    conn: PlayerConnection,
    deps: NavHostDeps,
    permissions: AppPermissionsState,
    actions: MediaActionsCoordinator,
    messages: AppMessagesState,
    // H7: true while an external VIEW/SEND request is still being accepted; the
    // auto-stop effect must not kill that pre-existing/restored item on the frames
    // before AppRoot pushes the player screen.
    externalPlayPending: Boolean = false
) {
    val entryViewModelHolder: NavEntryViewModelHolder = viewModel()
    val scope = rememberCoroutineScope()

    val drawerState = rememberDrawerState(DrawerValue.Closed)

    // Memoized so the remember key below stays stable across recompositions
    // (a local function reference ::openDrawer would create a new NavShell each time).
    val openDrawer = remember(scope, drawerState) {
        { scope.launch { drawerState.open() }; Unit }
    }

    val hasItem by conn.hasItem.collectAsStateWithLifecycle()
    val mediaType by conn.mediaType.collectAsStateWithLifecycle()
    val videoOpenPending by conn.videoOpenPending.collectAsStateWithLifecycle()

    // Null until the stored preference loads, so cold start or recreation cannot
    // mistake the default value for an explicit "background audio off".
    val videoBackgroundAudio by deps.rootHost.videoBackgroundAudio
        .collectAsStateWithLifecycle(initialValue = null)
    val showMini = hasItem &&
        !backStack.isFullScreenPlayer() &&
        (mediaType == 0 || videoBackgroundAudio == true)

    val screen = backStack.current

    // Turning background video off while a video plays on another screen must not
    // leave audio playing with no visible video. A fresh play request (queue set,
    // navigation not pushed yet) is exempt until the player screen opens.
    LaunchedEffect(
        videoBackgroundAudio, screen, mediaType, hasItem, externalPlayPending, videoOpenPending
    ) {
        if (!externalPlayPending && !videoOpenPending && videoBackgroundAudio == false &&
            hasItem && mediaType == 1 && screen !is Screen.VideoPlayer
        ) {
            conn.stopPlayback()
        }
    }
    // Clear the pending marker once the player screen owns the video item, or
    // after a short grace period when no navigation follows (failed/rejected
    // requests clear it in PlayerConnection).
    LaunchedEffect(videoOpenPending, screen) {
        if (!videoOpenPending) return@LaunchedEffect
        if (screen is Screen.VideoPlayer) {
            conn.clearVideoOpenPending()
        } else {
            delay(2_000)
            conn.clearVideoOpenPending()
        }
    }
    val activeEntryKeys = backStack.stack.mapIndexed { index, entry ->
        "$index:${entry.key()}"
    }.toSet()
    val currentEntryKey = "${backStack.stack.lastIndex}:${screen.key()}"
    val entryOwner = remember(currentEntryKey) { entryViewModelHolder.owner(currentEntryKey) }
    SideEffect { entryViewModelHolder.retain(activeEntryKeys) }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = screen !is Screen.VideoPlayer,
        drawerContent = {
            AppDrawer(current = screen, onSelect = { selected ->

                if (screen is Screen.VideoPlayer && videoBackgroundAudio == false) conn.stopPlayback()
                backStack.selectDrawerDestination(selected)
                if (selected is Screen.AudioLibrary) {

                    deps.appScope.launch { deps.rootHost.setLastSection("audio") }
                }
                if (selected is Screen.VideoLibrary) {
                    deps.appScope.launch { deps.rootHost.setLastSection("video") }
                }
                scope.launch { drawerState.close() }
            })
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { AppMessagesHostContent(messages) },
            bottomBar = {
                if (showMini) {
                    MiniPlayerBar(
                        conn = conn,
                        onClick = {
                            backStack.push(
                                if (mediaType == 1) Screen.VideoPlayer else Screen.AudioPlayer
                            )
                        }
                    )
                }
            }
        ) { padding ->

            val stateHolder = rememberSaveableStateHolder()
            // Drop saved UI state of popped entries so the holder does not grow forever.
            val previouslyActive = remember { mutableSetOf<String>() }
            SideEffect {
                (previouslyActive - activeEntryKeys).forEach { stateHolder.removeState(it) }
                previouslyActive.clear()
                previouslyActive.addAll(activeEntryKeys)
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (screen is Screen.VideoPlayer) Modifier
                        else Modifier.padding(padding)
                    )
            ) {
                stateHolder.SaveableStateProvider(currentEntryKey) {
                    CompositionLocalProvider(LocalViewModelStoreOwner provides entryOwner) {
                        val permissionGranted = when (screen) {
                            Screen.AudioLibrary -> permissions.audioPermGranted
                            Screen.VideoLibrary -> permissions.videoPermGranted
                            else -> null
                        }
                        val showPartialAccess =
                            screen == Screen.VideoLibrary && permissions.partialVideoAccess
                        val shell = remember(actions, deps, permissions, openDrawer, messages, permissionGranted, showPartialAccess) { NavShell(
                            conn = conn,
                            backStack = backStack,
                            permissionGranted = permissionGranted,
                            onRegrant = { permissions.requestPermissions() },
                            partialVideoAccess = showPartialAccess,
                            onReselectVideos = { permissions.reselectVideos() },
                            onMenu = openDrawer,
                            onMessage = { messages.showMessage(it) },

                            onMessageRes = { res -> messages.showMessage(res) },
                            onDelete = { entity, hiddenCopies ->

                                val path = deps.deleteMedia.deletePathHint(entity)
                                actions.onDeleteRequested(entity, path, hiddenCopies)
                            },
                            onShare = { actions.share(it) },
                            onRename = { actions.onRenameRequested(it) },
                            onDeleteMany = { items, hiddenCopies -> actions.onDeleteManyRequested(items, hiddenCopies) },
                            onShareMany = { actions.shareMany(it) }
                        ) }
                        val waitingForPermDecision = !permissions.permReady &&
                            screen.showsSkeletonWhilePermPending()
                        if (waitingForPermDecision) {
                            SkeletonList()
                        } else {
                            ScreenContent(screen, shell, deps)
                        }
                    }
                }
            }
        }
    }
}
