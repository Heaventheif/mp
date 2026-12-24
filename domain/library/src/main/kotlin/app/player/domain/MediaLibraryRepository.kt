package app.player.domain

import app.player.core.model.FolderCount
import app.player.core.model.LibraryFeedItem
import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.core.model.UiMedia
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow

interface MediaLibraryRepository {

    val scanning: StateFlow<Boolean>

    val lastScanErrors: StateFlow<List<String>>

    fun foldersFlow(type: MediaType, showCopies: Boolean = true): Flow<List<FolderCount>>

    fun allFilesCountFlow(type: MediaType, showCopies: Boolean = true): Flow<Int>

    fun libraryFlow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String? = null,
        folder: String? = null,
        volume: String? = null
    ): Flow<List<UiMedia>>

    suspend fun libraryNow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String? = null,
        folder: String? = null,
        volume: String? = null,
        // H6: collapse duplicate copies so queues match the collapsed UI list.
        collapseCopies: Boolean = false
    ): List<UiMedia>

    fun libraryFeedFlow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String? = null,
        folder: String? = null,
        volume: String? = null,
        showCopies: Boolean = false
    ): Flow<List<LibraryFeedItem>>

    suspend fun byKey(key: String): UiMedia?

    suspend fun byKeys(keys: List<String>): List<UiMedia>

    suspend fun dupGroup(key: String): List<UiMedia>

    suspend fun copyCounts(keys: List<String>): Map<String, Int>

    fun isPrimaryVolume(volume: String): Boolean

    suspend fun refresh()

    suspend fun removeSafTree(tree: String)
}
