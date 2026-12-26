package app.player.data.online
import app.player.core.model.MediaSource

import androidx.core.net.toUri

import app.player.core.suspendCatching
import app.player.core.log.AppLogger
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import app.player.core.model.UiMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import app.player.core.android.SaveLocation
import app.player.core.android.SaveResult
import app.player.core.android.StorageAccessChecker
import app.player.core.android.StorageVolumeHelper
import app.player.core.android.UriDisplayNameResolver
import java.io.IOException

internal sealed class BoundedRead {
    data class Ok(val bytes: ByteArray) : BoundedRead()
    object TooLarge : BoundedRead()
}

internal enum class BesideVideoFallback { TRY_DOWNLOADS, PROMPT_FOLDER }

class SubtitleSaver(
    private val context: Context,

    private val subtitleSettings: app.player.domain.SubtitleSettingsRepository,
    private val storageSettings: app.player.domain.StorageSettingsRepository,
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) {
    private val resolver get() = context.contentResolver

    private data class VideoDir(val authority: String, val parentDocId: String, val treeHint: Uri?)

    suspend fun save(
        videoUri: Uri,
        videoName: String,
        entity: UiMedia?,
        format: String,
        bytes: ByteArray,
        allowFolderPrompt: Boolean = true
    ): SaveResult = withContext(Dispatchers.IO) {
        val fileName = subtitleFileName(videoName, format)
        val mime = playerMime(format)

        val isRemote = videoUri.scheme == "http" || videoUri.scheme == "https"
        if (!isRemote) {
            val dir = resolveVideoDir(videoUri, entity)

            val allFiles = hasAllFilesAccess()
            if (dir != null && allFiles) {
                suspendCatching { writeBesideDirect(dir, fileName, bytes) }
                    .onFailure {
                        log.warn("SubtitleSaver", "direct beside-video write failed; falling back", it)
                    }
                    .getOrNull()?.let {
                        return@withContext SaveResult.Saved(it, fileName, SaveLocation.BESIDE_VIDEO)
                    }
            }
            if (dir != null) {
                val tree = findWritableTree(dir)
                if (tree != null) {

                    suspendCatching { writeBeside(tree, dir, fileName, bytes) }
                        .onFailure {
                            log.warn(
                                "SubtitleSaver",
                                "SAF beside-video write failed with a granted tree; falling back to Downloads", it
                            )
                        }
                        .getOrNull()?.let { uri ->

                            val actualName = actualDisplayName(uri, fileName)
                            return@withContext SaveResult.Saved(uri, actualName, SaveLocation.BESIDE_VIDEO)
                        }
                } else if (besideVideoFallback(
                        hasAllFiles = allFiles,
                        writableTreeFound = false,
                        allowFolderPrompt = allowFolderPrompt
                    ) == BesideVideoFallback.PROMPT_FOLDER
                ) {

                    return@withContext SaveResult.NeedsFolder(dir.treeHint)
                }
            }
        }

        suspendCatching { writeDownloads(fileName, mime, bytes) }
            .onFailure {
                log.warn("SubtitleSaver", "Downloads write failed; falling back to cache", it)
            }
            .getOrNull()?.let { written ->
                return@withContext SaveResult.Saved(written.uri, written.name, SaveLocation.DOWNLOADS)
            }

        val dir = File(context.cacheDir, "subs").apply { mkdirs() }
        val f = dir.resolve(fileName)
        check(f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) { "bad subtitle path" }
        val tmpCache = dir.resolve("$fileName.tmp")
        try {
            writeFullySynced(tmpCache, bytes)
            check(tmpCache.length() == bytes.size.toLong()) { "cache subtitle incomplete" }
            replaceFileSafely(tmpCache, f)
        } finally {
            if (tmpCache.exists()) tmpCache.delete()
        }
        SaveResult.Saved(Uri.fromFile(f), fileName, SaveLocation.CACHE)
    }

    suspend fun rememberTree(tree: Uri) {
        // A2-D2: only remember the tree when the persistable grant was actually
        // taken; remembering a tree without a live grant leaks a "legit" entry that
        // is never pruned (SubtitleGrantJanitor skips tree grants) and lets the
        // DataStore set drift from ContentResolver's persisted-permission truth.
        val granted = suspendCatching {
            resolver.takePersistableUriPermission(
                tree,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }.isSuccess
        if (granted) {
            subtitleSettings.addSubTree(tree.toString())
        }
    }

    private fun actualDisplayName(uri: Uri, requested: String): String =
        UriDisplayNameResolver.queryDisplayNameNotBlank(resolver, uri) ?: requested

    private fun resolveVideoDir(videoUri: Uri, entity: UiMedia?): VideoDir? = suspendCatching {

        if (StorageVolumeHelper.isTreeDocumentUri(videoUri)) {
            val docId = DocumentsContract.getDocumentId(videoUri)
            val parent = StorageVolumeHelper.parentDocumentId(docId)
            val authority = videoUri.authority
            if (parent.isNotEmpty() && authority != null) {
                return@suspendCatching VideoDir(authority, parent, treeUri(authority, parent))
            }
        }

        if (entity != null && entity.source == MediaSource.MEDIA_STORE) {
            return@suspendCatching mediaStoreDir(entity.volume, entity.folderPath)
        }

        queryRelativeDir(videoUri)
    }.getOrNull()

    private fun queryRelativeDir(videoUri: Uri): VideoDir? {
        if (Build.VERSION.SDK_INT < 29) return null
        val cursor = resolver.query(
            videoUri,
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.VOLUME_NAME),
            null, null, null
        ) ?: return null
        cursor.use { c ->
            if (!c.moveToFirst()) return null
            val rel = c.getString(0)?.trimEnd('/')
            if (rel.isNullOrBlank()) return null
            return mediaStoreDir(
                c.getString(1) ?: StorageVolumeHelper.primaryVolume(), rel
            )
        }
    }

    private fun mediaStoreDir(volume: String, relPath: String): VideoDir {
        val prefix = StorageVolumeHelper.docPrefixOfVolume(volume)
        val parent = "$prefix:${relPath.trim('/')}"
        return VideoDir(EXTERNAL_STORAGE_AUTHORITY, parent, treeUri(EXTERNAL_STORAGE_AUTHORITY, parent))
    }

    private fun treeUri(authority: String, docId: String): Uri? =
        suspendCatching { DocumentsContract.buildTreeDocumentUri(authority, docId) }.getOrNull()

    private suspend fun findWritableTree(dir: VideoDir): Uri? {
        val writable = resolver.persistedUriPermissions.filter { it.isWritePermission }.map { it.uri }.toSet()
        val known = subtitleSettings.subTreesNow() + storageSettings.safTreesNow()
        for (s in known) {
            val tree = s.toUri()
            if (tree !in writable || tree.authority != dir.authority) continue
            val rootId = suspendCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
            val root = rootId.trimEnd('/')
            if (dir.parentDocId.equals(root, true) || dir.parentDocId.startsWith("$root/", true) ||

                (root.endsWith(":") && dir.parentDocId.startsWith(root, true))
            ) return tree
        }
        return null
    }

    private fun hasAllFilesAccess(): Boolean =
        StorageAccessChecker.hasAllFilesManagerGrant()

    private fun writeBesideDirect(dir: VideoDir, name: String, bytes: ByteArray): Uri {
        check(dir.authority == EXTERNAL_STORAGE_AUTHORITY) { "direct write unsupported for ${dir.authority}" }
        val prefix = dir.parentDocId.substringBefore(':')
        val rel = dir.parentDocId.substringAfter(':', "")
        val root = StorageVolumeHelper.docPrefixRootDir(prefix)
        val folder = if (rel.isBlank()) root else File(root, rel)
        check(folder.isDirectory) { "video folder not found" }

        check(folder.canonicalPath == root.canonicalPath ||
                folder.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "bad folder" }
        val target = File(folder, name)
        check(target.canonicalPath.startsWith(folder.canonicalPath + File.separator)) { "bad subtitle path" }

        // No persistent .bak: replaceFileSafely already preserves the original during the write.
        val tmp = File(folder, "$name.tmp")
        try {
            writeFullySynced(tmp, bytes)

            check(tmp.length() == bytes.size.toLong()) { "temp subtitle incomplete" }
            replaceFileSafely(tmp, target)
        } finally {
            if (tmp.exists()) tmp.delete()
        }

        suspendCatching {
            android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        }
        return Uri.fromFile(target)
    }

    private sealed class Existing {
        data class Ok(val bytes: ByteArray) : Existing()

        object TooLarge : Existing()

        object Unavailable : Existing()
    }

    private fun writeBeside(tree: Uri, dir: VideoDir, name: String, bytes: ByteArray): Uri {
        val dirUri = DocumentsContract.buildDocumentUriUsingTree(tree, dir.parentDocId)

        val creationMime = creationMimeFor(name) { ext ->
            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }
        val existing = findChild(tree, dir.parentDocId, name)
        val target = existing ?: DocumentsContract.createDocument(resolver, dirUri, creationMime, name)
        ?: error("createDocument returned null")

        val oldBytes: ByteArray? = if (existing != null) {
            when (val old = readExisting(target)) {
                is Existing.Ok -> old.bytes
                Existing.TooLarge -> throw IOException("existing subtitle too large to back up")

                Existing.Unavailable -> throw IOException("existing subtitle unreadable; refusing unrecoverable overwrite")
            }
        } else null

        try {
            replaceSafely(
                readOld = { oldBytes },
                write = { data ->
                    resolver.openOutputStream(target, "wt")?.use { it.write(data) } ?: error("no stream")
                },
                newBytes = bytes,

                readBack = { (readExisting(target, maxOf(MAX_EXISTING_SUBTITLE_BYTES, bytes.size.toLong())) as? Existing.Ok)?.bytes }
            )
        } catch (e: Exception) {

            if (existing == null) suspendCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw e
        }
        return target
    }

    private fun readExisting(uri: Uri, limit: Long = MAX_EXISTING_SUBTITLE_BYTES): Existing {
        val declared = suspendCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { pfd -> pfd.length }
        }.getOrNull()
        if (declared != null && declared > limit) return Existing.TooLarge
        return suspendCatching {
            resolver.openInputStream(uri)?.let { input ->
                when (val r = readBounded(input, limit)) {
                    is BoundedRead.Ok -> Existing.Ok(r.bytes)
                    BoundedRead.TooLarge -> Existing.TooLarge
                }
            } ?: Existing.Unavailable
        }.getOrNull() ?: Existing.Unavailable
    }

    private fun findChild(tree: Uri, parentDocId: String, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        return null
    }

    private data class DownloadedSubtitle(val uri: Uri, val name: String)

    private fun writeDownloads(name: String, mime: String, bytes: ByteArray): DownloadedSubtitle {
        if (Build.VERSION.SDK_INT >= 29) {
            val rel = "${Environment.DIRECTORY_DOWNLOADS}/Subtitles/"
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

            var existing: Uri? = null
            resolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name, rel), null
            )?.use { c ->
                if (c.moveToFirst()) {
                    existing = android.content.ContentUris.withAppendedId(collection, c.getLong(0))
                }
            }
            val old = existing
            if (old != null) {

                val oldBytes = when (val prev = readExisting(old)) {
                    is Existing.Ok -> prev.bytes
                    Existing.TooLarge -> throw IOException("existing downloads subtitle too large")
                    Existing.Unavailable -> throw IOException("existing downloads subtitle unreadable; refusing unrecoverable overwrite")
                }
                replaceSafely(
                    readOld = { oldBytes },
                    write = { data ->
                        resolver.openOutputStream(old, "wt")?.use { it.write(data) } ?: error("no stream")
                    },
                    newBytes = bytes,
                    readBack = { (readExisting(old, maxOf(MAX_EXISTING_SUBTITLE_BYTES, bytes.size.toLong())) as? Existing.Ok)?.bytes }
                )
                return DownloadedSubtitle(old, actualDisplayName(old, name))
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("insert failed")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
                check((readExisting(uri, maxOf(MAX_EXISTING_SUBTITLE_BYTES, bytes.size.toLong())) as? Existing.Ok)?.bytes?.contentEquals(bytes) == true) { "written subtitle failed verification" }
                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            } catch (e: Exception) {
                suspendCatching { resolver.delete(uri, null, null) }
                throw e
            }
            // MediaStore may disambiguate the inserted name (e.g. "name (1).srt").
            return DownloadedSubtitle(uri, actualDisplayName(uri, name))
        }

        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Subtitles")
        check(dir.isDirectory || dir.mkdirs()) { "mkdirs failed" }
        val f = File(dir, name)
        check(f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) { "bad subtitle path" }
        val tmp = File(dir, "$name.tmp")
        try {
            writeFullySynced(tmp, bytes)
            check(tmp.length() == bytes.size.toLong()) { "temp subtitle incomplete" }
            replaceFileSafely(tmp, f)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        suspendCatching {
            android.media.MediaScannerConnection.scanFile(context, arrayOf(f.absolutePath), null, null)
        }
        return DownloadedSubtitle(Uri.fromFile(f), name)
    }

    fun cleanCache() {
        suspendCatching { File(context.cacheDir, "subs").deleteRecursively() }
    }

    companion object {
        const val EXTERNAL_STORAGE_AUTHORITY = StorageVolumeHelper.EXTERNAL_STORAGE_AUTHORITY

        const val MAX_EXISTING_SUBTITLE_BYTES = SubtitleFileOps.MAX_EXISTING_SUBTITLE_BYTES

        internal fun readBounded(input: java.io.InputStream, maxBytes: Long): BoundedRead =
            SubtitleFileOps.readBounded(input, maxBytes)

        internal fun replaceSafely(
            readOld: () -> ByteArray?,
            write: (ByteArray) -> Unit,
            newBytes: ByteArray,
            readBack: (() -> ByteArray?)? = null
        ) = SubtitleFileOps.replaceSafely(readOld, write, newBytes, readBack)

        internal fun writeFullySynced(file: File, bytes: ByteArray) =
            SubtitleFileOps.writeFullySynced(file, bytes)

        internal fun replaceFileSafely(
            temp: File,
            target: File,
            move: (File, File) -> Boolean = { from, to -> from.renameTo(to) }
        ) = SubtitleFileOps.replaceFileSafely(temp, target, move)

        fun looksLikeSubtitle(bytes: ByteArray): Boolean =
            SubtitleFileOps.looksLikeSubtitle(bytes)

        fun subtitleFileName(videoName: String, format: String): String =
            SubtitleFileOps.subtitleFileName(videoName, format)

        fun playerMime(format: String): String = SubtitleFileOps.playerMime(format)

        internal fun besideVideoFallback(
            hasAllFiles: Boolean,
            writableTreeFound: Boolean,
            allowFolderPrompt: Boolean
        ): BesideVideoFallback = when {
            writableTreeFound -> BesideVideoFallback.TRY_DOWNLOADS
            hasAllFiles -> BesideVideoFallback.TRY_DOWNLOADS
            allowFolderPrompt -> BesideVideoFallback.PROMPT_FOLDER
            else -> BesideVideoFallback.TRY_DOWNLOADS
        }

        internal fun creationMimeFor(name: String, lookupExtension: (String) -> String?): String =
            SubtitleFileOps.creationMimeFor(name, lookupExtension)
    }
}
