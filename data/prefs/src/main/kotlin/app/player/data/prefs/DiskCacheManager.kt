package app.player.data.prefs

import android.content.Context
import app.player.domain.CacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * U4: disposable cache accounting for the Settings screen. Covers the thumbnail
 * LRU directory and the transcode output directory only; durable subtitles in
 * filesDir/video_subs are user data and are never cleared here.
 *
 * [isFileProtected] is injected from the app graph (this module must stay
 * decoupled from :media:player): it reports files an active transcode is still
 * writing, which clear() must never delete out from under the encoder.
 * [onThumbCacheCleared] lets the thumbnail disk cache reset its size accounting.
 */
class DiskCacheManager(
    private val context: Context,
    private val isFileProtected: (File) -> Boolean = { false },
    private val onThumbCacheCleared: () -> Unit = {}
) : CacheManager {

    private fun cacheDirs(): List<File> = listOf(
        File(context.cacheDir, "thumb_cache"),
        // Matches TranscodeOutput.OUTPUT_DIR_NAME in :media:player-client.
        File(context.cacheDir, "transcoded_media")
    )

    override suspend fun usageBytes(): Long = withContext(Dispatchers.IO) {
        cacheDirs().sumOf { dir ->
            if (dir.isDirectory) dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            else 0L
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        cacheDirs().forEach { dir ->
            dir.listFiles()?.forEach { f ->
                // Never delete a file an active transcode is writing: the
                // encoder owns it until finishWrite() releases it. Compare the
                // canonical path so a symlink/relative alias cannot bypass the guard.
                val canonical = runCatching { f.canonicalFile }.getOrDefault(f)
                if (!isFileProtected(f) && !isFileProtected(canonical)) f.deleteRecursively()
            }
        }
        // A cleared thumbnail cache invalidates the cached size accounting.
        onThumbCacheCleared()
        Unit
    }
}
