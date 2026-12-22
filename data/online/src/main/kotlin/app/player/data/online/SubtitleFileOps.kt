package app.player.data.online

import app.player.core.model.Normalize
import app.player.core.model.SubtitleFormats

internal object SubtitleFileOps {

    const val MAX_EXISTING_SUBTITLE_BYTES = 5L * 1024 * 1024

    val ALLOWED_FORMATS = SubtitleFormats.SERVER_FORMATS

    fun readBounded(input: java.io.InputStream, maxBytes: Long): BoundedRead {
        val bytes = app.player.core.readBoundedOrNull(input, maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return if (bytes == null) BoundedRead.TooLarge else BoundedRead.Ok(bytes)
    }

    fun replaceSafely(
        readOld: () -> ByteArray?,
        write: (ByteArray) -> Unit,
        newBytes: ByteArray,

        readBack: (() -> ByteArray?)? = null
    ) {
        val old = readOld()
        try {
            write(newBytes)
            if (readBack != null) {
                val back = readBack()
                if (back == null || !back.contentEquals(newBytes)) {
                    throw java.io.IOException("subtitle write could not be verified")
                }
            }
        } catch (e: Exception) {
            if (old != null) {
                try {
                    write(old)

                    if (readBack != null) {
                        val back = readBack()
                        if (back == null || !back.contentEquals(old)) {
                            throw java.io.IOException("restore could not be verified")
                        }
                    }
                } catch (restore: Exception) {
                    throw java.io.IOException("subtitle write failed and restore failed or unverified", e)
                        .apply { addSuppressed(restore) }
                }
            }
            throw e
        }
    }

    fun writeFullySynced(file: java.io.File, bytes: ByteArray) {
        java.io.FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    fun replaceFileSafely(
        temp: java.io.File,
        target: java.io.File,
        move: (java.io.File, java.io.File) -> Boolean = { from, to -> from.renameTo(to) }
    ) {

        val backup = if (target.exists()) {
            java.io.File.createTempFile(".sub", ".backup", target.parentFile) // short name: stays under the 255-byte limit
        } else null
        var staged = false
        try {
            if (backup != null) {
                backup.delete()
                if (!move(target, backup)) {
                    throw java.io.IOException("could not stage existing subtitle")
                }
                staged = true
            }
            if (!move(temp, target)) {

                throw java.io.IOException("rename failed")
            }
            backup?.delete()
        } catch (e: Exception) {
            if (staged) {

                if (backup != null && backup.exists()) {
                    target.delete()
                    if (!move(backup, target)) {

                        throw java.io.IOException("subtitle replacement and restoration failed", e)
                    }
                    backup.delete()
                } else if (backup != null) {

                    throw java.io.IOException("staging reported success but backup missing", e)
                }
            }
            throw e
        } finally {

            if (!staged) backup?.delete()
            if (temp.exists()) temp.delete()
        }
    }

    fun looksLikeSubtitle(bytes: ByteArray): Boolean =
        app.player.core.model.SubtitleFormats.looksLikeSubtitle(bytes)

    fun subtitleFileName(videoName: String, format: String): String {
        val base = videoName.substringBeforeLast('.', videoName)
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .filter { it.code >= 0x20 }
            .trim().trim('.').ifBlank { "subtitle" }
        val f = format.lowercase().takeIf { it in ALLOWED_FORMATS } ?: "srt"
        val capped = Normalize.truncateUtf8Bytes(
            base, Normalize.MAX_FILE_NAME_BYTES - 1 - f.length
        ).ifBlank { "subtitle" }
        return "$capped.$f"
    }

    fun playerMime(format: String): String =
        app.player.core.android.SubtitleMimeTypes.playerMime(format)

    fun creationMimeFor(name: String, lookupExtension: (String) -> String?): String {
        val ext = name.substringAfterLast('.', "").lowercase()
            .takeIf { it.isNotEmpty() && it in ALLOWED_FORMATS } ?: "srt"
        return lookupExtension(ext) ?: app.player.core.android.SubtitleMimeTypes.playerMime(ext)
    }
}
