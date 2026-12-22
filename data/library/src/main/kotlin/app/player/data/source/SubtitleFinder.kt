package app.player.data.source

import androidx.core.net.toUri

import app.player.core.suspendCatching
import app.player.core.android.StorageAccessChecker
import app.player.core.android.StorageVolumeHelper
import app.player.core.android.SubtitleMimeTypes
import app.player.core.model.SubtitleFormats
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import java.io.File
import android.provider.DocumentsContract
import android.provider.MediaStore
import app.player.core.database.MediaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SubtitleFinder(private val context: Context) {

    data class Match(val uri: Uri, val mime: String, val label: String)

    suspend fun findFor(entity: MediaEntity): Match? = withContext(Dispatchers.IO) {
        if (entity.type != 1) return@withContext null
        if (entity.source == 0) {

            findByFileSystem(dirOf(entity.volume, entity.folderPath), entity.displayName)
                ?: findByMediaStore(entity.folderPath, entity.displayName, entity.volume)
        } else findBySafSiblings(entity)
    }

    suspend fun findForUri(uri: Uri, displayName: String): Match? = withContext(Dispatchers.IO) {

        val treeLookup = suspendCatching {
            if (uri.pathSegments.firstOrNull() == "tree") {
                val treeUri = ("content://" + uri.authority + "/tree/" +
                        Uri.encode(DocumentsContract.getTreeDocumentId(uri))).toUri()
                val docId = DocumentsContract.getDocumentId(uri)
                findByChildrenOf(treeUri, StorageVolumeHelper.parentDocumentId(docId), displayName)
            } else null
        }.getOrNull()
        if (treeLookup != null) return@withContext treeLookup

        val viaStore = suspendCatching {
            val projection = if (Build.VERSION.SDK_INT >= 29) {
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DATA
                )
            } else {
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.DATA
                )
            }
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val name = c.getString(0) ?: displayName
                if (Build.VERSION.SDK_INT >= 29) {
                    val rel = c.getString(1) ?: return@use null
                    val data = c.getString(2)
                    val volume = volumeFromData(data)
                        ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                    findByFileSystem(data?.let { File(it).parentFile }, name)
                        ?: findByMediaStore(rel.trimEnd('/'), name, volume)
                } else {
                    val data = c.getString(1) ?: return@use null
                    findByFileSystem(File(data).parentFile, name)
                        ?: findByDataFolder(StorageVolumeHelper.stripStorageRoot(data.substringBeforeLast('/', "")), name)
                }
            }
        }.getOrNull()
        if (viaStore != null) return@withContext viaStore

        findByPathGuess(uri, displayName)
    }

    private suspend fun findByPathGuess(uri: Uri, displayName: String): Match? {
        if (!hasFileAccess()) return null
        val segs = uri.pathSegments
        if (segs.size < 2) return null

        if (segs.any { it == ".." || it == "." }) return null
        val rest = segs.drop(1).joinToString("/")
        val roots = listOf(
            Environment.getExternalStorageDirectory(),
            File("/storage")
        )
        for (root in roots) {
            val f = File(root, rest)
            if (!f.isFile || f.name != displayName) continue

            val canon = suspendCatching { f.canonicalPath }.getOrNull() ?: continue
            val rootCanon = suspendCatching { root.canonicalPath }.getOrNull() ?: continue
            if (canon != rootCanon && !canon.startsWith(rootCanon + File.separator)) continue
            return findByFileSystem(f.parentFile, displayName)
        }
        return null
    }

    private fun volumeFromData(data: String?): String? =
        StorageVolumeHelper.volumeOfDataPath(data)

    private fun hasFileAccess(): Boolean =
        StorageAccessChecker.hasAllFilesAccess(context)

    private fun dirOf(volume: String, folderPath: String): File? {
        val root = StorageVolumeHelper.volumeRootDir(volume)
        if (folderPath.isBlank()) return root
        val dir = File(root, folderPath)
        val rootCanon = suspendCatching { root.canonicalPath }.getOrNull() ?: return null
        val dirCanon = suspendCatching { dir.canonicalPath }.getOrNull() ?: return null
        val inside = dirCanon == rootCanon || dirCanon.startsWith(rootCanon + File.separator)
        return if (inside) dir else null
    }

    private fun findByFileSystem(dir: File?, displayName: String): Match? {
        if (dir == null || !hasFileAccess()) return null
        val files = suspendCatching { dir.listFiles() }.getOrNull() ?: return null
        val candidates = files.filter { it.isFile }.map { Uri.fromFile(it) to it.name }
        return pickBest(displayName, candidates)
    }

    private fun findByMediaStore(folderPath: String, displayName: String, volume: String): Match? {

        if (Build.VERSION.SDK_INT < 29 && folderPath.isBlank()) return null
        val collection = MediaStore.Files.getContentUri(volume)
        val candidates = mutableListOf<Pair<Uri, String>>()
        suspendCatching {
            if (Build.VERSION.SDK_INT >= 29) {

                val selection: String
                val args: Array<String>
                if (folderPath.isBlank()) {
                    selection = "${MediaStore.MediaColumns.RELATIVE_PATH} IN ('', '/')"
                    args = emptyArray()
                } else {
                    selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
                    args = arrayOf("$folderPath/")
                }
                context.contentResolver.query(
                    collection,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME
                    ),
                    selection,
                    args,
                    null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        candidates.add(
                            ContentUris.withAppendedId(collection, c.getLong(0)) to name
                        )
                    }
                }
            } else {
                queryByDataFolder(collection, folderPath, candidates)
            }
        }
        return pickBest(displayName, candidates)
    }

    private fun findByDataFolder(folderPath: String, displayName: String): Match? {

        if (folderPath.isBlank()) return null

        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val candidates = mutableListOf<Pair<Uri, String>>()
        suspendCatching { queryByDataFolder(collection, folderPath, candidates) }
        return pickBest(displayName, candidates)
    }

    private fun queryByDataFolder(
        collection: Uri,
        folderPath: String,
        out: MutableList<Pair<Uri, String>>
    ) {
        context.contentResolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATA
            ),
            "${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'",
            arrayOf("%/" + escapeLike(folderPath.let { if (it.isBlank()) "" else "$it/" }) + "%"),
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val data = c.getString(2) ?: continue
                if (StorageVolumeHelper.stripStorageRoot(data.substringBeforeLast('/', "")) == folderPath) {
                    out.add(ContentUris.withAppendedId(collection, c.getLong(0)) to name)
                }
            }
        }
    }

    private fun findBySafSiblings(entity: MediaEntity): Match? {
        val docUri = entity.uri.toUri()
        val docId = suspendCatching { DocumentsContract.getDocumentId(docUri) }.getOrNull()
            ?: return null
        val treeUri = entity.volume.toUri()
        return findByChildrenOf(treeUri, StorageVolumeHelper.parentDocumentId(docId), entity.displayName)
    }

    private fun findByChildrenOf(treeUri: Uri, parentDocId: String, displayName: String): Match? {
        val children = mutableListOf<Pair<Uri, String>>()
        suspendCatching {
            val childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    children.add(
                        DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, c.getString(0)
                        ) to name
                    )
                }
            }
        }
        return pickBest(displayName, children)
    }

    private fun pickBest(displayName: String, candidates: List<Pair<Uri, String>>): Match? {
        val bestIndex = SubtitleMatcher.pickBestIndex(displayName, candidates.map { it.second })
            ?: return null
        val (uri, name) = candidates[bestIndex]

        val mime = SubtitleMimeTypes.playerMime(name.substringAfterLast('.', ""))
        return Match(uri, mime, name)
    }
}

object SubtitleMatcher {

    fun pickBestIndex(displayName: String, candidates: List<String>): Int? {
        if (candidates.isEmpty()) return null
        val base = displayName.substringBeforeLast('.', displayName).lowercase()
        if (base.isBlank()) return null

        var bestScore = Int.MAX_VALUE
        var bestExtRank = Int.MAX_VALUE
        var bestName: String? = null
        var bestIndex = -1
        for ((i, rawName) in candidates.withIndex()) {
            val name = rawName.lowercase()
            val ext = name.substringAfterLast('.', "")
            if (ext !in SUB_EXTENSIONS) continue
            val stem = name.substringBeforeLast('.', name)
            val score = suffixScore(stem, base) ?: continue
            val extRank = when (ext) {
                "srt" -> 0
                "vtt" -> 1
                "ass", "ssa" -> 2
                else -> 3
            }
            val better = score < bestScore ||
                    (score == bestScore && extRank < bestExtRank) ||
                    (score == bestScore && extRank == bestExtRank &&
                            (bestName == null || rawName < bestName))
            if (better) {
                bestScore = score
                bestExtRank = extRank
                bestName = rawName
                bestIndex = i
            }
        }
        return bestIndex.takeIf { it >= 0 }
    }

    /** Number of subtitle tag segments between the video base and extension. */
    private fun suffixScore(stem: String, base: String): Int? {
        if (stem == base) return 0
        var cur = stem
        var segments = 0
        while (segments < 4) {
            val idx = cur.lastIndexOf('.')
            if (idx <= 0) return null
            val tag = cur.substring(idx + 1)
            if (tag.isEmpty() || tag.length > 12) return null
            segments++
            cur = cur.substring(0, idx)
            if (cur == base) return segments
        }
        return null
    }

    val SUB_EXTENSIONS = SubtitleFormats.TEXT_EXT
}

private fun escapeLike(raw: String): String =
    raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
