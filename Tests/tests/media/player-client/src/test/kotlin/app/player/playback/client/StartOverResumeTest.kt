package app.player.playback.client

import app.player.core.model.SavedPlaybackPosition
import app.player.domain.PlaybackStateRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §5 regression tests: a startOver play must immediately persist position zero
 * for the chosen key (ResumeTracker never persists positions < 5 s, so the old
 * resume position would otherwise be restored when playback stops before the
 * next periodic save).
 */
class StartOverResumeTest {

    private class RecordingRepo : PlaybackStateRepository {
        val saves = mutableListOf<Triple<String, Long, Float>>()
        var failOnSave = false

        override suspend fun get(key: String): SavedPlaybackPosition? = null
        override suspend fun saved(key: String): SavedPlaybackPosition? = null

        override suspend fun save(key: String, positionMs: Long, speed: Float) {
            if (failOnSave) throw IllegalStateException("disk full")
            saves += Triple(key, positionMs, speed)
        }

        override suspend fun bumpPlayCount(key: String) {}
        override suspend fun delete(key: String) {}
    }

    @Test
    fun `startOver persists position zero for the chosen key`() = runTest {
        val repo = RecordingRepo()

        resetResumeForStartOver(repo, key = "k1", speed = 1.25f)

        assertEquals(listOf(Triple("k1", 0L, 1.25f)), repo.saves)
    }

    @Test
    fun `a failing resume reset never breaks playback`() = runTest {
        val repo = RecordingRepo()
        repo.failOnSave = true

        // Must not throw: the reset is best-effort.
        resetResumeForStartOver(repo, key = "k1", speed = 1f)

        assertTrue(repo.saves.isEmpty())
    }

    @Test
    fun `startOver start position is zero even when a saved position exists`() {
        assertEquals(0L, startPositionMs(savedPositionMs = 600_000L, startOver = true))
        assertEquals(0L, startPositionMs(savedPositionMs = null, startOver = true))
    }

    @Test
    fun `non-startOver keeps restoring saved positions at or above five seconds`() {
        assertEquals(600_000L, startPositionMs(savedPositionMs = 600_000L, startOver = false))
        assertEquals(5_000L, startPositionMs(savedPositionMs = 5_000L, startOver = false))
        // Below the 5 s threshold the player starts from the beginning.
        assertEquals(0L, startPositionMs(savedPositionMs = 4_999L, startOver = false))
        assertEquals(0L, startPositionMs(savedPositionMs = null, startOver = false))
    }

    @Test
    fun `saved speed applies to the chosen item only`() {
        // Chosen video item: saved speed wins over the default.
        assertEquals(1.5f, playbackSpeed(isVideo = true, savedSpeed = 1.5f, defaultSpeed = 1f))
        // No saved speed: the default applies.
        assertEquals(1f, playbackSpeed(isVideo = true, savedSpeed = null, defaultSpeed = 1f))
        // M19: audio keeps variable speed too (podcasts/lectures/audiobooks).
        assertEquals(1.5f, playbackSpeed(isVideo = false, savedSpeed = 1.5f, defaultSpeed = 1.25f))
        assertEquals(1.25f, playbackSpeed(isVideo = false, savedSpeed = null, defaultSpeed = 1.25f))
        // Invalid saved speed falls back to the default.
        assertEquals(1.25f, playbackSpeed(isVideo = true, savedSpeed = 0f, defaultSpeed = 1.25f))
    }
}
