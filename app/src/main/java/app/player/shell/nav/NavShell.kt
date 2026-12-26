package app.player.shell.nav

import app.player.core.model.UiMedia
import app.player.playback.client.PlayerConnection

data class NavShell(
    val conn: PlayerConnection,
    val backStack: AppBackStack,

    val permissionGranted: Boolean? = null,
    val onRegrant: () -> Unit = {},
    val partialVideoAccess: Boolean = false,
    val onReselectVideos: () -> Unit = {},
    val onMenu: () -> Unit = {},
    val onMessage: (String) -> Unit = {},
    val onDelete: (UiMedia, hiddenCopies: Boolean) -> Unit = { _, _ -> },
    val onShare: (UiMedia) -> Unit = {},
    val onRename: (UiMedia) -> Unit = {},
    val onDeleteMany: (List<UiMedia>, hiddenCopies: Boolean) -> Unit = { _, _ -> },
    val onShareMany: (List<UiMedia>) -> Unit = {},

    val onMessageRes: (Int) -> Unit = {}
)
