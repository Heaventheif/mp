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

class SubtitleFinder(
    private val context: Context,
    // Preferred subtitle language code (e.g. "ar"); used only as a tie-breaker.
    private val preferredLanguage: suspend () -> String = { "" }
) {

    data class Match(val uri: Uri, val mime: String, val label: String)

    suspend fun findFor(entity: MediaEntity): Match? = withContext(Dispatchers.IO) {
        if (entity.type != 1) return@withContext null
        val lang = preferredLanguage()
        if (entity.source == 0) {

            findByFileSystem(dirOf(entity.volume, entity.folderPath), entity.displayName, lang)
                ?: findByMediaStore(entity.folderPath, entity.displayName, entity.volume, lang)
        } else findBySafSiblings(entity, lang)
    }

    suspend fun findForUri(uri: Uri, displayName: String): Match? = withContext(Dispatchers.IO) {
        val lang = preferredLanguage()

        val treeLookup = suspendCatching {
            if (uri.pathSegments.firstOrNull() == "tree") {
                val treeUri = ("content://" + uri.authority + "/tree/" +
                        Uri.encode(DocumentsContract.getTreeDocumentId(uri))).toUri()
                val docId = DocumentsContract.getDocumentId(uri)
                findByChildrenOf(treeUri, StorageVolumeHelper.parentDocumentId(docId), displayName, lang)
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
                    findByFileSystem(data?.let { File(it).parentFile }, name, lang)
                        ?: findByMediaStore(rel.trimEnd('/'), name, volume, lang)
                } else {
                    val data = c.getString(1) ?: return@use null
                    findByFileSystem(File(data).parentFile, name, lang)
                        ?: findByDataFolder(StorageVolumeHelper.stripStorageRoot(data.substringBeforeLast('/', "")), name, lang)
                }
            }
        }.getOrNull()
        if (viaStore != null) return@withContext viaStore

        findByPathGuess(uri, displayName, lang)
    }

    private suspend fun findByPathGuess(uri: Uri, displayName: String, preferredLanguage: String): Match? {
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
            return findByFileSystem(f.parentFile, displayName, preferredLanguage)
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

    private fun findByFileSystem(
        dir: File?,
        displayName: String,
        preferredLanguage: String
    ): Match? {
        if (dir == null || !hasFileAccess()) return null
        val files = suspendCatching { dir.listFiles() }.getOrNull() ?: return null
        val candidates = files.filter { it.isFile }.map { Uri.fromFile(it) to it.name }
        pickBest(displayName, candidates, preferredLanguage)?.let { return it }
        // Common sibling subtitle folders: only searched when the video folder has no match.
        for (subName in SUBTITLE_SUBDIRS) {
            val sub = File(dir, subName)
            if (!sub.isDirectory) continue
            val subFiles = suspendCatching { sub.listFiles() }.getOrNull() ?: continue
            val subCandidates = subFiles.filter { it.isFile }.map { Uri.fromFile(it) to it.name }
            pickBest(displayName, subCandidates, preferredLanguage)?.let { return it }
        }
        return null
    }

    private fun findByMediaStore(
        folderPath: String,
        displayName: String,
        volume: String,
        preferredLanguage: String
    ): Match? {

        if (Build.VERSION.SDK_INT < 29 && folderPath.isBlank()) return null
        val collection = MediaStore.Files.getContentUri(volume)
        val candidates = mutableListOf<Pair<Uri, String>>()
        suspendCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                // Include the common Subs/Subtitles sibling folders in the same query.
                val dirs = folderPathsWithSubdirs(folderPath)
                val placeholders = dirs.joinToString(",") { "?" }
                val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} IN ($placeholders)"
                val args = dirs.map { if (it.isEmpty()) "/" else "$it/" }.toTypedArray()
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
                for (dir in folderPathsWithSubdirs(folderPath)) {
                    queryByDataFolder(collection, dir, candidates)
                }
            }
        }
        return pickBest(displayName, candidates, preferredLanguage)
    }

    private fun findByDataFolder(
        folderPath: String,
        displayName: String,
        preferredLanguage: String
    ): Match? {

        if (folderPath.isBlank()) return null

        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val candidates = mutableListOf<Pair<Uri, String>>()
        suspendCatching {
            for (dir in folderPathsWithSubdirs(folderPath)) {
                queryByDataFolder(collection, dir, candidates)
            }
        }
        return pickBest(displayName, candidates, preferredLanguage)
    }

    private fun folderPathsWithSubdirs(folderPath: String): List<String> {
        val base = folderPath.trimEnd('/')
        val list = ArrayList<String>()
        list.add(base)
        for (sub in SUBTITLE_SUBDIRS.distinctBy { it.lowercase() }) {
            list.add(if (base.isEmpty()) sub else "$base/$sub")
        }
        return list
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

    private fun findBySafSiblings(entity: MediaEntity, preferredLanguage: String): Match? {
        val docUri = entity.uri.toUri()
        val docId = suspendCatching { DocumentsContract.getDocumentId(docUri) }.getOrNull()
            ?: return null
        val treeUri = entity.volume.toUri()
        return findByChildrenOf(
            treeUri, StorageVolumeHelper.parentDocumentId(docId), entity.displayName, preferredLanguage
        )
    }

    private fun findByChildrenOf(
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
        preferredLanguage: String
    ): Match? {
        val children = mutableListOf<Pair<Uri, String>>()
        val subdirDocs = mutableListOf<String>()
        suspendCatching {
            val childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val docId = c.getString(0) ?: continue
                    val mime = if (c.columnCount > 2) c.getString(2) else null
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR &&
                        SUBTITLE_SUBDIRS.any { it.equals(name, ignoreCase = true) }
                    ) {
                        subdirDocs.add(docId)
                        continue
                    }
                    children.add(
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) to name
                    )
                }
            }
        }
        pickBest(displayName, children, preferredLanguage)?.let { return it }
        // No match in the video folder: check Subs/ and Subtitles/ subfolders.
        for (subDocId in subdirDocs) {
            pickBestInChildren(treeUri, subDocId, displayName, preferredLanguage)?.let { return it }
        }
        return null
    }

    private fun pickBestInChildren(
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
        preferredLanguage: String
    ): Match? {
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
                    val docId = c.getString(0) ?: continue
                    children.add(
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) to name
                    )
                }
            }
        }
        return pickBest(displayName, children, preferredLanguage)
    }

    private fun pickBest(
        displayName: String,
        candidates: List<Pair<Uri, String>>,
        preferredLanguage: String
    ): Match? {
        val bestIndex = SubtitleMatcher.pickBestIndex(
            displayName, candidates.map { it.second }, preferredLanguage
        ) ?: return null
        val (uri, name) = candidates[bestIndex]

        val mime = SubtitleMimeTypes.playerMime(name.substringAfterLast('.', ""))
        return Match(uri, mime, name)
    }

    private companion object {
        val SUBTITLE_SUBDIRS = listOf("Subs", "Subtitles", "subs", "subtitles")
    }
}

object SubtitleMatcher {

    fun pickBestIndex(
        displayName: String,
        candidates: List<String>,
        preferredLanguage: String? = null
    ): Int? {
        if (candidates.isEmpty()) return null
        val base = displayName.substringBeforeLast('.', displayName).lowercase()
        if (base.isBlank()) return null
        val lang = preferredLanguage?.trim()?.lowercase().orEmpty()

        var bestScore = Int.MAX_VALUE
        var bestLangRank = Int.MAX_VALUE
        var bestExtRank = Int.MAX_VALUE
        var bestName: String? = null
        var bestIndex = -1
        for ((i, rawName) in candidates.withIndex()) {
            val name = rawName.lowercase()
            val ext = name.substringAfterLast('.', "")
            if (ext !in SUB_EXTENSIONS) continue
            val stem = name.substringBeforeLast('.', name)
            val score = suffixScore(stem, base) ?: continue
            val langRank = if (lang.isEmpty() || matchesLanguage(stem, base, lang)) 0 else 1
            val extRank = when (ext) {
                "srt" -> 0
                "vtt" -> 1
                "ass", "ssa" -> 2
                else -> 3
            }
            val better = score < bestScore ||
                    (score == bestScore && langRank < bestLangRank) ||
                    (score == bestScore && langRank == bestLangRank && extRank < bestExtRank) ||
                    (score == bestScore && langRank == bestLangRank && extRank == bestExtRank &&
                            (bestName == null || rawName < bestName))
            if (better) {
                bestScore = score
                bestLangRank = langRank
                bestExtRank = extRank
                bestName = rawName
                bestIndex = i
            }
        }
        return bestIndex.takeIf { it >= 0 }
    }

    /** True when the tag segments between the video base and extension name the language. */
    private fun matchesLanguage(stem: String, base: String, lang: String): Boolean {
        if (!stem.startsWith(base)) return false
        val rest = stem.removePrefix(base)
        return rest.split('.').any { tag ->
            tag == lang || tag.startsWith("$lang-") || tag.startsWith("${lang}_")
        }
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
