package app.player.data.source

import app.player.core.log.AppLogger
import app.player.core.model.SubtitleFormats
import app.player.core.suspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class DurableSubtitleStore(
    private val cacheDir: File,
    private val durableDir: File,
    private val openBytes: (String) -> ByteArray?,

    private val resolveDisplayName: suspend (String) -> String? = { null },
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) : app.player.domain.DurableSubtitleRepository {

    init {

        sweepOrphanTmp()
    }

    override suspend fun contentDisplayName(uriString: String): String? =
        resolveDisplayName(uriString)

    override suspend fun persistFor(
        mediaKey: String,
        uriString: String,
        displayName: String?
    ): String = withContext(Dispatchers.IO) {
        if (!needsCopy(cacheDir, uriString)) return@withContext uriString
        val bytes = suspendCatching { openBytes(uriString) }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            log.warn(TAG, "persistFor: could not read cached subtitle, keeping original URI")
            return@withContext uriString
        }
        persistBytes(mediaKey, uriString, bytes, displayName)
    }

    override suspend fun persistBytes(
        mediaKey: String,
        uriString: String,
        bytes: ByteArray,
        displayName: String?
    ): String =
        withContext(Dispatchers.IO) {
            if (bytes.isEmpty()) {
                log.warn(TAG, "persistBytes: empty subtitle, keeping original URI")
                return@withContext uriString
            }
            val target = fileFor(mediaKey, extOf(uriString, displayName))
            val copied = suspendCatching {
                durableDir.mkdirs()

                val tmp = File(target.parentFile, target.name + ".tmp")

                writeDurable(tmp, bytes)
                if (!tmp.renameTo(target)) {

                    writeDurable(target, bytes)
                    tmp.delete()
                }
            }.isSuccess
            if (!copied) {
                log.warn(TAG, "persistBytes: durable copy failed, keeping original URI")
                return@withContext uriString
            }

            suspendCatching {
                matchingFiles(mediaKey).filterNot { it.name == target.name }.forEach { stale ->
                    if (!stale.delete()) log.warn(TAG, "persistBytes: could not remove stale copy ${stale.name}")
                }
            }.onFailure { log.warn(TAG, "persistBytes: stale copy cleanup failed", it) }
            fileUriOf(target)
        }

    override suspend fun releaseFor(mediaKey: String) = withContext(Dispatchers.IO) {
        deleteFor(mediaKey)
    }

    fun onKeyRemoved(mediaKey: String) = deleteFor(mediaKey)

    /**
     * Idempotent: returns true when the durable file for [newKey] is in place afterwards,
     * including when a previous attempt already moved it (crash between file move and Room update).
     * Never overwrites an existing destination.
     */
    fun onKeyRenamed(oldKey: String, newKey: String): Boolean {
        if (oldKey == newKey) return true
        var done = false
        suspendCatching {
            val old = matchingFiles(oldKey).firstOrNull()
            if (old == null) {
                // Old file absent: success only if a valid file already exists under the new key.
                done = matchingFiles(newKey).any { it.length() > 0L }
                return@suspendCatching
            }
            val ext = old.name.substringAfterLast('.', "")
                .takeIf { it.lowercase() in KNOWN_EXT } ?: "srt"
            val target = File(durableDir, hashOf(newKey) + "." + ext)
            if (target.exists()) {
                log.warn(TAG, "onKeyRenamed: destination exists; leaving file under old key")
                return@suspendCatching
            }
            done = old.renameTo(target)
            if (!done) {
                log.warn(TAG, "onKeyRenamed: rename failed; leaving file under old key")
            }
        }.onFailure { log.warn(TAG, "onKeyRenamed failed", it) }
        return done
    }

    private fun deleteFor(mediaKey: String) {
        suspendCatching {
            matchingFiles(mediaKey).forEach { it.delete() }
        }.onFailure { log.warn(TAG, "release failed", it) }
    }

    private fun writeDurable(file: File, bytes: ByteArray) {
        java.io.FileOutputStream(file).use { fos ->
            fos.write(bytes)
            fos.fd.sync()
        }
    }

    private fun sweepOrphanTmp() {
        suspendCatching {
            val dir = durableDir
            if (!dir.isDirectory) return
            dir.listFiles { f -> f.isFile && f.name.endsWith(TMP_SUFFIX) }
                ?.forEach { tmp ->
                    if (!tmp.delete()) log.warn(TAG, "startup sweep: could not remove ${tmp.name}")
                }
        }.onFailure { log.warn(TAG, "startup tmp sweep failed", it) }
    }

    private fun matchingFiles(mediaKey: String): List<File> {
        val dir = durableDir
        if (!dir.isDirectory) return emptyList()
        val prefix = hashOf(mediaKey) + "."
        val all = dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) }?.toList() ?: emptyList()
        val staleTmpCutoff = System.currentTimeMillis() - STALE_TMP_MS
        all.filter { it.name.endsWith(TMP_SUFFIX) && it.lastModified() < staleTmpCutoff }
            .forEach { tmp ->
                if (!tmp.delete()) log.warn(TAG, "matchingFiles: could not remove stale temp ${tmp.name}")
            }
        return all.filterNot { it.name.endsWith(TMP_SUFFIX) }
    }

    private fun fileFor(mediaKey: String, ext: String): File = File(durableDir, hashOf(mediaKey) + "." + ext)

    companion object {
        private const val TAG = "DurableSubs"

        private const val TMP_SUFFIX = ".tmp"

        private const val STALE_TMP_MS = 60L * 60 * 1000

        fun needsCopy(cacheDir: File, uriString: String): Boolean {
            if (!uriString.startsWith("file:")) return false
            val path = pathOf(uriString) ?: return false
            return suspendCatching {
                val p = File(path).canonicalPath
                val cache = cacheDir.canonicalPath
                p.startsWith(cache + File.separator)
            }.getOrDefault(false)
        }

        fun hashOf(mediaKey: String): String {
            val d = MessageDigest.getInstance("SHA-256")
            return d.digest(mediaKey.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.substring(0, 16)
        }

        fun remappedExtSubUri(oldKey: String, newKey: String, uriString: String?): String? {
            if (uriString == null || !uriString.startsWith("file://")) return null
            val name = uriString.substringAfterLast('/', "")
            if (!name.startsWith(hashOf(oldKey) + ".")) return null
            val ext = name.substringAfterLast('.', "")
            if (ext.isEmpty()) return null
            val dir = uriString.substringBeforeLast('/')
            if (dir.isEmpty() || dir == uriString) return null
            return dir + "/" + hashOf(newKey) + "." + ext
        }

        fun pathOf(uriString: String): String? {
            val raw = uriString.removePrefix("file://").substringBefore('?')
            if (raw.isEmpty() || raw == uriString) return null
            return decodePercentUtf8(raw)
        }

        internal fun decodePercentUtf8(raw: String): String {
            if ('%' !in raw) return raw
            val out = java.io.ByteArrayOutputStream(raw.length + 16)
            var plainStart = 0
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '%' && i + 2 < raw.length) {
                    val hi = hexDigitValue(raw[i + 1])
                    val lo = hexDigitValue(raw[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        if (i > plainStart) {
                            out.write(raw.substring(plainStart, i).toByteArray(Charsets.UTF_8))
                        }
                        out.write((hi shl 4) or lo)
                        i += 3
                        plainStart = i
                        continue
                    }
                }
                i++
            }
            if (plainStart < raw.length) {
                out.write(raw.substring(plainStart).toByteArray(Charsets.UTF_8))
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        private fun hexDigitValue(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        internal fun extOf(uriString: String, displayName: String? = null): String {
            val name = if (uriString.startsWith("content://") && displayName != null) {
                displayName.substringAfterLast('/', displayName)
            } else {
                (pathOf(uriString) ?: uriString).substringAfterLast('/', "")
            }
            val ext = name.substringAfterLast('.', "").lowercase()
            return if (ext in KNOWN_EXT) ext else "srt"
        }

        internal fun fileUriOf(f: File): String = "file://" + f.absolutePath

        private val KNOWN_EXT = SubtitleFormats.TEXT_EXT
    }
}
