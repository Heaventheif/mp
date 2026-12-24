package app.player.data.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P1.2 regression: clear() must skip files an active transcode still owns
 * (deleting the live MP4 out from under Transformer corrupted playback) and
 * must reset the thumbnail cache's size accounting afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiskCacheManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun thumbFile(name: String): File =
        File(File(context.cacheDir, "thumb_cache"), name).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(1024))
        }

    private fun transcodeFile(name: String): File =
        File(File(context.cacheDir, "transcoded_media"), name).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(2048))
        }

    @Test
    fun `clear skips protected active-write files`() = runBlocking {
        val protected = transcodeFile("transcoded_live.mp4")
        val ordinary = transcodeFile("transcoded_done.mp4")
        val thumb = thumbFile("thumb1.jpg")

        val manager = DiskCacheManager(context, isFileProtected = { it == protected })

        manager.clear()

        // The encoder still owns the protected file: it survives.
        assertTrue(protected.isFile)
        assertEquals(2048L, protected.length())
        assertFalse(ordinary.isFile)
        assertFalse(thumb.isFile)
    }

    @Test
    fun `clear invokes the thumb-cache callback`() = runBlocking {
        var cleared = 0
        val manager = DiskCacheManager(context, onThumbCacheCleared = { cleared++ })
        thumbFile("thumb1.jpg")

        manager.clear()

        assertEquals(1, cleared)
    }

    @Test
    fun `usage counts both cache dirs`() = runBlocking {
        thumbFile("thumb1.jpg")
        transcodeFile("transcoded_done.mp4")
        val manager = DiskCacheManager(context)

        assertEquals(1024L + 2048L, manager.usageBytes())
    }
}
