package app.player.ui.common

fun shouldShowIntro(introShown: Boolean, anyMediaPermissionGranted: Boolean): Boolean =
    !introShown && !anyMediaPermissionGranted

fun settingsResultAction(
    allFilesAccessGranted: Boolean,
    scopedFallback: Array<String>
): Boolean = !allFilesAccessGranted && scopedFallback.isNotEmpty()
