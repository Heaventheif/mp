package dev.nextplayer.ffmpeg

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.util.UnstableApi
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Reads media information and makes thumbnails with one open FFmpeg session.
 *
 * The source is opened once by [open]. [mediaInfo] probes the streams of that
 * open container and [thumbnailAt] seeks and decodes a frame from the same
 * open container, so neither call reopens the file or reopens a content Uri.
 * Instances are thread-safe; close the session with [close] or `use { }`.
 *
 * ```kotlin
 * FfmpegMediaSession.open(context, uri).use { media ->
 *     val info = media.mediaInfo()
 *     val thumbnail = media.thumbnailAt(timeMs = info.durationMs / 3)
 * }
 * ```
 */
@UnstableApi
class FfmpegMediaSession private constructor(handle: Long) : Closeable {

    private val lease = NativeHandleReaper.register(this, handle, FfmpegNative::nativeMediaRelease)
    private var cachedInfo: FfmpegMediaInfo? = null

    /** Media information for the open source. The first call probes the streams. */
    @Synchronized
    fun mediaInfo(): FfmpegMediaInfo {
        cachedInfo?.let { return it }
        val nativeHandle = requireHandle()
        val formatValues = FfmpegNative.nativeMediaGetFormatInfo(nativeHandle)
        require(formatValues.size >= FORMAT_FIELD_COUNT) { "FFmpeg returned incomplete format information." }

        val metadata = LinkedHashMap<String, String>()
        var i = FORMAT_FIELD_COUNT
        while (i + 1 < formatValues.size) {
            metadata[formatValues[i]] = formatValues[i + 1]
            i += 2
        }

        val streams = ArrayList<MediaStream>()
        val streamCount = FfmpegNative.nativeMediaGetStreamCount(nativeHandle)
        for (streamIndex in 0 until streamCount) {
            parseStream(nativeHandle, streamIndex)?.let { streams.add(it) }
        }

        val chapters = ArrayList<Chapter>()
        val chapterCount = FfmpegNative.nativeMediaGetChapterCount(nativeHandle)
        for (chapterIndex in 0 until chapterCount) {
            val values = FfmpegNative.nativeMediaGetChapterInfo(nativeHandle, chapterIndex)
            if (values.size >= 4) {
                chapters.add(Chapter(values[0].toIntOrNull() ?: chapterIndex, values[1].toLongOrNull() ?: 0L, values[2].toLongOrNull() ?: 0L, values[3].ifEmpty { null }))
            }
        }

        val info = FfmpegMediaInfo(
            formatName = formatValues[0],
            formatLongName = formatValues[1],
            durationMs = formatValues[2].toLongOrNull() ?: 0L,
            bitRate = formatValues[3].toLongOrNull() ?: 0L,
            sizeBytes = formatValues[4].toLongOrNull() ?: 0L,
            streams = streams,
            chapters = chapters,
            metadata = metadata,
        )
        cachedInfo = info
        return info
    }

    /** Source duration in milliseconds, or 0 when unknown. */
    val durationMs: Long get() = mediaInfo().durationMs

    /**
     * Decodes a video frame at [timeMs] on the existing open source and scales
     * it to fit [maxWidth] x [maxHeight]. Negative [timeMs] picks one third of
     * the duration. Returns null when the source has no decodable video stream.
     * Display rotation is applied to the bitmap.
     */
    @Synchronized
    fun thumbnailAt(timeMs: Long = -1L, maxWidth: Int = 640, maxHeight: Int = 640): Bitmap? {
        require(maxWidth > 0 && maxHeight > 0) { "maxWidth and maxHeight must be positive." }
        return FfmpegNative.nativeMediaGetThumbnail(requireHandle(), timeMs, maxWidth, maxHeight)
    }

    /** Releases the native session, its open source and any cached decoder. */
    @Synchronized
    override fun close() {
        lease.release()
        cachedInfo = null
    }

    /** Alias for [close], matching Android media retriever naming. */
    fun release() = close()

    @Synchronized
    private fun requireHandle(): Long {
        val handle = lease.value
        check(handle != 0L) { "The media session is closed." }
        return handle
    }

    private fun parseStream(nativeHandle: Long, streamIndex: Int): MediaStream? {
        val v = FfmpegNative.nativeMediaGetStreamInfo(nativeHandle, streamIndex)
        if (v.size < STREAM_FIELD_COUNT) return null
        val type = v[0].toIntOrNull() ?: return null
        val index = v[1].toIntOrNull() ?: return null
        val bitRate = v[7].toLongOrNull() ?: 0L
        val disposition = v[8].toIntOrNull() ?: 0
        return when (type) {
            STREAM_TYPE_VIDEO -> VideoStream(
                index = index,
                codecName = v[2],
                codecLongName = v[3],
                profile = v[4].ifEmpty { null },
                language = v[5].ifEmpty { null },
                title = v[6].ifEmpty { null },
                bitRate = bitRate,
                disposition = disposition,
                width = v[9].toIntOrNull() ?: 0,
                height = v[10].toIntOrNull() ?: 0,
                rotationDegrees = v[11].toIntOrNull() ?: 0,
                frameRate = v[12].toDoubleOrNull() ?: 0.0,
                pixelFormat = v[13].ifEmpty { null },
            )
            STREAM_TYPE_AUDIO -> AudioStream(
                index = index,
                codecName = v[2],
                codecLongName = v[3],
                profile = v[4].ifEmpty { null },
                language = v[5].ifEmpty { null },
                title = v[6].ifEmpty { null },
                bitRate = bitRate,
                disposition = disposition,
                sampleRate = v[14].toIntOrNull() ?: 0,
                channels = v[15].toIntOrNull() ?: 0,
                channelLayout = v[16].ifEmpty { null },
                sampleFormat = v[17].ifEmpty { null },
            )
            STREAM_TYPE_SUBTITLE -> SubtitleStream(
                index = index,
                codecName = v[2],
                codecLongName = v[3],
                profile = v[4].ifEmpty { null },
                language = v[5].ifEmpty { null },
                title = v[6].ifEmpty { null },
                bitRate = bitRate,
                disposition = disposition,
                isBitmapSubtitle = v[18] == "1",
            )
            else -> null
        }
    }

    companion object {
        private const val FORMAT_FIELD_COUNT = 5
        private const val STREAM_FIELD_COUNT = 19
        private const val STREAM_TYPE_VIDEO = 0
        private const val STREAM_TYPE_AUDIO = 1
        private const val STREAM_TYPE_SUBTITLE = 2

        /** Opens a local file path. */
        @JvmStatic
        @Throws(IOException::class)
        fun open(path: String): FfmpegMediaSession {
            if (!FfmpegLibrary.isAvailable()) throw IOException("FFmpeg native library is not available.")
            val handle = FfmpegNative.nativeMediaOpenPath(path)
            if (handle == 0L) throw IOException("Unable to open media source: $path")
            return FfmpegMediaSession(handle)
        }

        /** Opens a local file. */
        @JvmStatic
        @Throws(IOException::class)
        fun open(file: File): FfmpegMediaSession = open(file.absolutePath)

        /**
         * Opens a `file:`, `content:` or `android.resource:` Uri. Content Uris
         * are opened through `ContentResolver` once; the native session keeps
         * its own descriptor so the caller's descriptor can be closed now.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun open(context: Context, uri: Uri): FfmpegMediaSession {
            when (uri.scheme?.lowercase()) {
                null, "" -> {
                    val path = uri.path ?: throw IOException("Uri has no path: $uri")
                    return open(path)
                }
                "file" -> {
                    val path = uri.path ?: throw IOException("Uri has no path: $uri")
                    return open(path)
                }
                "content", "android.resource" -> {
                    if (!FfmpegLibrary.isAvailable()) throw IOException("FFmpeg native library is not available.")
                    try {
                        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
                            ?: throw IOException("Content resolver returned no descriptor for $uri")
                        descriptor.use { afd ->
                            val length = if (afd.length >= 0) afd.length else -1L
                            // detachFd() hands over one owned descriptor. The native
                            // session duplicates it, so close this copy right away.
                            val fd = afd.parcelFileDescriptor.detachFd()
                            val handle = try {
                                FfmpegNative.nativeMediaOpenFd(fd, afd.startOffset, length)
                            } finally {
                                runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
                            }
                            if (handle == 0L) throw IOException("Unable to open media source from Uri: $uri")
                            return FfmpegMediaSession(handle)
                        }
                    } catch (e: FileNotFoundException) {
                        throw IOException("Unable to open media source from Uri: $uri", e)
                    } catch (e: SecurityException) {
                        throw IOException("No permission to read media source from Uri: $uri", e)
                    }
                }
                else -> throw IOException(
                    "Unsupported Uri scheme '${uri.scheme}'. This build opens local files and content Uris; " +
                        "network protocols are not compiled into the bundled FFmpeg.",
                )
            }
        }
    }
}
