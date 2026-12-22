package app.player.playback.engine

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.player.core.model.SavedPlaybackPosition
import app.player.domain.PlaybackStateRepository
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A guarded item replacement must not replace an item that changed since it was checked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReloadCoordinatorGuardTest {

    private class NoopRepo : PlaybackStateRepository {
        override suspend fun get(key: String): SavedPlaybackPosition? = null
        override suspend fun saved(key: String): SavedPlaybackPosition? = null
        override suspend fun save(key: String, positionMs: Long, speed: Float) {}
        override suspend fun bumpPlayCount(key: String) {}
        override suspend fun delete(key: String) {}
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }

    private fun recordingPlayer(
        initialUri: String,
        replaced: MutableList<MediaItem>,
        seeks: MutableList<Long>
    ): Player {
        val initial = MediaItem.Builder().setUri(Uri.parse(initialUri)).build()
        val values = ConcurrentHashMap<String, Any?>()
        values["mediaItemCount"] = 1
        values["currentMediaItemIndex"] = 0
        values["currentPosition"] = 500L
        values["playbackState"] = Player.STATE_READY
        values["currentMediaItem"] = initial
        return Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "toString" -> "RecordingPlayer"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "replaceMediaItem" -> {
                    val item = args?.get(1) as MediaItem
                    replaced += item
                    values["currentMediaItem"] = item
                    null
                }
                "seekTo" -> {
                    if (args?.size == 2 && args[1] is Long) seeks += args[1] as Long
                    null
                }
                "getMediaItemAt" -> initial
                "getCurrentMediaItem" -> values["currentMediaItem"]
                "addListener", "removeListener", "prepare" -> null
                else -> {
                    val argc = args?.size ?: 0
                    val name = method.name
                    if (name.startsWith("get") && name.length > 3 && argc == 0) {
                        val key = name.removePrefix("get").replaceFirstChar { it.lowercase() }
                        values[key] ?: defaultValue(method.returnType)
                    } else {
                        defaultValue(method.returnType)
                    }
                }
            }
        } as Player
    }

    @Test
    fun `guarded replace skips a stale item and swaps a matching one`() = runTest {
        val replaced = mutableListOf<MediaItem>()
        val seeks = mutableListOf<Long>()
        val player = recordingPlayer("content://media/new", replaced, seeks)
        val tracker = ResumeTracker(
            player, NoopRepo(), this, backgroundScope, persistedSpeed = { 1f }
        )
        val coordinator = ReloadCoordinator(player, tracker, this)
        val transcoded = MediaItem.Builder().setUri("content://media/result.mp4").build()

        coordinator.replaceCurrentItemGuarded(transcoded, Uri.parse("content://media/old"))
        assertTrue("stale expectedUri must skip replacement", replaced.isEmpty())
        assertTrue(seeks.isEmpty())

        coordinator.replaceCurrentItemGuarded(transcoded, Uri.parse("content://media/new"))
        assertEquals(1, replaced.size)
        assertEquals(
            "content://media/result.mp4",
            replaced[0].localConfiguration?.uri.toString()
        )
        assertEquals(listOf(500L), seeks)
    }
}
