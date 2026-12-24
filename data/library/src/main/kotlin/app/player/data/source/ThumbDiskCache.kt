package app.player.data.source

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ThumbDiskCache<T>(
    private val directory: File,
    private val maxBytes: Long,
    private val encode: (T) -> ByteArray?,
    private val decode: (ByteArray) -> T?,

    private val maxEntryBytes: Long = 2L * 1024 * 1024,
) {

    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    private val writeMutex = ReentrantLock()

    private val tmpFile: File get() = File(directory, "tmp-write")

    private fun isEntry(file: File): Boolean = file.isFile && file.name != tmpFile.name

    @Volatile
    private var totalBytes: Long = -1L

    private val generation = java.util.concurrent.atomic.AtomicLong(0L)

    private val touchRefreshMs: Long = 60L * 60 * 1000

    private fun currentTotalBytes(): Long {
        var t = totalBytes
        if (t < 0) {
            t = directory.listFiles()?.filter { isEntry(it) }?.sumOf { it.length() } ?: 0L
            totalBytes = t
        }
        return t
    }

    /** Drops the cached size accounting so the next usage read re-scans the dir. */
    fun invalidateStats() {
        totalBytes = -1L
    }

    fun key(source: Int, type: Int, uri: String, px: Int, dateModifiedSec: Long, sizeBytes: Long): String =
        sha256Hex("v1|$source|$type|$uri|$px|$dateModifiedSec|$sizeBytes")

    fun read(key: String): T? {
        return try {
            val file = fileFor(key)
            if (!file.isFile) return null

            val gen = generation.get()
            val stamp = file.lastModified()

            val len = file.length()
            if (len <= 0L || len > maxEntryBytes) {
                deleteCorrupt(file, len, stamp, gen)
                return null
            }
            val bytes = readExactly(file, len) ?: run {

                deleteCorrupt(file, len, stamp, gen)
                return null
            }
            val value = decode(bytes)
            if (value == null) {

                deleteCorrupt(file, len, stamp, gen)
                null
            } else {

                if (System.currentTimeMillis() - stamp > touchRefreshMs) {
                    file.setLastModified(System.currentTimeMillis())
                }
                value
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteCorrupt(file: File, len: Long, stamp: Long, gen: Long) {
        writeMutex.withLock {
            if (generation.get() != gen) return
            if (file.isFile && file.lastModified() == stamp && file.length() == len) {
                if (file.delete()) {
                    if (totalBytes >= 0) totalBytes = (totalBytes - len).coerceAtLeast(0L)
                }
            }
        }
    }

    private fun readExactly(file: File, len: Long): ByteArray? = try {
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(file), 8 * 1024)).use { input ->
            val bytes = ByteArray(len.toInt())
            var off = 0
            while (off < bytes.size) {
                val n = input.read(bytes, off, bytes.size - off)
                if (n < 0) return@use null
                off += n
            }
            bytes
        }
    } catch (_: Exception) {
        null
    }

    fun write(key: String, value: T) {
        try {
            writeMutex.withLock {
                directory.mkdirs()
                val bytes = encode(value) ?: return
                val target = fileFor(key)

                val replaced = if (target.isFile) target.length() else 0L

                val base = currentTotalBytes()
                val tmp = tmpFile
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {

                    target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.delete()
                        return
                    }
                }

                generation.incrementAndGet()

                totalBytes = base - replaced + bytes.size
                trimToCap(target)
            }
        } catch (_: Exception) {

            totalBytes = -1L
            runCatching { tmpFile.delete() }
        }
    }

    fun sizeBytes(): Long =
        runCatching { directory.listFiles()?.filter { isEntry(it) }?.sumOf { it.length() } ?: 0L }
            .getOrDefault(0L)

    private fun trimToCap(justWritten: File? = null) {
        var total = currentTotalBytes()
        if (total <= maxBytes) return
        val files = directory.listFiles()?.filter { isEntry(it) } ?: run {

            totalBytes = -1L
            return
        }

        total = files.sumOf { it.length() }
        if (total <= maxBytes) {
            totalBytes = total
            return
        }
        for (file in files.filter { it != justWritten }.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            val length = file.length()
            if (file.delete()) total -= length
        }
        if (total > maxBytes && justWritten != null && justWritten.isFile) {
            val length = justWritten.length()
            if (justWritten.delete()) total -= length
        }
        totalBytes = total
    }

    private fun fileFor(key: String): File = File(directory, key)

    private fun sha256Hex(s: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
