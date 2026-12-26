package app.player.data.online

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import app.player.core.model.MediaSource
import app.player.core.model.MediaType
import app.player.core.model.UiMedia
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ContentProviderController
import org.robolectric.annotation.Config

/**
 * Bug 13 (fingerprint hashing): the movie hash reads the media file even when
 * "send fingerprint" is disabled. The fix threads the setting down to the
 * collector so the file is never opened for hashing when the flag is off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoMetadataCollectorHashTest {

    private lateinit var context: Context
    private lateinit var provider: RecordingFileProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = RecordingFileProvider()
        ContentProviderController.of(provider).create(AUTHORITY)
    }

    /** 128 KiB of zeros: hash = size = 131072 = 0000000000020000. */
    private fun serveZeroFile(): File {
        val f = File.createTempFile("video", ".bin")
        f.deleteOnExit()
        f.writeBytes(ByteArray(128 * 1024))
        provider.serve(f)
        return f
    }

    private fun entity(sizeBytes: Long): UiMedia = UiMedia(
        key = "content://$AUTHORITY/video",
        type = MediaType.VIDEO,
        uri = "content://$AUTHORITY/video",
        displayName = "video.bin",
        durationMs = 1_000L,
        sizeBytes = sizeBytes,
        dateModifiedSec = 0L,
        mime = "video/mp4",
        volume = "external_primary",
        source = MediaSource.MEDIA_STORE
    )

    @Test
    fun `hash disabled never opens the file`() = runBlocking {
        serveZeroFile()

        val meta = VideoMetadataCollector(context).collect(
            uri = Uri.parse("content://$AUTHORITY/video"),
            fallbackName = "video.bin",
            entity = entity(128 * 1024L),
            snapshot = null,
            includeHash = false
        )

        assertNull("hash must not be computed", meta.hash)
        assertEquals("the file must not be opened at all", 0, provider.opens)
        // Size and duration still come from the cheap metadata.
        assertEquals(128 * 1024L, meta.sizeBytes)
        assertEquals(1_000L, meta.durationMs)
    }

    @Test
    fun `hash enabled computes the movie hash`() = runBlocking {
        serveZeroFile()

        val meta = VideoMetadataCollector(context).collect(
            uri = Uri.parse("content://$AUTHORITY/video"),
            fallbackName = "video.bin",
            entity = entity(128 * 1024L),
            snapshot = null,
            includeHash = true
        )

        assertEquals("0000000000020000", meta.hash)
        assertEquals("hashing reads the file", 1, provider.opens)
    }

    private companion object {
        const val AUTHORITY = "test.fsmedia.metadata"
    }
}

private class RecordingFileProvider : ContentProvider() {
    var opens = 0
    private var file: File? = null

    fun serve(f: File) { file = f }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        opens++
        return file?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String = "video/mp4"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
    ): Int = 0
}
