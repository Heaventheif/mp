package app.player.playback.client

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.player.core.model.AudioFxState
import app.player.core.model.RepeatMode
import app.player.domain.AudioFxRepository
import app.player.domain.DurableSubtitleRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.PlaybackStateRepository
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** NEW-5: submitAndAwait must not hang when the scope dies before execute starts. */
class PlayRequestExecutorCancellationTest {

    @Test
    fun `submitAndAwait returns false without hanging when scope is cancelled before execute starts`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scope.cancel()
        val executor = PlayRequestExecutor<String>(
            scope = scope,
            controller = { null },
            awaitReady = { null },
            onFailed = {}
        )
        var ran = false
        val result = withTimeout(1_000) {
            executor.submitAndAwait { c -> ran = true }
        }
        assertFalse(result)
        assertFalse(ran)
    }
}

/** NEW-4: one key resolution per external-subtitle persist, and cycle-safe key remaps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleChoiceResolutionTest {

    private class FakeDurableSubs(
        private val onDisplayName: () -> Unit = {}
    ) : DurableSubtitleRepository {
        val persistedForKeys = mutableListOf<String>()
        val persistedBytesKeys = mutableListOf<String>()

        override suspend fun persistFor(mediaKey: String, uriString: String, displayName: String?): String {
            persistedForKeys += mediaKey
            return "uri:$mediaKey"
        }

        override suspend fun persistBytes(
            mediaKey: String,
            uriString: String,
            bytes: ByteArray,
            displayName: String?
        ): String {
            persistedBytesKeys += mediaKey
            return "bytes:$mediaKey"
        }

        override suspend fun releaseFor(mediaKey: String) {}

        override suspend fun contentDisplayName(uriString: String): String? {
            onDisplayName()
            return "sub.srt"
        }
    }

    private class FakeSettings : PlaybackSettingsRepository {
        override val repeatMode: Flow<RepeatMode> = MutableStateFlow(RepeatMode.OFF)
        override val shuffle: Flow<Boolean> = MutableStateFlow(false)
        override val defaultSpeed: Flow<Float> = MutableStateFlow(1f)
        override val holdSpeed: Flow<Float> = MutableStateFlow(1f)
        override val seekStepSeconds = MutableStateFlow(10)
        override val videoBackgroundAudio: Flow<Boolean> = MutableStateFlow(false)
        override val sessionContext: Flow<String?> = MutableStateFlow(null)
        override val sessionMediaKey: Flow<String?> = MutableStateFlow(null)
        override suspend fun setRepeatMode(mode: RepeatMode) {}
        override suspend fun setShuffle(enabled: Boolean) {}
        override suspend fun setDefaultSpeed(speed: Float) {}
        override suspend fun setHoldSpeed(speed: Float) {}
        override suspend fun setSeekStepSeconds(seconds: Int) {}
        override suspend fun setVideoBackgroundAudio(enabled: Boolean) {}
        override suspend fun setSession(contextTag: String, mediaKey: String?) {}
        override suspend fun setSessionMediaKey(key: String) {}
    }

    private class FakeAudioFx : AudioFxRepository {
        override val flow: Flow<AudioFxState> = MutableStateFlow(AudioFxState())
        override suspend fun set(state: AudioFxState) {}
        override suspend fun setPitch(pitch: Float) {}
        override fun postPitch(pitch: Float) {}
    }

    private class FakePlaybackState : PlaybackStateRepository {
        override suspend fun get(key: String) = null
        override suspend fun saved(key: String) = null
        override suspend fun save(key: String, positionMs: Long, speed: Float) {}
        override suspend fun bumpPlayCount(key: String) {}
        override suspend fun delete(key: String) {}
    }

    @Test
    fun `resolved key matches the key passed to persistBytes even if the resolver changes later`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://test.provider/subtitle.srt")
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nhi\n".toByteArray()
        Shadows.shadowOf(context.contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(srt))

        var current = "old-key"
        val subs = FakeDurableSubs(onDisplayName = { current = "new-key" })
        val (returnedKey, returnedUri) = persistExternalSubtitleChoiceResolved(
            appContext = context,
            durableSubs = subs,
            k = "old-key",
            uri = uri,
            keyResolver = { current }
        )

        // The resolver changed during the read/name lookup; the key is resolved once
        // right before the write, and the returned key is that exact key.
        assertEquals("new-key", returnedKey)
        assertEquals(listOf("new-key"), subs.persistedBytesKeys)
        assertEquals("bytes:new-key", returnedUri)
        assertTrue(subs.persistedForKeys.isEmpty())

        // A rename after the call returns cannot change the already returned key.
        current = "later-key"
        assertEquals(returnedKey, subs.persistedBytesKeys.single())
        assertEquals("new-key", returnedKey)
    }

    @Test
    fun `recordKeyRemap collapses rename cycles without looping`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val conn = PlayerConnection(
            context = context,
            tokenFactory = { throw AssertionError("token factory must not be used") },
            settings = FakeSettings(),
            audioFx = FakeAudioFx(),
            playbackStateRepo = FakePlaybackState(),
            durableSubs = FakeDurableSubs()
        )
        try {
            conn.recordKeyRemap("A", "B")
            conn.recordKeyRemap("B", "C")
            conn.recordKeyRemap("C", "A")
            assertEquals("A", conn.resolveKey("A"))
            assertEquals("A", conn.resolveKey("B"))
            assertEquals("A", conn.resolveKey("C"))

            conn.recordKeyRemap("X", "Y")
            conn.recordKeyRemap("Y", "X")
            assertEquals(conn.resolveKey("X"), conn.resolveKey("Y"))
            assertEquals("unknown", conn.resolveKey("unknown"))
        } finally {
            conn.release()
        }
    }
}
