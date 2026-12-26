package app.player.core.android

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.player.core.model.MediaType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Bug 10 (partial media access on Android 14+): the app must declare
 * READ_MEDIA_VISUAL_USER_SELECTED, request it together with the other media
 * permissions, and count partial ("Select photos and videos") access as media
 * access so the library is usable with the user-selected videos only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [org.robolectric.shadows.ShadowFsEnvironment::class])
class PartialMediaAccessDecisionsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun grant(vararg permissions: String) {
        Shadows.shadowOf(context as Application).grantPermissions(*permissions)
    }

    @Test
    fun `scoped fallback requests the user-selected permission together on api34`() {
        val perms = StorageAccessChecker.scopedStorageFallbackPermissions().toSet()
        assertTrue(perms.contains(Manifest.permission.READ_MEDIA_VIDEO))
        assertTrue(perms.contains(Manifest.permission.READ_MEDIA_AUDIO))
        assertTrue(
            "READ_MEDIA_VISUAL_USER_SELECTED must be requested together",
            perms.contains(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        )
    }

    @Test
    fun `partial video access counts as media access`() {
        grant(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

        assertTrue(StorageAccessChecker.hasPartialVideoAccess(context))
        assertTrue("partial access is media access", StorageAccessChecker.hasAnyMediaPermission(context))
        assertTrue(StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO))
        assertFalse("audio still needs its own permission", StorageAccessChecker.hasMediaPermission(context, MediaType.AUDIO))
    }

    @Test
    fun `full video access is not partial`() {
        grant(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        assertFalse(StorageAccessChecker.hasPartialVideoAccess(context))
    }

    @Test
    fun `nothing granted means no media access`() {
        assertFalse(StorageAccessChecker.hasPartialVideoAccess(context))
        assertFalse(StorageAccessChecker.hasAnyMediaPermission(context))
        assertFalse(StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO))
    }
}
