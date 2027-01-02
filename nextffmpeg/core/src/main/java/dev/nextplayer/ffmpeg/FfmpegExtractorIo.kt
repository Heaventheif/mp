package dev.nextplayer.ffmpeg

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput

/**
 * Byte source the native demuxer reads through. The native side wraps it in
 * an AVIOContext (see `extractor_jni.cpp`).
 */
@UnstableApi
internal interface FfmpegExtractorIo {
    /**
     * Reads up to [length] bytes at the current demuxer position into
     * `buffer[offset..]`. Returns the number of bytes read, [READ_SEEK_NEEDED]
     * when the input has to be repositioned first, or [END_OF_INPUT].
     */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int

    /**
     * Moves the demuxer position. [whence] is 0 (set), 1 (current), 2 (end)
     * or [AVSEEK_SIZE]. Returns the new position, or the input length for
     * [AVSEEK_SIZE]. A negative value reports an error; [SEEK_NEEDED] when the
     * input has to be repositioned first.
     */
    fun seek(offset: Long, whence: Int): Long

    companion object {
        /** Returned by [read]. */
        const val END_OF_INPUT = -1
        const val READ_SEEK_NEEDED = -2
        /** Returned by [seek]. */
        const val SEEK_NEEDED = -2L
        const val AVSEEK_SIZE = 0x10000
    }
}

/**
 * LRU cache of file regions, in chunks, for the demuxer's re-reads.
 *
 * Media3 only reads an [ExtractorInput] forwards. A demuxer, however, reads
 * an index at the end of a file and then returns to the middle, or re-reads
 * a header. This cache serves such backward reads without reopening the
 * input. Only the first [FfmpegExtractorInput.prefixCacheBytes] of the file
 * and regions already visited are stored; forward reads of new packet data
 * are not, so the cache stays small on long files.
 */
@UnstableApi
internal class FfmpegByteCache(private val maxBytes: Long, private val chunkSize: Int = DEFAULT_CHUNK_SIZE) {

    private class Chunk(val data: ByteArray) {
        // Valid byte range [start, end) of the chunk; empty until stored.
        var start = data.size
        var end = 0
        val size: Int get() = maxOf(0, end - start)
    }

    // Access order keeps the least recently used chunk first for eviction.
    private val chunks = LinkedHashMap<Long, Chunk>(16, 0.75f, true)
    private var totalBytes = 0L

    @Synchronized
    fun clear() {
        chunks.clear()
        totalBytes = 0
    }

    /** Stores [length] bytes of data read at [position]. */
    @Synchronized
    fun store(position: Long, data: ByteArray, offset: Int, length: Int) {
        if (maxBytes <= 0 || length <= 0) return
        var remaining = length
        var source = offset
        var at = position
        while (remaining > 0) {
            val index = at / chunkSize
            val inChunk = (at % chunkSize).toInt()
            val count = minOf(remaining, chunkSize - inChunk)
            val chunk = chunks.getOrPut(index) { Chunk(ByteArray(chunkSize)) }
            System.arraycopy(data, source, chunk.data, inChunk, count)
            // The data of a chunk arrives in reading order, so the valid
            // range grows outward from its first byte. A gap would need a
            // bitmap per chunk.
            chunk.start = minOf(chunk.start, inChunk)
            chunk.end = maxOf(chunk.end, inChunk + count)
            at += count
            source += count
            remaining -= count
        }
        // Account for growth, then evict the least recently used chunks.
        totalBytes = chunks.values.sumOf { it.size.toLong() }
        val iterator = chunks.entries.iterator()
        while (totalBytes > maxBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            totalBytes -= eldest.value.size
            iterator.remove()
        }
    }

    /**
     * Copies cached bytes at [position] into `target[offset..]`. Returns the
     * number of bytes copied, which may be less than [length]; zero when
     * nothing is cached at [position].
     */
    @Synchronized
    fun read(position: Long, target: ByteArray, offset: Int, length: Int): Int {
        val index = position / chunkSize
        val chunk = chunks[index] ?: return 0
        val inChunk = (position % chunkSize).toInt()
        if (inChunk < chunk.start || inChunk >= chunk.end) return 0
        val count = minOf(length, chunk.end - inChunk)
        System.arraycopy(chunk.data, inChunk, target, offset, count)
        return count
    }

    /** Whether at least one byte at [position] is cached. */
    @Synchronized
    fun covers(position: Long): Boolean {
        val chunk = chunks[position / chunkSize] ?: return false
        val inChunk = (position % chunkSize).toInt()
        return inChunk >= chunk.start && inChunk < chunk.end
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 64 * 1024
    }
}

/**
 * Serves the demuxer's reads from the current [ExtractorInput] and the byte
 * cache, and tracks the position the demuxer believes it is at.
 *
 * The demuxer position and the real input position differ while cached bytes
 * are served. When the demuxer then needs a byte that is neither next in the
 * input nor cached, the read or seek reports [FfmpegExtractorIo.SEEK_NEEDED]
 * and records [pendingSeekPosition]. The extractor returns `RESULT_SEEK` to
 * Media3 with that position; Media3 reopens the input there and the next
 * `attach` aligns both positions again.
 */
@UnstableApi
internal class FfmpegExtractorInput(private val cache: FfmpegByteCache) : FfmpegExtractorIo {

    private var input: ExtractorInput? = null
    private var demuxerPosition = 0L
    private var attachedPosition = POSITION_UNSET
    private var highestRealPosition = 0L
    private var length = LENGTH_UNSET

    /** Position the next read or seek needs, when [FfmpegExtractorIo.SEEK_NEEDED] was returned. */
    var pendingSeekPosition: Long = POSITION_UNSET
        private set

    /**
     * While sniffing, bytes come from the peek buffer of the input so that
     * sniffing consumes nothing. The demuxer position then equals the peek
     * position, which starts at the input position.
     */
    var peekMode = false

    val position: Long get() = demuxerPosition

    /** Whether the input reports its total length; seeking needs it. */
    val lengthKnown: Boolean get() = length >= 0

    /**
     * Binds the input for one [androidx.media3.extractor.Extractor.read] call.
     * Returns true when the input is at a different position than at the
     * previous call, which means Media3 repositioned (or reopened) it.
     */
    fun attach(newInput: ExtractorInput): Boolean {
        val previous = attachedPosition
        input = newInput
        val real = newInput.position
        length = newInput.length
        attachedPosition = real
        if (real > highestRealPosition) highestRealPosition = real
        return real != previous
    }

    /** Call after attach() reported a reposition: the demuxer continues at the input position. */
    fun alignToInput() {
        input?.let { demuxerPosition = it.position }
        pendingSeekPosition = POSITION_UNSET
    }

    fun detach() {
        input = null
        attachedPosition = POSITION_UNSET
    }

    fun clearCache() = cache.clear()

    @OptIn(UnstableApi::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val current = input ?: return FfmpegExtractorIo.END_OF_INPUT
        if (this.length >= 0 && demuxerPosition >= this.length && !peekMode) {
            return FfmpegExtractorIo.END_OF_INPUT
        }
        if (peekMode) return peek(current, buffer, offset, length)
        val real = current.position
        if (demuxerPosition == real) {
            val count = current.read(buffer, offset, length)
            if (count == C.RESULT_END_OF_INPUT) return FfmpegExtractorIo.END_OF_INPUT
            if (count > 0 && shouldCache(demuxerPosition)) cache.store(demuxerPosition, buffer, offset, count)
            demuxerPosition += count
            if (demuxerPosition > highestRealPosition) highestRealPosition = demuxerPosition
            return count
        }
        val served = cache.read(demuxerPosition, buffer, offset, length)
        if (served > 0) {
            demuxerPosition += served
            return served
        }
        pendingSeekPosition = demuxerPosition
        return FfmpegExtractorIo.READ_SEEK_NEEDED
    }

    @OptIn(UnstableApi::class)
    private fun peek(current: ExtractorInput, buffer: ByteArray, offset: Int, length: Int): Int {
        if (demuxerPosition != current.peekPosition) {
            // A seek during sniffing can only be served from the cache.
            val served = cache.read(demuxerPosition, buffer, offset, length)
            if (served > 0) {
                demuxerPosition += served
                return served
            }
            pendingSeekPosition = demuxerPosition
            return FfmpegExtractorIo.READ_SEEK_NEEDED
        }
        val count = current.peek(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT) return FfmpegExtractorIo.END_OF_INPUT
        if (count > 0) {
            cache.store(demuxerPosition, buffer, offset, count)
            current.advancePeekPosition(count)
            demuxerPosition += count
        }
        return count
    }

    override fun seek(offset: Long, whence: Int): Long {
        if (whence == FfmpegExtractorIo.AVSEEK_SIZE) return length
        val target = when (whence) {
            SEEK_SET -> offset
            SEEK_CUR -> demuxerPosition plusSaturating offset
            SEEK_END -> if (length < 0) return -ENOSYS else length plusSaturating offset
            else -> return -EINVAL
        }
        if (target < 0 || (length >= 0 && target > length)) return -EINVAL
        val current = input ?: return -EIO
        val real = if (peekMode) current.peekPosition else current.position
        // The end of a known input is a valid position (reads return EOF).
        val canServe = target == real || (length >= 0 && target == length) || cache.covers(target)
        if (!canServe) {
            pendingSeekPosition = target
            return FfmpegExtractorIo.SEEK_NEEDED
        }
        demuxerPosition = target
        return target
    }

    // Re-reads below the highest position reached so far are index or header
    // lookups and are worth caching; the file prefix is always cached.
    private fun shouldCache(position: Long): Boolean =
        position < prefixCacheBytes || position < highestRealPosition

    private infix fun Long.plusSaturating(other: Long): Long {
        val sum = this + other
        if ((this xor other) < 0L || (this xor sum) >= 0L) return sum
        return if (this > 0) Long.MAX_VALUE else Long.MIN_VALUE
    }

    companion object {
        private const val SEEK_SET = 0
        private const val SEEK_CUR = 1
        private const val SEEK_END = 2
        private const val EINVAL = 22L
        private const val EIO = 5L
        private const val ENOSYS = 38L
        private const val POSITION_UNSET = Long.MIN_VALUE + 1
        private const val LENGTH_UNSET = -1L

        /** Start of the file that stays cached for header and index lookups. */
        const val prefixCacheBytes = 8L * 1024 * 1024

        /** Default cache size: the prefix plus room for one index region. */
        const val DEFAULT_CACHE_BYTES = 32L * 1024 * 1024
    }
}
