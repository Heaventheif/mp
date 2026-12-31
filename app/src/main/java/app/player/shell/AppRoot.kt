package app.player.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.player.core.model.ExternalPlayResult
import app.player.core.android.StorageAccessChecker
import app.player.R
import app.player.shell.contracts.RootContainer
import app.player.core.suspendCatching
import app.player.shell.AppPermissionsIntroDialog
import app.player.shell.rememberAppPermissionsState
import app.player.shell.nav.AppBackStack
import app.player.shell.nav.AppNavHost
import app.player.shell.nav.Screen

/** A newer external intent replaces the nonce; never clear that newer request. */
internal fun shouldClearExternalPlay(
    currentNonce: Long?,
    requestNonce: Long,
    connected: Boolean,
    jobCancelled: Boolean
): Boolean = !jobCancelled && connected && currentNonce == requestNonce

@Composable
fun AppRoot(
    backStack: AppBackStack,
    externalPlay: androidx.compose.runtime.MutableState<ExternalPlay?>,

    container: RootContainer
) {

    val context = LocalContext.current

    val conn = remember {
        // Coming back from the floating window: show the player before the nav host
        // could treat the video as playing off-screen.
        if (container.floatingState.consumeReturnRequest() && backStack.current != Screen.VideoPlayer) {
            backStack.push(Screen.VideoPlayer)
        }
        container.acquireUiConnection()
    }

    val mediaActions = container.mediaActionsGate()

    LaunchedEffect(conn) { suspendCatching { conn.connect() } }
    DisposableEffect(conn) {
        onDispose { container.releaseUiConnection() }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, conn) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    conn.setUiVisible(true)
                    // The activity is visible again: the video goes back to the full player.
                    if (container.floatingState.active.value) {
                        app.player.feature.video.floating.FloatingVideoService.stop(context)
                    }
                    // A surviving activity never re-reads the request; do not let it go stale.
                    container.floatingState.consumeReturnRequest()
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> conn.setUiVisible(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    androidx.activity.compose.BackHandler(enabled = backStack.depth > 1) {
        backStack.pop()
    }

    val permissions = rememberAppPermissionsState(
        container.rootPermissions, container.rootLibrary,
        container.appScope, container.rootDeferredScan
    )

    LaunchedEffect(Unit) {
        container.rootDeferredScan.onUiReady()
    }

    val messages = rememberAppMessagesState(
        conn, container.rootLibrary, container.rootTranscodeEvents,
        container.rootPrefsImportNotice, container.appLogger
    )

    val actions = rememberMediaItemActionsState(
        conn, mediaActions, messages,

        container.appScope,

        container.deleteMedia
    )

    val isConnected by conn.isConnected.collectAsStateWithLifecycle()
    // The launch job outlives this effect, so a newer request must cancel it.
    val externalPlayJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    LaunchedEffect(externalPlay.value, isConnected) {
        val request = externalPlay.value ?: return@LaunchedEffect
        externalPlayJob[0]?.cancel()

        val playable = when (val result = request.result) {

            ExternalPlayResult.RemoteBlocked -> {
                messages.showMessage(R.string.error_remote_media, request.name)
                externalPlay.value = null
                return@LaunchedEffect
            }

            ExternalPlayResult.Unknown -> {
                messages.showMessage(R.string.unsupported_file, request.name)
                externalPlay.value = null
                return@LaunchedEffect
            }

            ExternalPlayResult.NoAccess -> {
                messages.showMessage(R.string.error_access)
                if (!StorageAccessChecker.hasAnyMediaPermission(context)) {
                    permissions.requestPermissions()
                }
                externalPlay.value = null
                return@LaunchedEffect
            }

            is ExternalPlayResult.Playable -> result
        }

        val target = if (playable.type.isVideo) Screen.VideoPlayer else Screen.AudioPlayer

        while (backStack.isFullScreenPlayer() && backStack.current != target && backStack.depth > 1) {
            backStack.pop()
        }
        backStack.push(target)

        if (!isConnected) return@LaunchedEffect

        // Keep the request until the job ends: a cancelled job (torn-down
        // connection / activity recreation) leaves it pending for a retry; a
        // completed job clears it — accepted or rejected alike.
        val job = conn.launchDurable {

            val queue = container.rootExternalQueue.folderQueue(playable.type, request.uri, request.name)
            // A newer external intent may have replaced this request while the
            // queue lookup was running: never start the stale one.
            if (externalPlay.value?.nonce != request.nonce) return@launchDurable
            if (queue != null) {

                val context = app.player.domain.usecase.ResolveExternalPlayUseCase
                    .queueContext(playable.type, queue.folder, queue.volume)
                conn.playItems(queue.items, queue.index, context.encode())
            } else {
                conn.playSingle(request.uri, request.name, playable.type.code)
            }
        } ?: return@LaunchedEffect
        externalPlayJob[0] = job
        job.join()
        // Keep the request pending while disconnected or when the job was
        // cancelled (connection torn down / activity recreating — a later
        // connection may retry it). Clear it only after a completed job while
        // the connection is still live: an explicit rejection must clear the
        // request, otherwise externalPlayPending stays true forever.
        if (shouldClearExternalPlay(
                currentNonce = externalPlay.value?.nonce,
                requestNonce = request.nonce,
                connected = conn.isConnected.value,
                jobCancelled = job.isCancelled
            )
        ) {
            externalPlay.value = null
        }
    }

    val navDeps = remember(container) {
        app.player.shell.nav.NavHostDeps(
            rootHost = container.rootHost,
            appScope = container.appScope,
            deleteMedia = container.deleteMedia,
            videoPlayerDeps = lazy { container.videoPlayerDeps() },
            libraryFeature = lazy { container.libraryFeature },
            historyFeature = lazy { container.historyFeature },
            settingsFeature = lazy { container.settingsFeature },
            aboutFeature = lazy { container.aboutFeature },
            audioPlayerFeature = lazy { container.audioPlayerFeature },
            audioFxFeature = lazy { container.audioFxFeature }
        )
    }

    AppNavHost(
        backStack = backStack,
        conn = conn,
        deps = navDeps,
        permissions = permissions,
        actions = actions,
        messages = messages,
        externalPlayPending = externalPlay.value != null
    )

    MediaItemActionsDialogs(actions)

    AppMessagesDialogs(conn)

    AppPermissionsIntroDialog(permissions)
}
