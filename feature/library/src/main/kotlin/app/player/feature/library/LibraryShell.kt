package app.player.feature.library

import app.player.core.model.UiMedia
import app.player.core.model.MediaType

data class LibraryShell(

    val onOpenPlayer: (MediaType) -> Unit,

    val permissionGranted: Boolean = false,
    val onRegrant: () -> Unit = {},
    val partialVideoAccess: Boolean = false,
    val onReselectVideos: () -> Unit = {},
    val onMenu: () -> Unit = {},
    val onDelete: (UiMedia, hiddenCopies: Boolean) -> Unit = { _, _ -> },
    val onShare: (UiMedia) -> Unit = {},
    val onRename: (UiMedia) -> Unit = {},
    val onMessage: (String) -> Unit = {},
    val onDeleteMany: (List<UiMedia>, hiddenCopies: Boolean) -> Unit = { _, _ -> },
    val onShareMany: (List<UiMedia>) -> Unit = {}
)
