package app.player.data.source

import androidx.core.graphics.scale

import androidx.core.net.toUri

import app.player.core.suspendCatching
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.provider.DocumentsContract
import app.player.core.model.UiMedia
import app.player.core.database.MediaEntity
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.min

internal class BoundedLruSet<T>(private val maxSize: Int) {

    private val lock = Any()

    private val map = object : LinkedHashMap<T, Boolean>(16, 0.75f, true) {

        override fun removeEldestEntry(eldest: Map.Entry<T, Boolean>?): Boolean =
            size > maxSize
    }

    fun add(key: T) {
        synchronized(lock) { map[key] = true }
    }

    fun contains(key: T): Boolean = synchronized(lock) { map[key] != null }

    fun remove(key: T) {
        synchronized(lock) { map.remove(key) }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun clear() {
        synchronized(lock) { map.clear() }
    }
}

class ThumbLoader(
    private val context: Context,

    private val decoder: ((uriStr: String, source: Int, type: Int, px: Int) -> Bitmap?)? = null,

    private val disk: ThumbDiskCache<Bitmap>? = null,

    private val sdkInt: Int = Build.VERSION.SDK_INT,

    private val memoryCache: LruCache<String, Bitmap> = defaultMemoryCache(),
) : app.player.core.android.gates.ThumbGate {

    private val decodeFn: (uriStr: String, source: Int, type: Int, px: Int) -> Bitmap? =
        decoder ?: { uriStr, source, type, px -> loadInternal(uriStr, source, type, px) }

    private val diskCache: ThumbDiskCache<Bitmap> by lazy {
        disk ?: ThumbDiskCache(
            directory = File(context.cacheDir, "thumb_cache"),
            maxBytes = DISK_CACHE_BYTES,
            encode = { bmp ->
                val out = ByteArrayOutputStream()

                if (bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)) out.toByteArray() else null
            },
            decode = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) },
        )
    }

    private val cache: LruCache<String, Bitmap> = memoryCache

    private val failed = BoundedLruSet<String>(FAILED_CACHE_MAX)

    private val singleFlight = PerKeySingleFlight<String>()

    private val io = Dispatchers.IO.limitedParallelism(2)

    suspend fun load(item: MediaEntity, px: Int): Bitmap? =
        load(item.key, item.uri, item.source, item.type, px, item.dateModifiedSec, item.sizeBytes)

    override suspend fun load(item: UiMedia, px: Int): Bitmap? =
        load(item.key, item.uri, item.source.code, item.type.code, px, item.dateModifiedSec, item.sizeBytes)

    /** M9: pull-to-refresh clears transient failures instead of keeping blanks. */
    override fun resetFailures() {
        failed.clear()
    }

    /** Drops the disk cache's size accounting after the cache dir was wiped. */
    fun invalidateDiskStats() {
        diskCache.invalidateStats()
    }

    private suspend fun load(
        key: String, uri: String, source: Int, type: Int, px: Int,
        dateModifiedSec: Long, sizeBytes: Long
    ): Bitmap? {

        val cacheKey = "$key@$px@$dateModifiedSec:$sizeBytes"

        cache.get(cacheKey)?.let { return it }
        if (failed.contains(cacheKey)) return null

        return singleFlight.withKey(cacheKey) {
            cache.get(cacheKey)?.let { return@withKey it }
            if (failed.contains(cacheKey)) return@withKey null

            if (diskEligible(source, dateModifiedSec)) {
                val diskKey = diskCache.key(source, type, uri, px, dateModifiedSec, sizeBytes)
                val fromDisk = withContext(io) {
                    suspendCatching { diskCache.read(diskKey) }.getOrNull()
                }
                if (fromDisk != null) {
                    cache.put(cacheKey, fromDisk)
                    return@withKey fromDisk
                }
            }
            val bitmap = withContext(io) {
                // M9: a cancelled scroll request must not start an expensive
                // MediaMetadataRetriever decode.
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                suspendCatching { decodeFn(uri, source, type, px) }.getOrNull()
            } ?: run {
                failed.add(cacheKey)
                return@withKey null
            }
            cache.put(cacheKey, bitmap)
            if (diskEligible(source, dateModifiedSec)) {

                val diskKey = diskCache.key(source, type, uri, px, dateModifiedSec, sizeBytes)
                withContext(io) { suspendCatching { diskCache.write(diskKey, bitmap) } }
            }
            bitmap
        }
    }

    private fun diskEligible(source: Int, dateModifiedSec: Long): Boolean =
        dateModifiedSec > 0 && (source == 1 || (source == 0 && sdkInt < 29))

    fun trimMemory(level: Int = ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
        when (trimActionFor(level)) {
            TrimAction.EVICT_ALL -> {
                cache.evictAll()
                failed.clear()
            }
            TrimAction.HALVE -> cache.trimToSize(cache.maxSize() / 2)
            TrimAction.NONE -> Unit
        }
    }

    @SuppressLint("NewApi")
    private fun loadInternal(uriStr: String, source: Int, type: Int, px: Int): Bitmap? {
        val resolver = context.contentResolver
        val uri = uriStr.toUri()
        val raw = when {
            sdkInt >= 29 && source == 0 ->
                (try { resolver.loadThumbnail(uri, Size(px, px), null) } catch (_: Exception) { null })
                    ?: legacyThumb(uri, type, px)
            source == 1 -> {
                val thumb = try {
                    DocumentsContract.getDocumentThumbnail(resolver, uri, Point(px, px), null)
                } catch (_: Exception) { null }
                thumb ?: legacyThumb(uri, type, px)
            }
            else -> legacyThumb(uri, type, px)
        }

        return raw?.let { scaleDown(it, px) }
    }

    @SuppressLint("NewApi")
    private fun legacyThumb(uri: Uri, type: Int, px: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            if (type == 1) {
                // M9: -1 often lands on a black intro frame; seek to 1 s (or 10%
                // of a very short clip) instead.
                val durationMs = suspendCatching {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                }.getOrNull()
                val atUs = when {
                    durationMs == null || durationMs <= 0 -> -1L
                    else -> min(1_000_000L, durationMs * 100L)
                }
                if (sdkInt >= 27) {
                    retriever.getScaledFrameAtTime(
                        atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, px, px
                    )
                } else {
                    retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } else {

                retriever.embeddedPicture?.let { decodeSampled(it, px) }
            }
        } catch (_: Exception) {
            null
        } finally {
            suspendCatching { retriever.release() }
        }
    }

    private fun scaleDown(b: Bitmap, px: Int): Bitmap {
        if (b.width <= px && b.height <= px) return b
        val scale = min(px.toFloat() / b.width, px.toFloat() / b.height)
        val out = b.scale(
            (b.width * scale).toInt().coerceAtLeast(1),
            (b.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (out !== b) b.recycle()
        return out
    }

    private fun decodeSampled(bytes: ByteArray, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (
            bounds.outWidth / (sample * 2) >= px &&
            bounds.outHeight / (sample * 2) >= px
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    companion object {

        const val DISK_CACHE_BYTES: Long = 24L * 1024 * 1024

        const val FAILED_CACHE_MAX = 500

        private fun maxCacheBytes(): Int =
            min((Runtime.getRuntime().maxMemory() / 12L).toInt(), 24 * 1024 * 1024)

        private fun defaultMemoryCache(): LruCache<String, Bitmap> =
            object : LruCache<String, Bitmap>(maxCacheBytes()) {

                override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
            }
    }
}

internal enum class TrimAction { EVICT_ALL, HALVE, NONE }

internal fun trimActionFor(level: Int): TrimAction = when (level) {
    ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
    ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> TrimAction.EVICT_ALL
    ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
    ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
    ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
    ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
    ComponentCallbacks2.TRIM_MEMORY_MODERATE -> TrimAction.HALVE
    else -> TrimAction.NONE
}
