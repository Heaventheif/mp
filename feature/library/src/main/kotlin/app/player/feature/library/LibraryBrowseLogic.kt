package app.player.feature.library

internal fun folderTitle(folderPath: String): String =
    folderPath.substringAfterLast('/').ifBlank { folderPath }

internal fun encodeBrowse(volume: String?, path: String): String =
    (volume ?: "") + "|" + path

internal fun parseBrowse(raw: String?): BrowseTarget? =
    raw?.let { r ->
        val idx = r.indexOf('|')
        if (idx >= 0) BrowseTarget(volume = r.substring(0, idx), path = r.substring(idx + 1))
        else BrowseTarget(volume = "", path = r)
    }

data class BrowseTarget(val volume: String, val path: String)

internal fun folderSelectionQuery(target: BrowseTarget?): Pair<String?, String?>? {
    if (target == null) return null
    if (target.volume.isEmpty() && target.path.isEmpty()) return null

    return target.path to target.volume.takeIf { it.isNotEmpty() }
}

internal fun browseFolderFilter(target: BrowseTarget?): String? = when {
    target == null -> null
    target.path.isNotEmpty() -> target.path
    target.volume.isNotEmpty() -> ""
    else -> null
}
