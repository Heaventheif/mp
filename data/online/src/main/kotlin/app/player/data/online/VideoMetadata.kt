package app.player.data.online

import app.player.core.suspendCatching
import android.content.Context
import android.net.Uri
import app.player.core.model.PlayerMediaSnapshot
import app.player.core.model.UiMedia
import app.player.core.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class VideoMetadataCollector(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    suspend fun collect(
        uri: Uri,
        fallbackName: String,
        entity: UiMedia?,
        snapshot: PlayerMediaSnapshot?,
        includeHash: Boolean = true
    ): VideoMetadata {
        var meta = VideoMetadata(filename = entity?.displayName?.ifBlank { null } ?: fallbackName)

        meta = suspendCatching { fromSnapshot(meta, snapshot) }.getOrDefault(meta)

        return suspendCatching {
            withContext(Dispatchers.IO) {
                val size = entity?.sizeBytes?.takeIf { it > 0 } ?: statSize(uri)
                val duration = meta.durationMs ?: entity?.durationMs?.takeIf { it > 0 }
                if (!includeHash) {
                    if (size == null && duration == meta.durationMs) meta
                    else meta.copy(sizeBytes = size, durationMs = duration)
                } else {
                    meta.copy(
                        sizeBytes = size,
                        durationMs = duration,
                        hash = size?.let { movieHash(uri, it) }
                    )
                }
            }
        }.getOrDefault(meta)
    }

    private fun fromSnapshot(base: VideoMetadata, snapshot: PlayerMediaSnapshot?): VideoMetadata {
        if (snapshot == null) return base
        var out = base
        snapshot.durationMs?.let { out = out.copy(durationMs = it) }
        if (out.width == null && snapshot.width != null) out = out.copy(
            width = snapshot.width,
            height = snapshot.height,
            fps = snapshot.fps,
            videoCodec = shortCodec(snapshot.videoMimeType)
        )
        return out.copy(
            audioLangs = snapshot.audioLangs,
            embeddedSubLangs = snapshot.embeddedSubLangs
        )
    }

    private fun statSize(uri: Uri): Long? = suspendCatching {
        resolver.openFileDescriptor(uri, "r")?.use { it.statSize.takeIf { s -> s > 0 } }
    }.getOrNull()

    private fun movieHash(uri: Uri, size: Long): String? = suspendCatching {
        if (size < CHUNK) return@suspendCatching null
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                var hash = size
                val buf = ByteBuffer.allocate(CHUNK.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                for (start in longArrayOf(0L, size - CHUNK)) {
                    buf.clear()
                    ch.position(start)
                    while (buf.hasRemaining()) if (ch.read(buf) < 0) return@use null
                    buf.flip()
                    val longs = buf.asLongBuffer()
                    while (longs.hasRemaining()) hash += longs.get()
                }
                String.format(Locale.US, "%016x", hash)
            }
        }
    }.getOrNull()

    private fun shortCodec(mime: String?): String? = when {
        mime == null -> null
        mime.endsWith("avc") -> "h264"
        mime.endsWith("hevc") -> "h265"
        mime.endsWith("av01") -> "av1"
        else -> mime.substringAfter('/').lowercase()
    }

    private companion object {
        const val CHUNK = 64L * 1024
    }
}
