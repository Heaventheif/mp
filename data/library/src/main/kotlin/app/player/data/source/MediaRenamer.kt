package app.player.data.source

import app.player.core.suspendCatching
import app.player.core.model.Normalize
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore

object MediaRenamer {

    fun rename(context: Context, uri: Uri, displayName: String): Uri? =
        renameWithName(context, uri, displayName)?.first

    /** Renames and returns the URI plus the actual name chosen by the provider. */
    fun renameWithName(context: Context, uri: Uri, displayName: String): Pair<Uri, String>? {
        return when {
            uri.authority?.endsWith(".documents") == true || uri.path?.startsWith("/tree/") == true ->
                renameSaf(context, uri, displayName)

            else -> renameMediaStore(context, uri, displayName)
        }
    }

    private fun renameSaf(context: Context, uri: Uri, displayName: String): Pair<Uri, String>? =
        suspendCatching {
            val renamed = DocumentsContract.renameDocument(context.contentResolver, uri, displayName)
                ?: return@suspendCatching null
            val actual = queryDisplayName(context, renamed) ?: displayName
            renamed to actual
        }.getOrNull()

    private fun queryDisplayName(context: Context, uri: Uri): String? = suspendCatching {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null }
    }.getOrNull()

    /** API < 29: never overwrite a different existing file. */
    internal fun canReplaceFile(oldFile: java.io.File, newFile: java.io.File): Boolean {
        if (!newFile.exists()) return true
        return runCatching { oldFile.canonicalPath == newFile.canonicalPath }.getOrDefault(false)
    }

    private fun renameMediaStore(context: Context, uri: Uri, displayName: String): Pair<Uri, String>? {
        if (Build.VERSION.SDK_INT < 29) {

            val dataPath = suspendCatching {
                context.contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null
                )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: return null
            if (dataPath.isNullOrBlank()) return null
            val oldFile = java.io.File(dataPath)
            val newFile = java.io.File(oldFile.parentFile ?: return null, displayName)
            if (!canReplaceFile(oldFile, newFile)) return null
            if (!suspendCatching { oldFile.renameTo(newFile) }.getOrDefault(false)) return null

            suspendCatching {
                val values = android.content.ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.DATA, newFile.absolutePath)
                }
                context.contentResolver.update(uri, values, null, null)
            }
            return uri to displayName
        }
        val values = android.content.ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        }
        val count = context.contentResolver.update(uri, values, null, null)
        if (count <= 0) return null
        // MediaStore may disambiguate the name (e.g. "name (1).mkv").
        val actual = queryDisplayName(context, uri) ?: displayName
        return uri to actual
    }

    fun createWriteRequest(context: Context, uri: Uri): android.content.IntentSender? = suspendCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val request = MediaStore.createWriteRequest(context.contentResolver, listOf(uri))
            request.intentSender
        } else null
    }.getOrNull()

    fun isValidName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (Normalize.utf8Bytes(trimmed) > Normalize.MAX_FILE_NAME_BYTES) return false
        if (trimmed == "." || trimmed == "..") return false

        if (trimmed.any { it.code < 0x20 || it in "/\\:*?\"<>|\n\r" }) return false
        return true
    }

    fun buildNewName(originalName: String, input: String): String {
        val clean = input.trim().trimEnd('.')
        if (clean.isEmpty()) return input
        val originalExt = originalName.substringAfterLast('.', "")
        return if (originalExt.isNotEmpty() && app.player.core.model.MediaFormats.classify(clean) == null) {
            "$clean.$originalExt"
        } else clean
    }
}
