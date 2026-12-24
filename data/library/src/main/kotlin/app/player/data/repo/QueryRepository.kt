package app.player.data.repo

import app.player.core.model.SortField

import app.player.core.suspendCatching
import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import app.player.core.model.FolderCount
import app.player.core.database.MediaDao
import app.player.core.database.MediaEntity
import app.player.core.database.MediaQueryBuilder
import app.player.core.android.StorageVolumeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class QueryRepository(
    private val mediaDao: MediaDao,
    private val resolver: ContentResolver
) {

    fun foldersFlow(type: Int, showCopies: Boolean = true): Flow<List<FolderCount>> =
        if (showCopies) mediaDao.folders(type) else mediaDao.foldersDistinct(type)

    fun allFilesCountFlow(type: Int, showCopies: Boolean = true): Flow<Int> =
        if (showCopies) mediaDao.allCount(type) else mediaDao.allCountDistinct(type)

    fun libraryFlow(
        type: Int,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String? = null,
        volume: String? = null
    ): Flow<List<MediaEntity>> =
        mediaDao.queryRaw(
            MediaQueryBuilder.libraryQuery(type, sort, asc, query, folder, volume)
        )

    suspend fun libraryNow(
        type: Int,
        sort: SortField,
        asc: Boolean,
        query: String? = null,
        folder: String? = null,
        volume: String? = null
    ): List<MediaEntity> =
        mediaDao.queryNow(
            MediaQueryBuilder.libraryQuery(type, sort, asc, query, folder, volume)
        )

    suspend fun byKey(key: String): MediaEntity? = mediaDao.byKey(key)

    suspend fun byKeys(keys: List<String>): List<MediaEntity> =
        if (keys.isEmpty()) emptyList()

        else keys.chunked(500).flatMap { mediaDao.byKeys(it) }

    data class FolderQueueResult(
        val items: List<MediaEntity>,
        val index: Int,
        val folder: String,
        val volume: String?
    )

    suspend fun folderQueue(
        type: Int,
        uri: Uri,
        displayName: String
    ): FolderQueueResult? =
        withContext(Dispatchers.IO) {
            suspendCatching {
                val direct = byKey(uri.toString())?.takeIf { it.type == type && it.available }
                val folder = direct?.folderPath ?: folderOfUri(uri, type) ?: return@suspendCatching null

                val volume = direct?.volume ?: volumeOfUri(uri)
                var list = libraryNow(type, SortField.NAME, true, null, folder, volume = volume)
                var idx = if (direct != null) list.indexOfFirst { it.key == direct.key }
                else list.indexOfFirst { it.displayName.equals(displayName, ignoreCase = true) }
                if (idx < 0 && direct == null && volume != null) {
                    list = libraryNow(type, SortField.NAME, true, null, folder, volume = null)
                    idx = list.indexOfFirst { it.displayName.equals(displayName, ignoreCase = true) }
                }
                if (idx < 0) return@suspendCatching null
                // H6: collapse duplicate copies so the queue matches the collapsed
                // UI list, keeping the tapped entity itself when it is a
                // non-primary copy of its group.
                val keep = list[idx]
                val hash = keep.contentHash?.takeIf { it.isNotEmpty() }
                list = collapseCopies(list, showCopies = false).map { it.first }
                idx = list.indexOfFirst { it.key == keep.key }
                if (idx < 0 && hash != null) {
                    val repIdx = list.indexOfFirst { it.contentHash == hash }
                    if (repIdx >= 0) {
                        list = list.toMutableList().also { it[repIdx] = keep }
                        idx = repIdx
                    } else {
                        list = listOf(keep)
                        idx = 0
                    }
                } else if (idx < 0) {
                    list = listOf(keep)
                    idx = 0
                }
                FolderQueueResult(list, idx, folder, volume)
            }.getOrNull()
        }

    private fun volumeOfUri(uri: Uri): String? {
        if (uri.authority == StorageVolumeHelper.EXTERNAL_STORAGE_AUTHORITY) {
            val prefix = suspendCatching { DocumentsContract.getDocumentId(uri).substringBefore(':') }
                .getOrNull() ?: return null
            return StorageVolumeHelper.volumeOfDocPrefix(prefix)
        }
        if (uri.authority == MediaStore.AUTHORITY && Build.VERSION.SDK_INT >= 29) {
            return StorageVolumeHelper.volumeOfMediaStoreUri(uri)
        }
        return null
    }

    private fun folderOfUri(uri: Uri, type: Int): String? {
        when (uri.authority) {

            StorageVolumeHelper.EXTERNAL_STORAGE_AUTHORITY -> {
                val docId = DocumentsContract.getDocumentId(uri)
                return StorageVolumeHelper.folderOfDocumentId(docId)
            }
        }

        val target = if (uri.authority == "com.android.providers.media.documents") {
            val docId = DocumentsContract.getDocumentId(uri)
            val id = docId.substringAfter(':').toLongOrNull() ?: return null

            val base = when (docId.substringBefore(':')) {
                "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> if (type == 1) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            ContentUris.withAppendedId(base, id)
        } else uri
        val col = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH
        else MediaStore.MediaColumns.DATA
        resolver.query(target, arrayOf(col), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val v = c.getString(0) ?: return null
            if (Build.VERSION.SDK_INT >= 29) return v.trimEnd('/')
            val dir = v.substringBeforeLast('/', "")

            return StorageVolumeHelper.stripStorageRoot(dir)
        }
        return null
    }

    // Batch form of dupGroup(item).size: 2 queries per 500 keys instead of 2 per item.
    suspend fun copyCounts(keys: List<String>): Map<String, Int> {
        val entities = byKeys(keys).associateBy { it.key }
        val dupKeys = entities.values
            .filter { !it.contentHash.isNullOrEmpty() }
            .mapNotNull { it.dupKey }.distinct()
        val perGroup = HashMap<Pair<String, String>, Int>()
        dupKeys.chunked(500).forEach { chunk ->
            mediaDao.hashedByDupKeys(chunk).forEach { r ->
                perGroup.merge(r.dupKey to r.contentHash, 1, Int::plus)
            }
        }
        return keys.associateWith { k ->
            val e = entities[k] ?: return@associateWith 0
            val dk = e.dupKey
            val h = e.contentHash
            if (dk == null || h.isNullOrEmpty()) 1
            else (perGroup[dk to h] ?: 1).coerceAtLeast(1)
        }
    }

    suspend fun dupGroup(item: MediaEntity): List<MediaEntity> {
        val dupKey = item.dupKey ?: return listOf(item)
        val group = mediaDao.byDupKey(dupKey)

        return if (!item.contentHash.isNullOrEmpty()) {
            group.filter { it.contentHash == item.contentHash }
        } else listOf(item)
    }
}
