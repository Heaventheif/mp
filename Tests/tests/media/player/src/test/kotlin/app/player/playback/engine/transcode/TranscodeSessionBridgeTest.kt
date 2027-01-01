package app.player.playback.engine.transcode

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import app.player.core.android.TranscodeState
import app.player.playback.engine.FakePlayer
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §6 regression tests: the transcode attempt is allocated BEFORE the duration
 * and disk-space checks, and every terminal failure (too_long,
 * duration_unknown, no_space) is associated with the allocated attempt id
 * through updateStateForAttempt. Robolectric supplies android.net.Uri.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscodeSessionBridgeTest {

    private val src = Uri.parse("content://media/1")

    /** Records every call so the ORDER of attempt allocation is observable. */
    private class RecordingRepo : TranscodeCoordinator {
        val calls = mutableListOf<String>()
        val tagged = mutableListOf<Pair<Long, TranscodeState>>()
        val untagged = mutableListOf<TranscodeState>()
        private var nextId = 0L

        override val state = MutableStateFlow<TranscodeState>(TranscodeState.Idle)
        override val events = MutableSharedFlow<Pair<Long, TranscodeState>>()

        override fun beginTranscodeAttempt(): Long {
            calls += "begin"
            return ++nextId
        }

        override fun markAttempted(uri: Uri): Boolean {
            calls += "mark"
            return true
        }

        override fun clearAttempt(uri: Uri) { calls += "clear" }
        override fun wasAttempted(uri: Uri) = true
        override fun newOutputFile(): File = File("unused")
        override fun finishWrite(file: File) {}
        override fun updateState(newState: TranscodeState) {
            calls += "updateState"
            untagged += newState
        }

        override fun updateStateForAttempt(attemptId: Long, newState: TranscodeState) {
            calls += "tagged:$attemptId"
            tagged += attemptId to newState
        }

        override fun abandonAttempt(attemptId: Long) { calls += "abandon:$attemptId" }
        override fun deleteResult(resultUri: Uri) { calls += "delete" }
        override fun beginSession(): Int = 0
        override fun endSessionIfCurrent(epoch: Int) {}
        override fun cleanupAll() {}
    }

    private class FakeEnv(
        var durationMs: Long = C.TIME_UNSET,
        var space: Boolean = true,
        var audioDecoder: Boolean = true
    ) : TranscodeEnvironment {
        val started = mutableListOf<Triple<Uri, String, Long>>()
        var spaceGate: CompletableDeferred<Boolean>? = null
        override suspend fun hasEnoughSpace(sourceUri: Uri) =
            spaceGate?.await() ?: space
        override suspend fun hasPlatformAudioDecoder(sourceUri: Uri) = audioDecoder
        override suspend fun resolveDurationMs(sourceUri: Uri) = durationMs
        override fun startTranscodeService(sourceUri: Uri, displayName: String) {
            started += Triple(sourceUri, displayName, -1L)
        }

        override fun startTranscodeService(sourceUri: Uri, displayName: String, attemptId: Long) {
            started += Triple(sourceUri, displayName, attemptId)
        }

        override fun stopTranscodeService() {}
    }

    private fun bridge(
        scope: CoroutineScope,
        repo: RecordingRepo,
        env: FakeEnv,
        player: Player
    ): TranscodeSessionBridge {
        val session = FallbackSession(scope)
        val recoverer = DegradedPlaybackRecoverer(player, videoFallbackPending = { false })
        return TranscodeSessionBridge(player, repo, env, session, recoverer)
    }

    private fun playerFor(durationMs: Long, currentUri: Uri? = null): Player {
        val item = if (currentUri != null) {
            MediaItem.Builder().setMediaId("k").setUri(currentUri).build()
        } else {
            MediaItem.Builder().setMediaId("k").build()
        }
        return FakePlayer.create(
            mapOf(
                "duration" to durationMs,
                "currentMediaItem" to item,
                "trackSelectionParameters" to TrackSelectionParameters.DEFAULT
            )
        )
    }

    private val item: MediaItem get() = MediaItem.Builder().setMediaId("k").setUri(src).build()
    private val sixHoursMs = 6L * 60L * 60L * 1000L

    @Test
    fun `leaving a transcoded item restores the source uri before deleting the result`() = runTest {
        val source = Uri.parse("file:///tmp/a.mkv")
        val result = Uri.parse("file:///tmp/transcoded_media/a.mp4")
        val transcodedItem = MediaItem.fromUri(result)
        val player = FakePlayer.create(
            mapOf(
                "currentMediaItem" to MediaItem.fromUri(Uri.parse("file:///tmp/b.mkv")),
                "mediaItemCount" to 2,
                "mediaItemAt:0" to transcodedItem,
                "mediaItemAt:1" to MediaItem.fromUri(Uri.parse("file:///tmp/b.mkv"))
            )
        )
        val repo = RecordingRepo()
        val bridge = TranscodeSessionBridge(
            player, repo, FakeEnv(), FallbackSession(backgroundScope),
            DegradedPlaybackRecoverer(player, videoFallbackPending = { false }),
            initialTranscoded = source to result
        )

        bridge.onItemTransitioned(MediaItem.fromUri(Uri.parse("file:///tmp/b.mkv")))

        val item0 = player.getMediaItemAt(0)
        assertEquals(source, item0.localConfiguration?.uri)
        assertTrue("the result file is deleted after the restore", "delete" in repo.calls)
    }

    @Test
    fun `degraded fallback keeps a user pause and resumes only when playing`() = runTest {
        val paused = FakePlayer.create(mapOf("playWhenReady" to false, "currentMediaItem" to MediaItem.fromUri("file:///x"), "trackSelectionParameters" to androidx.media3.common.TrackSelectionParameters.DEFAULT))
        assertTrue(DegradedPlaybackRecoverer(paused, videoFallbackPending = { false }).recoverWithoutVideo())
        assertFalse("a paused item must not start", "play" in FakePlayer.calls(paused))

        val playing = FakePlayer.create(mapOf("playWhenReady" to true, "currentMediaItem" to MediaItem.fromUri("file:///y"), "trackSelectionParameters" to androidx.media3.common.TrackSelectionParameters.DEFAULT))
        assertTrue(DegradedPlaybackRecoverer(playing, videoFallbackPending = { false }).recoverWithoutVideo())
        assertTrue("a playing item resumes", "play" in FakePlayer.calls(playing))
    }

    @Test
    fun `known too-long duration fails attempt-tagged with attempt allocated before the check`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv()
        val player = playerFor(durationMs = sixHoursMs + 1, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)

        // Order: mark -> begin -> tagged terminal failure; no service start,
        // no untagged state write.
        assertEquals(listOf("mark", "begin", "tagged:1"), repo.calls)
        val (attemptId, state) = repo.tagged.single()
        assertEquals(1L, attemptId)
        assertEquals(TranscodeState.Failed(src, "too_long"), state)
        assertTrue(env.started.isEmpty())
        assertTrue(repo.untagged.isEmpty())
    }

    @Test
    fun `unknown duration fails attempt-tagged as duration_unknown`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv(durationMs = C.TIME_UNSET)
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)
        advanceUntilIdle()

        assertEquals(TranscodeState.Failed(src, "duration_unknown"), repo.tagged.single().second)
        assertEquals(1L, repo.tagged.single().first)
        assertTrue(env.started.isEmpty())
        assertTrue(repo.untagged.isEmpty())
    }

    @Test
    fun `resolved too-long duration fails attempt-tagged`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv(durationMs = sixHoursMs + 1)
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)
        advanceUntilIdle()

        assertEquals(TranscodeState.Failed(src, "too_long"), repo.tagged.single().second)
        assertEquals(1L, repo.tagged.single().first)
        assertTrue(env.started.isEmpty())
    }

    @Test
    fun `insufficient disk space fails attempt-tagged as no_space`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv(durationMs = 60_000L, space = false)
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)
        advanceUntilIdle()

        assertEquals(TranscodeState.Failed(src, "no_space"), repo.tagged.single().second)
        assertEquals(1L, repo.tagged.single().first)
        assertTrue(env.started.isEmpty())
        assertTrue(repo.untagged.isEmpty())
    }

    @Test
    fun `successful pre-flight starts the service with the pre-allocated attempt id`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv(durationMs = 60_000L, space = true)
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)
        advanceUntilIdle()

        assertTrue(repo.tagged.isEmpty())
        assertTrue(repo.untagged.isEmpty())
        // The attempt was allocated before any check, and the service receives
        // exactly that attempt id.
        assertEquals(listOf("mark", "begin"), repo.calls.take(2))
        val started = env.started.single()
        assertEquals(src, started.first)
        assertEquals(1L, started.third)
    }

    @Test
    fun `release during the disk-space preflight cancels the job and starts no service`() = runTest {
        val repo = RecordingRepo()
        val gate = CompletableDeferred<Boolean>()
        val env = FakeEnv(durationMs = 60_000L, space = true).apply { spaceGate = gate }
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)
        val bridge = bridge(backgroundScope, repo, env, player)

        bridge.startTranscodeFallback(item, src)
        runCurrent()
        // Release while hasEnoughSpace() is suspended.
        bridge.release(keepActiveTranscoded = false)
        gate.complete(true)
        advanceUntilIdle()

        assertTrue(env.started.isEmpty())
        assertTrue(repo.tagged.isEmpty())
        assertTrue(repo.calls.contains("abandon:1"))
        assertTrue(repo.calls.contains("clear"))
    }

    @Test
    fun `unsupported audio decoder fails fast without starting the service`() = runTest {
        val repo = RecordingRepo()
        val env = FakeEnv(durationMs = 60_000L, space = true, audioDecoder = false)
        val player = playerFor(durationMs = C.TIME_UNSET, currentUri = src)

        bridge(backgroundScope, repo, env, player).startTranscodeFallback(item, src)
        advanceUntilIdle()

        assertEquals(
            TranscodeState.Failed(src, "audio_decoder_unsupported"),
            repo.tagged.single().second
        )
        assertEquals(1L, repo.tagged.single().first)
        assertTrue(env.started.isEmpty())
        assertTrue(repo.untagged.isEmpty())
        // The failure path plays the item without audio instead of leaving it silent.
        assertTrue(
            player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
        )
    }
}
