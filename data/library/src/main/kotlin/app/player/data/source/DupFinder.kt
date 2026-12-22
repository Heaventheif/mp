package app.player.data.source

import androidx.core.net.toUri

import app.player.core.suspendCatching
import android.content.ContentResolver
import android.net.Uri
import app.player.core.database.MediaDao
import app.player.core.database.DbTransactionRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

object DupFinder {

    const val FAILED_HASH = ""

    /** A computed hash plus the row identity it was computed from. */
    private data class PendingHash(
        val key: String,
        val uri: String,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val hash: String
    )

    private const val MAX_RETRIED_FAILED = 2_000

    // Failed rows are retried once per process so a transient read error is not permanent.
    private val retriedFailed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun markRetried(key: String): Boolean {
        if (retriedFailed.size >= MAX_RETRIED_FAILED) retriedFailed.clear()
        return retriedFailed.add(key)
    }

    suspend fun run(dao: MediaDao, tx: DbTransactionRunner, resolver: ContentResolver) = withContext(Dispatchers.IO) {

        val candidates = dao.dupCandidates()
            .filter { it.dupKey != null }
            .groupBy { it.dupKey }
            .filterValues { it.size > 1 }
            .values
            .flatten()

        // Fix 3 (review): each entry carries the row identity (uri/size/mtime)
        // captured BEFORE hashing, so the write can be skipped if the file
        // changed underneath us.
        var pending = mutableListOf<PendingHash>()

        suspend fun flush() {
            if (pending.isEmpty()) return
            val batch = pending
            pending = mutableListOf()
            tx.withTransaction {
                batch.forEach { p ->
                    // Conditional update: if the row moved on, 0 rows update and
                    // the stale hash is discarded instead of pinned to the new file.
                    dao.updateHashIfUnchanged(p.key, p.uri, p.sizeBytes, p.dateModifiedSec, p.hash)
                }
            }
        }
        for (item in candidates) {

            coroutineContext.ensureActive()
            val stored = item.contentHash
            if (stored != null && !(stored == FAILED_HASH && markRetried(item.key))) continue
            val hash = suspendCatching { hash(resolver, item.uri.toUri(), item.sizeBytes) }.getOrNull()
            if (hash != null) {
                pending += PendingHash(item.key, item.uri, item.sizeBytes, item.dateModifiedSec, hash)
                if (pending.size >= 50) flush()
            } else {
                // FAILED_HASH marks a transient read failure for retry; guarding it
                // with the identity keeps semantics identical for changed files.
                pending += PendingHash(item.key, item.uri, item.sizeBytes, item.dateModifiedSec, FAILED_HASH)
                if (pending.size >= 50) flush()
            }
        }
        flush()
    }

    private fun hash(resolver: ContentResolver, uri: Uri, sizeBytes: Long): String? {
        if (sizeBytes <= 0) return null
        return hashRandomAccess(resolver, uri, sizeBytes) ?: hashSequential(resolver, uri, sizeBytes)
    }

    private fun hashRandomAccess(resolver: ContentResolver, uri: Uri, sizeBytes: Long): String? = suspendCatching {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                hashRandomAccess(ch, sizeBytes)
            }
        }
    }.getOrNull()

    private fun hashSequential(resolver: ContentResolver, uri: Uri, sizeBytes: Long): String? = suspendCatching {
        resolver.openInputStream(uri)?.use { hashSequential(it, sizeBytes) }
    }.getOrNull()

    internal fun hashRandomAccess(channel: FileChannel, sizeBytes: Long): String? {
        if (sizeBytes <= 0) return null
        val window = windowOf(sizeBytes)
        val md = MessageDigest.getInstance("SHA-1")

        fun readAt(pos: Long): ByteArray? {
            val buf = java.nio.ByteBuffer.allocate(window)
            channel.position(pos)
            while (buf.hasRemaining()) if (channel.read(buf) < 0) return null
            return buf.array()
        }
        md.update(readAt(0L) ?: return null)

        if (sizeBytes > 3L * window) md.update(readAt((sizeBytes - window) / 2) ?: return null)
        if (sizeBytes > window) md.update(readAt(sizeBytes - window) ?: return null)
        md.update(longToBytes(sizeBytes))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun hashSequential(input: InputStream, sizeBytes: Long): String? {
        if (sizeBytes <= 0) return null
        val window = windowOf(sizeBytes)
        val md = MessageDigest.getInstance("SHA-1")
        if (sizeBytes <= 2L * window) {
            val all = ByteArray(sizeBytes.toInt())
            if (readFully(input, all) < all.size) return null
            md.update(all, 0, window)
            if (sizeBytes > window) {
                md.update(all, all.size - window, window)
            }
        } else {
            val head = ByteArray(window)
            if (readFully(input, head) < head.size) return null
            md.update(head)

            if (sizeBytes > 3L * window) {
                val midPos = (sizeBytes - window) / 2
                val toMid = midPos - window

                if (!skipFully(input, toMid)) return null
                val mid = ByteArray(window)
                if (readFully(input, mid) < mid.size) return null
                md.update(mid)

                val toTail = sizeBytes - window - midPos - window
                if (!skipFully(input, toTail)) return null
                val tail = ByteArray(window)
                if (readFully(input, tail) < tail.size) return null
                md.update(tail)
            } else {
                val toSkip = sizeBytes - window - window
                if (!skipFully(input, toSkip)) return null
                val tail = ByteArray(window)
                if (readFully(input, tail) < tail.size) return null
                md.update(tail)
            }
        }
        md.update(longToBytes(sizeBytes))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun windowOf(sizeBytes: Long): Int = minOf(64L * 1024L, sizeBytes).toInt()

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }

    internal fun skipFully(input: InputStream, byteCount: Long): Boolean {
        var remaining = byteCount
        if (remaining <= 0L) return true
        val discard = ByteArray(8 * 1024)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }

            val len = minOf(discard.size.toLong(), remaining).toInt()
            val read = input.read(discard, 0, len)
            if (read < 0) return false
            remaining -= read
        }
        return remaining <= 0L
    }

    private fun longToBytes(v: Long): ByteArray {
        val bytes = ByteArray(8)
        for (i in 0..7) bytes[i] = ((v ushr (56 - 8 * i)) and 0xFF).toByte()
        return bytes
    }
}
