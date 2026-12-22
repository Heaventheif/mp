package app.player.playback.engine.transcode

import app.player.core.suspendCatching
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import app.player.playback.client.TranscodeOutput

object DiskSpaceChecker {

    private const val UNKNOWN_SIZE_RESERVE_BYTES: Long = 500L * 1024 * 1024
    private const val SIZE_MARGIN_FACTOR = 1.2

    suspend fun hasEnoughSpace(context: Context, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val size = querySizeBytes(context, uri)
            val required =
                if (size > 0) (size * SIZE_MARGIN_FACTOR).toLong()
                else UNKNOWN_SIZE_RESERVE_BYTES
            val dir = File(context.cacheDir, TranscodeOutput.OUTPUT_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            dir.usableSpace >= required
        }

    private fun querySizeBytes(context: Context, uri: Uri): Long {
        suspendCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.SIZE), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        val size = cursor.getLong(idx)
                        if (size > 0) return size
                    }
                }
            }
        }
        suspendCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val size = pfd.statSize
                if (size > 0) return size
            }
        }
        return -1L
    }
}
