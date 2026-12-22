package app.player.domain

import app.player.core.model.UiMedia

interface MediaFileGateway {

    suspend fun removeManyFromDb(keys: List<String>)

    suspend fun byKey(key: String): UiMedia?

    suspend fun byKeys(keys: List<String>): List<UiMedia>

    /**
     * Deletes the media row and its key-owned playback/video preference rows
     * atomically in the data layer.
     */
    suspend fun deleteMediaAndPlaybackState(key: String)
}
