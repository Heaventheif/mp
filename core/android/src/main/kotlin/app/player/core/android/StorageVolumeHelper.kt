package app.player.core.android

import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File

object StorageVolumeHelper {

    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    fun primaryVolume(): String = MediaStore.VOLUME_EXTERNAL_PRIMARY

    fun stripStorageRoot(dir: String): String {
        if (!dir.startsWith("/storage/")) return dir
        val after = dir.removePrefix("/storage/")
        val first = after.indexOf('/')
        if (first < 0) return ""
        val segment = after.substring(0, first)
        val rest = after.substring(first + 1)
        if (segment.equals("emulated", ignoreCase = true)) {
            val second = rest.indexOf('/')
            if (second < 0) return ""
            return rest.substring(second + 1)
        }
        return rest
    }

    fun volumeOfDataPath(data: String?): String? {
        if (data.isNullOrBlank()) return null
        return when {
            data.startsWith("/storage/emulated/") -> MediaStore.VOLUME_EXTERNAL_PRIMARY
            data.startsWith("/storage/") ->
                data.removePrefix("/storage/").substringBefore('/').ifBlank { null }
            else -> null
        }
    }

    fun volumeRootDir(volume: String): File = when {
        volume == MediaStore.VOLUME_EXTERNAL_PRIMARY || volume == MediaStore.VOLUME_EXTERNAL ->
            @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()
        else -> resolveStorageDir(volume) ?: File("/storage/$volume")
    }

    private fun resolveStorageDir(id: String): File? =
        listOf(id, id.uppercase(), id.lowercase()).distinct()
            .map { File("/storage/$it") }
            .firstOrNull { it.isDirectory }

    fun docPrefixOfVolume(volume: String): String =
        if (volume.equals(MediaStore.VOLUME_EXTERNAL_PRIMARY, true) ||
            volume.equals("external", true)
        ) "primary" else volume.uppercase()

    fun volumeOfDocPrefix(prefix: String): String? =
        prefix.takeIf { it.isNotBlank() }?.let {
            if (it.equals("primary", true)) MediaStore.VOLUME_EXTERNAL_PRIMARY
            else it.lowercase()
        }

    fun volumeOfMediaStoreUri(uri: Uri): String? =
        uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }

    fun docPrefixRootDir(prefix: String): File =
        if (prefix.equals("primary", true)) {
            @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()
        } else {
            resolveStorageDir(prefix) ?: error("volume root not found")
        }

    fun folderOfDocumentId(docId: String): String =
        docId.substringAfter(':', "").substringBeforeLast('/', "")

    /** Parent of a SAF document id; root-level ids like `primary:a.mp4` map to `primary:`. */
    fun parentDocumentId(docId: String): String = when {
        docId.contains('/') -> docId.substringBeforeLast('/')
        docId.contains(':') -> docId.substringBefore(':') + ":"
        else -> docId
    }

    fun isTreeDocumentUri(uri: Uri): Boolean =
        uri.pathSegments.contains("document") && uri.pathSegments.firstOrNull() == "tree"
}
