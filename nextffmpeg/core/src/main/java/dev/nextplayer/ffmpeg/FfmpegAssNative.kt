package dev.nextplayer.ffmpeg

import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi

/**
 * JNI surface for `libass`-backed ASS/SSA rendering.
 *
 * The functions live in `libnextffmpeg.so` when the loaded main pack includes
 * libass (pack-full), or in `libnextffmpeg_ass.so` when the optional
 * `pack-ass` module is included. Use [FfmpegAss.isAvailable] before calling
 * them.
 */
@UnstableApi
internal object FfmpegAssNative {

    /** Returns true when the loaded library exports the ASS renderer. */
    external fun nativeHasAss(): Boolean

    external fun nativeAssCreate(header: ByteArray, fonts: Array<ByteArray>, fontPaths: Array<String>): Long
    external fun nativeAssLoadScript(handle: Long, script: ByteArray): Boolean
    external fun nativeAssGetEventTimes(handle: Long): LongArray
    external fun nativeAssProcessChunk(handle: Long, eventFields: ByteArray, timeMs: Long, durationMs: Long): Boolean
    external fun nativeAssRender(handle: Long, timeMs: Long, width: Int, height: Int, bounds: IntArray): Bitmap?
    external fun nativeAssFlushEvents(handle: Long)
    external fun nativeAssRelease(handle: Long)
}
