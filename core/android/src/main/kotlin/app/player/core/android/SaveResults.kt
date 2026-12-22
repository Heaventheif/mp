package app.player.core.android

import android.net.Uri

enum class SaveLocation { BESIDE_VIDEO, DOWNLOADS, CACHE }

sealed class SaveResult {

    data class Saved(val uri: Uri, val displayName: String, val location: SaveLocation) : SaveResult()

    data class NeedsFolder(val hint: Uri?) : SaveResult()
}
