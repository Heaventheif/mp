package io.ffmedia3.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Adapts a Media3 [ExtractorInput] to the random-access interface the native demuxer expects.
 *
 * `ExtractorInput` can only move forward, but demuxers frequently seek backwards while probing
 * (for instance to return to the start after reading the end of the file). The reader therefore
 * keeps the first [MAX_CACHE_SIZE] bytes of the most recent Media3 seek position in memory. Any
 * seek outside that window is reported as impossible, and the extractor asks Media3 to re-open
 * the data source at the requested position instead.
 *
 * Two positions are tracked: [current], where the demuxer believes the source is, and
 * [inputPosition], where the Media3 input really is. They differ only while cached bytes are
 * served. Reading past the cache continues from the input, which works only if the input still
 * sits exactly at the end of the cache; once the cache is full and the input has moved beyond
 * it, it can never come back, so seeks into the cache are refused from then on (the demuxer
 * then asks for the source to be re-opened). Serving them anyway would silently hand the
 * demuxer bytes from a later position once the cache ran out.
 */
@UnstableApi
internal class ExtractorInputReader(private val input: ExtractorInput) : NativeReader {

    private var cache = ByteArray(INITIAL_CACHE_SIZE)
    private var cacheBase = 0L
    private var cacheLength = 0
    private var current = 0L
    private var inputPosition = 0L
    private val scratch = ByteArray(64 * 1024)

    init {
        current = input.position
        inputPosition = current
    }

    /** Must be called after Media3 repositioned the input to [position]. */
    fun onRepositioned(position: Long) {
        current = position
        inputPosition = position
        cacheBase = position
        cacheLength = 0
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteBuffer, size: Int): Int {
        if (size <= 0) return 0  // nothing requested: not an end-of-input report
        val cachedEnd = cacheBase + cacheLength
        var read = 0
        if (current >= cacheBase && current < cachedEnd) {
            val offsetInCache = (current - cacheBase).toInt()
            read = minOf(size, cacheLength - offsetInCache)
            buffer.put(cache, offsetInCache, read)
            current += read
        }
        var idleReads = 0
        while (read < size) {
            val requested = minOf(scratch.size, size - read)
            val n = input.read(scratch, 0, requested)
            if (n == C_RESULT_END_OF_INPUT) {
                return if (read == 0) -1 else read
            }
            if (n == 0) {
                // ExtractorInput.read() returns 0 only for a zero-length request. A source that
                // keeps returning nothing would otherwise spin this loop forever; the error
                // surfaces as a demuxer I/O error instead.
                if (++idleReads > MAX_IDLE_READS) {
                    throw IOException("The data source returned no data $MAX_IDLE_READS times in a row")
                }
                continue
            }
            idleReads = 0
            buffer.put(scratch, 0, n)
            appendToCache(scratch, n)
            current += n
            inputPosition += n
            read += n
        }
        return read
    }

    private fun appendToCache(data: ByteArray, length: Int) {
        if (current != cacheBase + cacheLength) {
            // Non-contiguous read (after a forward skip): restart the cache here.
            cacheBase = current
            cacheLength = 0
        }
        if (cacheLength + length > MAX_CACHE_SIZE) return
        if (cache.size < cacheLength + length) {
            cache = cache.copyOf(maxOf(cache.size * 2, cacheLength + length))
        }
        System.arraycopy(data, 0, cache, cacheLength, length)
        cacheLength += length
    }

    override fun seek(position: Long): Long {
        val cachedEnd = cacheBase + cacheLength
        if (position >= cacheBase && position < cachedEnd) {
            // Served from the cache. The bytes behind the cache are read from the input, which
            // must still be positioned at the cache end for that; it is not anymore once the
            // cache is full and reading has continued past it.
            if (inputPosition != cachedEnd) return -1
            current = position
            return position
        }
        if (position == inputPosition) {
            current = position
            return position
        }
        if (position < inputPosition) return -1
        val distance = position - inputPosition
        if (distance > MAX_FORWARD_SKIP) return -1
        return try {
            var remaining = distance
            var idleSkips = 0
            while (remaining > 0) {
                val skipped = input.skip(remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                if (skipped <= 0) {
                    if (++idleSkips > MAX_IDLE_READS) return -1
                    continue
                }
                idleSkips = 0
                remaining -= skipped
            }
            cacheBase = position
            cacheLength = 0
            current = position
            inputPosition = position
            position
        } catch (e: IOException) {
            -1
        }
    }

    // ExtractorInput reports an unknown length as -1, which is also what the native reader expects.
    override fun size(): Long = input.length

    private companion object {
        private const val INITIAL_CACHE_SIZE = 1024 * 1024
        private const val MAX_CACHE_SIZE = 8L * 1024 * 1024
        private const val MAX_FORWARD_SKIP = 1024L * 1024
        private const val MAX_IDLE_READS = 100
        private const val C_RESULT_END_OF_INPUT = -1
    }
}
