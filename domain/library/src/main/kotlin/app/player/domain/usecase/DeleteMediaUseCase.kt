package app.player.domain.usecase

import app.player.core.model.UiMedia
import app.player.domain.MediaFileGateway

class DeleteMediaUseCase(
    private val files: MediaFileGateway
) {

    fun deletePathHint(entity: UiMedia): String {
        val folder = if (entity.folderPath.isNotBlank())
            "${entity.folderPath}/${entity.displayName}"
        else entity.displayName
        return if (entity.volume.isNotBlank()) "${entity.volume}: $folder" else folder
    }

    fun hiddenCopies(showCopies: Boolean, involvedCopyCounts: List<Int>): Boolean =
        !showCopies && involvedCopyCounts.any { it > 1 }

    suspend fun cleanupAfterDelete(key: String) {
        // Fix 2 (review): single atomic gateway op; no orphaned playback state
        // can survive a failure/cancellation between the two deletes.
        files.deleteMediaAndPlaybackState(key)
    }

    suspend fun byKey(key: String): UiMedia? = files.byKey(key)

    suspend fun byKeys(keys: List<String>): List<UiMedia> = files.byKeys(keys)
}
