package app.player.playback.engine.transcode

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.player.core.android.TranscodeState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Transcode attempt isolation contracts (D-8). Robolectric supplies the real
 * android.net.Uri implementation; no playback or network is involved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscodeRepositoryTest {

    private lateinit var ioScope: CoroutineScope
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        cacheDir = ctx.cacheDir
    }

    @After
    fun tearDown() {
        ioScope.cancel()
    }

    private fun repo(): TranscodeRepository = TranscodeRepository(
        ioScope = ioScope,
        cacheDirProvider = { cacheDir },
    )

    private val src = Uri.parse("content://media/1")

    @Test
    fun `untagged attempt id zero cannot change the active attempt`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 10))
        val out = r.newOutputFile()
        out.writeBytes(byteArrayOf(1))

        r.updateStateForAttempt(0L, TranscodeState.Running(src, 99))
        assertEquals(TranscodeState.Running(src, 10), r.state.value)
        r.updateStateForAttempt(-1L, TranscodeState.Failed(src, "no_space"))
        assertEquals(TranscodeState.Running(src, 10), r.state.value)
        // Untagged late success must never publish, and its file is deleted.
        r.updateStateForAttempt(0L, TranscodeState.Success(src, Uri.fromFile(out)))
        assertEquals(TranscodeState.Running(src, 10), r.state.value)
        awaitFileDeleted(out)
    }

    @Test
    fun `abandonAttempt rejects non-positive ids and leaves running and success states untouched`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 3))
        r.abandonAttempt(0L)
        r.abandonAttempt(-1L)
        assertEquals(TranscodeState.Running(src, 3), r.state.value)

        val out = r.newOutputFile()
        out.writeBytes(byteArrayOf(3))
        r.updateStateForAttempt(a1, TranscodeState.Success(src, Uri.fromFile(out)))
        r.abandonAttempt(0L)
        r.abandonAttempt(-1L)
        assertEquals(TranscodeState.Success(src, Uri.fromFile(out)), r.state.value)
        assertTrue("success output must not be deleted by non-positive ids", out.exists())

        // The owning attempt can still abandon the state and delete the output.
        r.abandonAttempt(a1)
        assertEquals(TranscodeState.Idle, r.state.value)
        awaitFileDeleted(out)
    }

    @Test
    fun `finished output protection matches non-canonical path spellings`() {
        val r = repo()
        val out = r.newOutputFile()
        out.writeBytes(byteArrayOf(1))
        r.finishWrite(out)
        val dir = out.parentFile!!
        val alias = File(dir, "../" + dir.name + "/" + out.name)
        assertTrue("test setup: alias must differ from the plain path", out.canonicalPath != alias.path)
        assertTrue(r.isProtectedOutput(out))
        assertTrue(
            "cache clear must keep the output for any path spelling: out=" +
                out.canonicalPath + " alias=" + alias.canonicalPath +
                " direct=" + r.isProtectedOutput(out),
            r.isProtectedOutput(alias)
        )
        out.delete()
    }

    @Test
    fun `attempt ids are distinct and increase`() {
        val r = repo()
        val a = r.beginTranscodeAttempt()
        val b = r.beginTranscodeAttempt()
        assertTrue(b > a)
    }

    @Test
    fun `updateStateForAttempt applies state only for the current attempt`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 10))
        assertEquals(TranscodeState.Running(src, 10), r.state.value)

        // a NEWER attempt begins; the old attempt's late events must not apply
        val a2 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 99))
        // state still belongs to the newer attempt: unchanged by the stale write
        assertEquals(TranscodeState.Running(src, 10), r.state.value)
        // the newer attempt writes normally
        r.updateStateForAttempt(a2, TranscodeState.Running(src, 20))
        assertEquals(TranscodeState.Running(src, 20), r.state.value)
    }

    @Test
    fun `late success from an older attempt deletes its output instead of publishing`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 5))
        val out1 = r.newOutputFile()
        out1.writeBytes(byteArrayOf(1))
        val a2 = r.beginTranscodeAttempt()
        // attempt 1 finishes late with success pointing at its output file
        r.updateStateForAttempt(a1, TranscodeState.Success(src, Uri.fromFile(out1)))
        // the newer attempt's state must not be overwritten
        assertEquals(TranscodeState.Running(src, 5), r.state.value)
        // and the stale output file is scheduled for deletion
        awaitFileDeleted(out1)
    }

    @Test
    fun `abandonAttempt resets a running state to idle and deletes a success result`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 1))
        r.abandonAttempt(a1)
        assertEquals(TranscodeState.Idle, r.state.value)

        // abandon a successful attempt: state resets AND its output is deleted
        val a2 = r.beginTranscodeAttempt()
        val out = r.newOutputFile()
        out.writeBytes(byteArrayOf(2))
        r.updateStateForAttempt(a2, TranscodeState.Success(src, Uri.fromFile(out)))
        assertEquals(TranscodeState.Success(src, Uri.fromFile(out)), r.state.value)
        r.abandonAttempt(a2)
        assertEquals(TranscodeState.Idle, r.state.value)
        awaitFileDeleted(out)
    }

    @Test
    fun `abandonAttempt resets state owned by that attempt and ignores foreign ids`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 1))
        // a bogus foreign id must not touch state
        r.abandonAttempt(999L)
        assertEquals(TranscodeState.Running(src, 1), r.state.value)
        // abandoning the id that OWNS the current state resets it to idle
        r.abandonAttempt(a1)
        assertEquals(TranscodeState.Idle, r.state.value)
    }

    @Test
    fun `attempted set marks clears and resets on playback session end`() {
        val r = repo()
        val uri = Uri.parse("content://media/2")
        assertTrue(r.markAttempted(uri))
        assertFalse("second mark is a no-op", r.markAttempted(uri))
        assertTrue(r.wasAttempted(uri))
        r.clearAttempt(uri)
        assertFalse(r.wasAttempted(uri))
        r.markAttempted(uri)
        r.onPlaybackSessionEnded()
        assertFalse("session end clears attempted set", r.wasAttempted(uri))
    }

    @Test
    fun `acknowledgeTerminal clears only a matching failed state`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        val failed = TranscodeState.Failed(src, "no_space")
        r.updateStateForAttempt(a1, failed)
        // a different failure object must not acknowledge
        r.acknowledgeTerminal(TranscodeState.Failed(src, "other"))
        assertEquals(failed, r.state.value)
        // the identical failure acknowledges back to idle
        r.acknowledgeTerminal(failed)
        assertEquals(TranscodeState.Idle, r.state.value)
        // acknowledging a non-failed state is a no-op
        r.acknowledgeTerminal(TranscodeState.Idle)
        assertEquals(TranscodeState.Idle, r.state.value)
    }

    @Test
    fun `session epoch only ends the session it matches`() {
        val r = repo()
        val a1 = r.beginTranscodeAttempt()
        r.updateStateForAttempt(a1, TranscodeState.Running(src, 1))
        val staleEpoch = r.beginSession()
        val freshEpoch = r.beginSession()
        r.endSessionIfCurrent(staleEpoch) // not current: no-op
        assertEquals(TranscodeState.Running(src, 1), r.state.value)
        assertFalse(r.wasAttempted(src)) // not marked attempted in this test
        r.markAttempted(src)
        r.endSessionIfCurrent(freshEpoch)
        assertEquals(TranscodeState.Idle, r.state.value)
        assertFalse("attempted set cleared on session end", r.wasAttempted(src))
    }

    @Test
    fun `newOutputFile is tracked until finishWrite`() {
        val r = repo()
        val f = r.newOutputFile()
        f.writeBytes(byteArrayOf(1))
        // cleanupAll must not delete a file with an active write
        r.cleanupAll()
        assertTrue("active write must survive cleanupAll", f.exists())
        r.finishWrite(f)
        r.cleanupAll()
        assertFalse("finished write is cleaned up", f.exists())
    }

    @Test
    fun `deleteResult only touches files inside the output dir`() {
        val r = repo()
        val inside = File(r.outputDir, "transcoded_x.mp4").apply {
            writeBytes(byteArrayOf(1))
        }
        val outside = File(cacheDir, "keep-me.bin").apply {
            writeBytes(byteArrayOf(1))
        }
        r.deleteResult(Uri.fromFile(inside))
        awaitFileDeleted(inside)
        assertTrue("files outside the output dir are untouched", outside.exists())
        outside.delete()
    }

    private fun awaitFileDeleted(f: File, deadlineMs: Long = 5000) {
        val t0 = System.currentTimeMillis()
        while (f.exists()) {
            if (System.currentTimeMillis() - t0 > deadlineMs) {
                throw AssertionError("file was not deleted in time: $f")
            }
            Thread.sleep(10)
        }
    }

    @Test
    fun `ending the playback session lets every uri be attempted again`() {
        val repo = repo()
        val uri = android.net.Uri.parse("file:///tmp/x.mkv")
        assertTrue(repo.markAttempted(uri))
        assertFalse("second attempt in the same session is refused", repo.markAttempted(uri))
        repo.onPlaybackSessionEnded()
        assertTrue(repo.markAttempted(uri))
    }
}
