package app.player.data.source

import app.player.core.model.MediaFormats
import app.player.core.model.Normalize

import app.player.core.suspendCatching
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.player.core.database.MediaEntity
import app.player.core.log.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VolumeScanResult(
    val rows: List<MediaEntity>,
    val scannedTypes: Set<Int>,
    val errors: List<String> = emptyList()
)

class StoreScan(
    val results: Map<String, VolumeScanResult>,
    val enumerated: Boolean
)

class MediaStoreScanner(
    private val context: Context,
    private val showHidden: Boolean,
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) {

    suspend fun scanAll(): StoreScan = withContext(Dispatchers.IO) {
        var enumerated = true
        val volumes: List<String> = when {

            Build.VERSION.SDK_INT >= 29 ->
                suspendCatching { MediaStore.getExternalVolumeNames(context).toList() }.getOrElse {

                    enumerated = false
                    log.warn("MediaStoreScan", "volume enumeration failed", it)
                    listOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }

            else -> listOf(MediaStore.VOLUME_EXTERNAL)
        }
        val result = mutableMapOf<String, VolumeScanResult>()
        for (volume in volumes) {

            val audio = suspendCatching { scanAudio(volume) }
                .onFailure { log.warn("MediaStoreScan", "audio scan failed: $volume", it) }
            val video = suspendCatching { scanVideo(volume) }
                .onFailure { log.warn("MediaStoreScan", "video scan failed: $volume", it) }
            val known = buildList {
                audio.getOrNull()?.let(::addAll)
                video.getOrNull()?.let(::addAll)
            }
            val unindexed = suspendCatching { scanUnindexedFiles(volume, known) }
                .onFailure { log.warn("MediaStoreScan", "files scan failed: $volume", it) }
            val rows = mutableListOf<MediaEntity>()
            audio.getOrNull()?.let(rows::addAll)
            video.getOrNull()?.let(rows::addAll)
            unindexed.getOrNull()?.let(rows::addAll)
            val scannedTypes = buildSet {
                if (audio.isSuccess && unindexed.isSuccess) add(0)
                if (video.isSuccess && unindexed.isSuccess) add(1)
            }
            val errors = buildList {
                audio.exceptionOrNull()?.let { add("$volume/audio: ${it.message}") }
                video.exceptionOrNull()?.let { add("$volume/video: ${it.message}") }
                unindexed.exceptionOrNull()?.let { add("$volume/files: ${it.message}") }
            }
            result[volume] = VolumeScanResult(rows, scannedTypes, errors)
        }
        StoreScan(result, enumerated)
    }

    private fun folderOf(relativePath: String?, dataPath: String?): String {
        if (Build.VERSION.SDK_INT >= 29 && !relativePath.isNullOrBlank()) {
            return relativePath.trimEnd('/')
        }
        if (dataPath.isNullOrBlank()) return ""
        val dir = dataPath.substringBeforeLast('/', "")
        if (dir.isEmpty()) return ""

        return VolumeKeys.stripStorageRoot(dir)
    }

    private fun isApi29(): Boolean = Build.VERSION.SDK_INT >= 29

    private fun scanAudio(volume: String): List<MediaEntity> {
        val collection = MediaStore.Audio.Media.getContentUri(volume)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Audio.AudioColumns.ARTIST,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.Audio.AudioColumns.IS_RINGTONE,
            MediaStore.Audio.AudioColumns.IS_ALARM,
            MediaStore.Audio.AudioColumns.IS_NOTIFICATION
        ).let { base ->
            if (isApi29()) base + MediaStore.MediaColumns.RELATIVE_PATH
            else base + MediaStore.MediaColumns.DATA
        }

        val selection = "(is_ringtone IS NULL OR is_ringtone = 0) AND " +
                "(is_alarm IS NULL OR is_alarm = 0) AND " +
                "(is_notification IS NULL OR is_notification = 0)"
        return query(collection, projection, selection) { cursor ->
            val name = cursor.getString(1) ?: return@query null

            if (!showHidden && name.startsWith(".")) return@query null
            val size = cursor.getLong(4)

            val duration = cursor.getLong(3).coerceAtLeast(0)
            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
            val artist = cursor.getString(2)?.takeIf {
                !it.isBlank() && it != MediaStore.UNKNOWN_STRING
            }
            val folder = folderOf(
                if (isApi29()) cursor.getString(10) else null,
                if (isApi29()) null else cursor.getString(10)
            )
            MediaEntity(
                key = uri.toString(),
                type = 0,
                uri = uri.toString(),
                displayName = name,
                artist = artist,
                sortKey = Normalize.naturalKey(name),
                searchKey = Normalize.searchKey(name),
                durationMs = duration,
                sizeBytes = size,
                dateModifiedSec = cursor.getLong(5),
                mime = cursor.getString(6),
                volume = volume,
                source = 0,
                folderPath = folder,
                dupKey = dupKey(size, duration)
            )
        }
    }

    private fun scanVideo(volume: String): List<MediaEntity> {
        val collection = MediaStore.Video.Media.getContentUri(volume)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE
        ).let { base ->
            if (isApi29()) base + MediaStore.MediaColumns.RELATIVE_PATH
            else base + MediaStore.MediaColumns.DATA
        }
        return query(collection, projection, null) { cursor ->
            val name = cursor.getString(1) ?: return@query null

            if (!showHidden && name.startsWith(".")) return@query null
            val size = cursor.getLong(3)

            val duration = cursor.getLong(2).coerceAtLeast(0)
            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
            val folder = folderOf(
                if (isApi29()) cursor.getString(6) else null,
                if (isApi29()) null else cursor.getString(6)
            )
            MediaEntity(
                key = uri.toString(),
                type = 1,
                uri = uri.toString(),
                displayName = name,
                artist = null,
                sortKey = Normalize.naturalKey(name),
                searchKey = Normalize.searchKey(name),
                durationMs = duration,
                sizeBytes = size,
                dateModifiedSec = cursor.getLong(4),
                mime = cursor.getString(5),
                volume = volume,
                source = 0,
                folderPath = folder,
                dupKey = dupKey(size, duration)
            )
        }
    }

    private fun scanUnindexedFiles(volume: String, known: List<MediaEntity>): List<MediaEntity> {
        val knownKeys = HashSet<String>(known.size * 2)
        for (e in known) {
            knownKeys.add(dedupeKey(e.folderPath, e.displayName))
        }
        val collection = MediaStore.Files.getContentUri(volume)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        ).let { base ->
            if (isApi29()) base + MediaStore.MediaColumns.RELATIVE_PATH + MediaStore.MediaColumns.DURATION
            else base + MediaStore.MediaColumns.DATA
        }

        val selection = unindexedSelection()
        return query(collection, projection, selection) { cursor ->
            val name = cursor.getString(1) ?: return@query null

            if (!showHidden && name.startsWith(".")) return@query null
            val rowMime = cursor.getString(2)
            val size = cursor.getLong(3)

            val duration = (if (isApi29()) cursor.getLong(6) else 0L).coerceAtLeast(0)
            val folder = folderOf(
                if (isApi29()) cursor.getString(5) else null,
                if (isApi29()) null else cursor.getString(5)
            )

            if (knownKeys.contains(dedupeKey(folder, name))) return@query null

            val type: Int
            val mime: String
            when {
                rowMime != null && rowMime.startsWith("video") -> {
                    type = 1; mime = rowMime
                }

                rowMime != null && rowMime.startsWith("audio") -> {
                    type = 0; mime = rowMime
                }

                rowMime == "application/x-matroska" -> {

                    val byExt = MediaFormats.classify(name)
                    if (byExt != null) {
                        type = byExt.first; mime = byExt.second
                    } else {
                        type = 1; mime = rowMime
                    }
                }

                else -> {

                    val byExt = MediaFormats.classify(name) ?: return@query null
                    type = byExt.first; mime = byExt.second
                }
            }
            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
            MediaEntity(
                key = uri.toString(),
                type = type,
                uri = uri.toString(),
                displayName = name,
                artist = null,
                sortKey = Normalize.naturalKey(name),
                searchKey = Normalize.searchKey(name),
                durationMs = duration,
                sizeBytes = size,
                dateModifiedSec = cursor.getLong(4),
                mime = mime,
                volume = volume,
                source = 0,
                folderPath = folder,
                dupKey = dupKey(size, duration)
            )
        }
    }

    private fun dedupeKey(folder: String, name: String): String =
        (folder.ifEmpty { "" }.lowercase() + "|" + name.lowercase())

    private inline fun query(
        collection: Uri,
        projection: Array<String>,
        selection: String?,
        crossinline map: (android.database.Cursor) -> MediaEntity?
    ): List<MediaEntity> {
        val out = mutableListOf<MediaEntity>()

        val cursor = context.contentResolver.query(collection, projection, selection, null, null)
            ?: throw IllegalStateException("query returned null cursor: $collection")
        cursor.use { c ->
            while (c.moveToNext()) {
                map(c)?.let { out.add(it) }
            }
        }
        return out
    }

    companion object {

        fun dupKey(sizeBytes: Long, durationMs: Long): String? =
            if (sizeBytes > 0) "$sizeBytes:$durationMs" else null

        internal fun unindexedSelection(): String {
            val nullMimeFilter = MediaFormats.SUPPORTED_EXT
                .joinToString(" OR ") { ext ->
                    MediaStore.MediaColumns.DISPLAY_NAME + " LIKE '%." + ext + "'"
                }
            return "(media_type = 0) AND (" +
                MediaStore.MediaColumns.MIME_TYPE + " LIKE 'video/%' OR " +
                MediaStore.MediaColumns.MIME_TYPE + " LIKE 'audio/%' OR " +
                MediaStore.MediaColumns.MIME_TYPE + " = 'application/x-matroska' OR " +
                MediaStore.MediaColumns.MIME_TYPE + " = 'application/octet-stream' OR " +
                "(" + MediaStore.MediaColumns.MIME_TYPE + " IS NULL AND (" +
                nullMimeFilter + ")))"
        }

    }
}
