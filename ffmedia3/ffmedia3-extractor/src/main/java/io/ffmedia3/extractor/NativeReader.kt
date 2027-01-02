package io.ffmedia3.extractor

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * A byte range source handed to the FFmpeg demuxer. Implementations must be safe to call from a
 * single thread at a time; [FfmpegExtractor] calls its reader on the loading thread and
 * [io.ffmedia3.media.MediaInfoReader] on whichever thread it was opened and used from.
 *
 * The native side calls [read], [seek] and [size] by name, so implementations keep these names
 * in a minified build (see the module's consumer rules).
 */
@UnstableApi
interface NativeReader {
    /**
     * Reads up to [size] bytes into [buffer] at its current position. Returns the number of bytes
     * read, or `-1` at the end of the input (the demuxer treats `0` as the end as well; it never
     * means "nothing available yet"). A read that cannot make progress must fail (throw or
     * return a negative value other than `-1`): FFmpeg asks again immediately otherwise.
     */
    fun read(buffer: ByteBuffer, size: Int): Int

    /**
     * Repositions the source to the absolute byte [position]. Returns the new position, or `-1`
     * if the source cannot seek there (the demuxer then asks its owner to re-open the source).
     */
    fun seek(position: Long): Long

    /** Total length in bytes, or `-1` if unknown. */
    fun size(): Long
}
