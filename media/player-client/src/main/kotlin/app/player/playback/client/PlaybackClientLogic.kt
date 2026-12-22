package app.player.playback.client

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.player.core.model.MediaType
import app.player.core.model.UiMedia
import kotlinx.coroutines.CancellationException

fun <T> windowAround(items: List<T>, index: Int, windowSize: Int = 1000): Pair<List<T>, Int> {
    if (items.size <= windowSize) return items to index
    val from = (index - windowSize / 2)
        .coerceIn(0, (items.size - windowSize).coerceAtLeast(0))
    val to = (from + windowSize).coerceAtMost(items.size)
    return items.subList(from, to) to (index - from)
}

object PollCadence {
    const val FAST_MS = 250L
    const val SLOW_MS = 500L
    const val FAST_TICKS = 8

    fun delayFor(tick: Int): Long = if (tick < FAST_TICKS) FAST_MS else SLOW_MS
}

fun Player.togglePlayPause() {
    when {
        isPlaying -> pause()
        playbackState == Player.STATE_ENDED -> {
            seekTo(0L)
            play()
        }
        else -> play()
    }
}

fun <T> List<T>.withStartSpeedAt(
    index: Int,
    speed: Float,
    map: (T) -> MediaItem
): List<MediaItem> =
    mapIndexed { i, item ->
        if (i == index) map(item).withInitialSpeed(speed) else map(item)
    }

fun List<UiMedia>.videoKeys(): List<String> =
    filter { it.type == MediaType.VIDEO }.map { it.key }

/** Batch subtitle-delay lookup; a failed lookup degrades to no delays, cancellation propagates. */
suspend fun lookupInitialSubtitleDelays(
    keys: List<String>,
    lookup: suspend (List<String>) -> Map<String, Long>,
    onFailure: (Exception) -> Unit
): Map<String, Long> {
    if (keys.isEmpty()) return emptyMap()
    return try {
        lookup(keys.distinct())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onFailure(e)
        emptyMap()
    }
}

/** Maps a queue window to items, embedding per-video subtitle delays and the start speed. */
fun List<UiMedia>.toMediaItemsWithDelays(
    startIndex: Int,
    speed: Float,
    delays: Map<String, Long>,
    toItem: (UiMedia) -> MediaItem
): List<MediaItem> = withStartSpeedAt(startIndex, speed) { item ->
    val mapped = toItem(item)
    if (item.type == MediaType.VIDEO) {
        delays[item.key]?.let { mapped.withInitialSubtitleDelay(it) } ?: mapped
    } else mapped
}
