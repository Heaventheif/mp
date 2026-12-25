package app.player.playback.client

import android.net.Uri
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M13 regression: the transcode output check must compare canonical paths with
 * a real directory boundary. A sibling folder that only shares the name prefix
 * (transcoded_media_evil) must never be treated as an app output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscodeOutputTest {

    @Test
    fun `output check requires the exact directory and rejects prefix siblings`() {
        val root = File(System.getProperty("java.io.tmpdir"), "transcode-output-test-${System.nanoTime()}")
        val cache = File(root, "cache")
        val outputDir = File(cache, TranscodeOutput.OUTPUT_DIR_NAME)
        val siblingDir = File(cache, TranscodeOutput.OUTPUT_DIR_NAME + "_evil")
        assertTrue(outputDir.mkdirs())
        assertTrue(siblingDir.mkdirs())
        try {
            val realOutput = File(outputDir, "clip.mp4")
            val siblingFile = File(siblingDir, "clip.mp4")
            assertTrue(realOutput.createNewFile())
            assertTrue(siblingFile.createNewFile())

            assertTrue(TranscodeOutput.isOutputOf(cache, Uri.fromFile(realOutput)))
            assertFalse(TranscodeOutput.isOutputOf(cache, Uri.fromFile(siblingFile)))
            assertFalse(TranscodeOutput.isOutputOf(cache, Uri.parse("content://media/1")))
            assertFalse(
                TranscodeOutput.isOutputOf(
                    cache,
                    Uri.fromFile(File(outputDir.parentFile, "../outside.mp4"))
                )
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
