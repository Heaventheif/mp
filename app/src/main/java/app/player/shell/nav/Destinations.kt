package app.player.shell.nav

import androidx.compose.runtime.Composable
import app.player.core.model.MediaType
import app.player.feature.about.AboutScreenContent
import app.player.feature.audio.AudioFxScreen
import app.player.feature.audio.AudioPlayerScreen
import app.player.feature.history.HistoryScreen
import app.player.feature.library.LibraryScreen
import app.player.feature.library.LibraryShell
import app.player.feature.settings.SettingsScreen
import app.player.feature.video.VideoPlayerScreen

@Composable
fun ScreenContent(screen: Screen, shell: NavShell, deps: NavHostDeps) {
    when (screen) {
        Screen.AudioLibrary -> libraryScreen(type = MediaType.AUDIO, shell = shell, feature = deps.libraryFeature.value)
        Screen.VideoLibrary -> libraryScreen(type = MediaType.VIDEO, shell = shell, feature = deps.libraryFeature.value)
        Screen.History -> {
            val feature = deps.historyFeature.value
            HistoryScreen(
                conn = shell.conn,
                onOpenPlayer = shell::openPlayer,
                onMenu = shell.onMenu,
                onMessage = shell.onMessage,
                onDelete = shell.onDelete,
                onShare = shell.onShare,
                onRename = shell.onRename,
                feature = feature
            )
        }
        Screen.Settings -> SettingsScreen(
            feature = deps.settingsFeature.value,
            onMenu = shell.onMenu,
            onMessage = shell.onMessageRes
        )
        Screen.AudioPlayer -> AudioPlayerScreen(
            conn = shell.conn,
            onBack = shell::navigateBack,
            onOpenEqualizer = { shell.backStack.push(Screen.AudioFx) },
            feature = deps.audioPlayerFeature.value
        )
        Screen.AudioFx -> AudioFxScreen(
            conn = shell.conn,
            onBack = shell::navigateBack,
            feature = deps.audioFxFeature.value
        )
        Screen.VideoPlayer -> VideoPlayerScreen(
            conn = shell.conn,
            onBack = shell::navigateBack,
            deps = deps.videoPlayerDeps.value,
            onMessage = shell.onMessageRes
        )
        Screen.About -> AboutScreenContent(
            onBack = shell::navigateBack,
            feature = deps.aboutFeature.value
        )
    }
}

private fun NavShell.openPlayer(mediaType: MediaType) {
    backStack.push(if (mediaType == MediaType.VIDEO) Screen.VideoPlayer else Screen.AudioPlayer)
}

private fun NavShell.navigateBack() {
    // A restored stack can hold only About: fall back to a root so back never dead-ends.
    if (!backStack.pop()) backStack.openRoot(Screen.VideoLibrary)
}

@Composable
private fun libraryScreen(type: MediaType, shell: NavShell, feature: app.player.feature.library.LibraryFeature) =
    LibraryScreen(
        type = type,
        conn = shell.conn,
        feature = feature,
        shell = LibraryShell(
            onOpenPlayer = shell::openPlayer,
            permissionGranted = shell.permissionGranted ?: false,
            onRegrant = shell.onRegrant,
            partialVideoAccess = shell.partialVideoAccess,
            onReselectVideos = shell.onReselectVideos,
            onMenu = shell.onMenu,
            onDelete = shell.onDelete,
            onShare = shell.onShare,
            onRename = shell.onRename,
            onMessage = shell.onMessage,
            onDeleteMany = shell.onDeleteMany,
            onShareMany = shell.onShareMany
        )
    )
