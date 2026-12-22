package app.player.data.source

import androidx.core.net.toUri

import app.player.core.model.MediaFormats
import app.player.core.model.Normalize

import app.player.core.android.UriDisplayNameResolver
import app.player.core.suspendCatching
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.player.core.database.MediaEntity
import app.player.core.log.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class SafScanner(
    private val context: Context,
    private val showHidden: Boolean,
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) {

    @Volatile
    var incomplete: Boolean = false
        private set

    @Volatile
    var errors: List<String> = emptyList()
        private set

    @Volatile
    var rootAccessDenied: Boolean = false
        private set

    suspend fun scan(treeUriString: String): List<MediaEntity> = withContext(Dispatchers.IO) {
        val treeUri = treeUriString.toUri()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        // External storage doc ids are "<volume>:<relative path>": use the relative path so folderPath
        // matches MediaStore ("" for a volume root, "Movies/Action" for a nested folder).
        val rootName = if (treeUri.authority == "com.android.externalstorage.documents" && ':' in rootDocId) {
            rootDocId.substringAfter(':').trim('/')
        } else {
            queryDisplayName(treeUri, rootDocId)
                ?: rootDocId.substringAfterLast(':').ifBlank { rootDocId }
        }
        val out = mutableListOf<MediaEntity>()
        incomplete = false
        rootAccessDenied = false
        errors = emptyList()
        walk(treeUri, rootDocId, treeUriString, rootName, out, visited = HashSet())
        out
    }

    private fun queryDisplayName(treeUri: Uri, docId: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return UriDisplayNameResolver.queryDisplayName(context.contentResolver, uri)
    }

    private suspend fun walk(
        treeUri: Uri,
        dirDocId: String,
        volumeKey: String,
        dirPath: String,
        out: MutableList<MediaEntity>,
        depth: Int = 0,
        visited: MutableSet<String> = HashSet()
    ) {

        if (depth > 32 || !visited.add(dirDocId)) {
            incomplete = true
            return
        }

        coroutineContext.ensureActive()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        class SubDir(val docId: String, val name: String)
        class RawFile(
            val docId: String, val name: String, val type: Int, val mime: String,
            val size: Long, val lastModSec: Long
        )
        val files = ArrayList<RawFile>()
        val dirs = ArrayList<SubDir>()
        var hasNoMedia = false
        val ok = suspendCatching {

            val c = context.contentResolver.query(childrenUri, projection, null, null, null)
                ?: throw IllegalStateException("null children cursor: $dirPath")
            c.use { cur ->
                var n = 0
                while (cur.moveToNext()) {

                    if (n++ % 64 == 0) kotlinx.coroutines.yield()
                    val docId = cur.getString(0) ?: continue
                    val name = cur.getString(1) ?: continue
                    if (name == ".nomedia") { hasNoMedia = true; continue }

                    if (!showHidden && name.startsWith(".")) continue

                    val mime = cur.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        dirs.add(SubDir(docId, name))
                        continue
                    }
                    val (type, fileMime) = MediaFormats.classify(name) ?: continue
                    files.add(RawFile(docId, name, type, fileMime, cur.getLong(3), cur.getLong(4) / 1000L))
                }
            }
            true
        }.onFailure {

            if (it is kotlinx.coroutines.CancellationException) throw it
            log.warn("SafScan", "children query failed: $dirPath", it)
            if (depth == 0 && it is SecurityException) rootAccessDenied = true

            errors = errors + (dirPath.ifEmpty { dirDocId } + ": " + (it.message ?: "query failed"))
        }.getOrNull() == true
        if (!ok) {
            incomplete = true
            return
        }

        if (hasNoMedia) return

        for (f in files) {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, f.docId)
            out.add(
                MediaEntity(
                    key = docUri.toString(),
                    type = f.type,
                    uri = docUri.toString(),
                    displayName = f.name,
                    artist = null,
                    sortKey = Normalize.naturalKey(f.name),
                    searchKey = Normalize.searchKey(f.name),
                    durationMs = 0L,
                    sizeBytes = f.size,
                    dateModifiedSec = f.lastModSec,
                    mime = f.mime,
                    volume = volumeKey,
                    source = 1,
                    folderPath = dirPath,
                    dupKey = MediaStoreScanner.dupKey(f.size, 0L)
                )
            )
        }
        for (d in dirs) {
            walk(
                treeUri, d.docId, volumeKey,
                if (dirPath.isEmpty()) d.name else "$dirPath/${d.name}",
                out, depth + 1, visited
            )
        }
    }

}
