package app.player.ui.common

fun shouldShowIntro(introShown: Boolean, anyMediaPermissionGranted: Boolean): Boolean =
    !introShown && !anyMediaPermissionGranted

fun settingsResultAction(
    allFilesAccessGranted: Boolean,
    scopedFallback: Array<String>
): Boolean = !allFilesAccessGranted && scopedFallback.isNotEmpty()

/** After one denied request with no rationale left, only the app settings page can grant it. */
fun permanentlyDenied(requestedBefore: Boolean, anyMediaGranted: Boolean, rationaleShown: Boolean): Boolean =
    requestedBefore && !anyMediaGranted && !rationaleShown
