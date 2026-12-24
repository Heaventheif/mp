package app.player.feature.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 4 §8 (U1): during the very first scan the root folder view is a LOADING
 * state, not an empty library. Previously a fresh install showed "All files (0)"
 * while the scan was still indexing.
 */
class FirstScanLoadingTest {

    private fun loading(
        browsing: Boolean = false,
        searching: Boolean = false,
        scanning: Boolean = true,
        foldersEmpty: Boolean = true,
        permissionGranted: Boolean = true
    ) = libraryFirstScanLoading(browsing, searching, scanning, foldersEmpty, permissionGranted)

    @Test
    fun `first scan with empty folders is a loading state`() {
        assertTrue(loading())
    }

    @Test
    fun `not scanning is not a loading state`() {
        assertFalse(loading(scanning = false))
    }

    @Test
    fun `existing folders keep the folder view during a rescan`() {
        assertFalse(loading(foldersEmpty = false))
    }

    @Test
    fun `search and folder browsing never use the first-scan skeleton`() {
        assertFalse(loading(searching = true))
        assertFalse(loading(browsing = true))
    }

    @Test
    fun `missing permission keeps the permission explanation instead of a skeleton`() {
        assertFalse(loading(permissionGranted = false))
    }
}
