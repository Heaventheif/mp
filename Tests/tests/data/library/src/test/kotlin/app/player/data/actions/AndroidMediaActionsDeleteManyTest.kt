package app.player.data.actions

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.player.core.database.AppDatabase
import app.player.core.database.RoomTransactionRunner
import app.player.core.log.NoopAppLogger
import app.player.core.model.MediaSource
import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.core.model.SubtitleStyle
import app.player.core.model.UiMedia
import app.player.core.model.VideoPrefs
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.MediaActions
import app.player.data.repo.LibraryRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Bug 4 (delete ordering): deleteMany() used to delete SAF documents first and
 * only then request MediaStore consent, so a cancelled dialog left the SAF files
 * already gone. The fix requests consent first and defers the SAF keys in
 * pendingKeys, so they are deleted only after the dialog is granted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidMediaActionsDeleteManyTest {

    private lateinit var db: AppDatabase
    private lateinit var actions: AndroidMediaActions

    private val requestedUris = mutableListOf<Uri>()
    private val deletedSafUris = mutableListOf<Uri>()
    private var requestAvailable = true
    private var safDeleteSucceeds = true
    private val deletedFilesRowUris = mutableListOf<Uri>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = LibraryRepo(
            context = context,
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            videoPrefsDao = db.videoPrefsDao(),
            tx = RoomTransactionRunner(db),
            videoPrefs = FakeVideoPrefs(),
            storage = FakeStorage(),
            subtitles = FakeSubtitles(),
            scanScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            log = NoopAppLogger
        )
        val fakeRequest = PendingIntent.getBroadcast(
            context, 0, Intent("test-delete-consent"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions = AndroidMediaActions(
            context = context,
            libraryRepo = repo,
            sdkInt = 30,
            deleteRequestFactory = { uris ->
                requestedUris += uris
                if (requestAvailable) fakeRequest else null
            },
            safDelete = { uri ->
                if (safDeleteSucceeds) {
                    deletedSafUris += uri
                    true
                } else false
            },
            filesRowDelete = { uri ->
                deletedFilesRowUris += uri
                true
            }
        )
    }

    @After
    fun tearDown() {
        db.close()
        requestedUris.clear()
        deletedSafUris.clear()
        deletedFilesRowUris.clear()
    }

    private fun safItem(key: String) = UiMedia(
        key = key,
        type = MediaType.VIDEO,
        uri = "content://tree/test/document/$key",
        displayName = "$key.mp4",
        durationMs = 1_000L,
        sizeBytes = 10L,
        dateModifiedSec = 0L,
        mime = "video/mp4",
        volume = "test",
        source = MediaSource.SAF
    )

    private fun mediaItem(key: String) = UiMedia(
        key = key,
        type = MediaType.VIDEO,
        uri = "content://media/external/video/media/$key",
        displayName = "$key.mp4",
        durationMs = 1_000L,
        sizeBytes = 10L,
        dateModifiedSec = 0L,
        mime = "video/mp4",
        volume = "external_primary",
        source = MediaSource.MEDIA_STORE
    )

    private fun filesRowItem(key: String) =
        mediaItem(key).copy(uri = "content://media/external_primary/file/$key")

    @Test
    fun `api30 single Files row is deleted directly without a request`() = runTest {
        val outcome = actions.delete(filesRowItem("f1"))

        assertEquals(MediaActions.DeleteOutcome.Done, outcome)
        assertTrue(requestedUris.isEmpty())
        assertEquals(1, deletedFilesRowUris.size)
    }

    @Test
    fun `api30 Files rows stay out of the consent request and wait for it`() = runTest {
        val outcome = actions.deleteMany(listOf(mediaItem("m1"), filesRowItem("f1"), safItem("s1")))

        assertEquals(listOf("m1"), outcome.consent?.keys)
        assertEquals(setOf("f1", "s1"), outcome.deferredSafKeys.toSet())
        assertTrue(outcome.doneKeys.isEmpty())
        assertTrue(deletedFilesRowUris.isEmpty())
        assertEquals(1, requestedUris.size)
    }

    @Test
    fun `api30 Files-only batch deletes without a dialog`() = runTest {
        val outcome = actions.deleteMany(listOf(filesRowItem("f1"), filesRowItem("f2")))

        assertNull(outcome.consent)
        assertEquals(listOf("f1", "f2"), outcome.doneKeys)
        assertEquals(0, outcome.failedCount)
    }

    @Test
    fun `api30 consent defers SAF deletion so cancel deletes nothing`() = runTest {
        val outcome = actions.deleteMany(
            listOf(safItem("s1"), safItem("s2"), mediaItem("m1"), mediaItem("m2"))
        )

        // Nothing is deleted before the dialog is answered.
        assertTrue("no file may be deleted before consent", outcome.doneKeys.isEmpty())
        assertTrue(
            "SAF documents must survive a pending consent dialog",
            deletedSafUris.isEmpty()
        )

        val consent = outcome.consent
        assertNotNull("consent expected for MediaStore items", consent)
        assertEquals(listOf("m1", "m2"), consent!!.keys)
        assertEquals("SAF keys travel in deferredSafKeys until consent", listOf("s1", "s2"), outcome.deferredSafKeys)
        assertEquals(0, outcome.failedCount)
        assertEquals(
            listOf(
                Uri.parse("content://media/external/video/media/m1"),
                Uri.parse("content://media/external/video/media/m2")
            ),
            requestedUris
        )
    }

    @Test
    fun `SAF-only batch still deletes without consent`() = runTest {
        val outcome = actions.deleteMany(listOf(safItem("s1"), safItem("s2")))

        assertEquals(listOf("s1", "s2"), outcome.doneKeys)
        assertNull(outcome.consent)
        assertEquals(emptyList<String>(), outcome.deferredSafKeys)
        assertEquals(2, deletedSafUris.size)
    }

    @Test
    fun `failed delete request reports failure and deletes SAF items`() = runTest {
        requestAvailable = false

        val outcome = actions.deleteMany(listOf(safItem("s1"), mediaItem("m1")))

        // No dialog will be shown, so the SAF part is not deferred.
        assertEquals(listOf("s1"), outcome.doneKeys)
        assertNull(outcome.consent)
        assertEquals(1, outcome.failedCount)
    }

    @Test
    fun `failing SAF deletes are reported as failures`() = runTest {
        safDeleteSucceeds = false

        val outcome = actions.deleteMany(listOf(safItem("s1"), safItem("s2")))

        assertTrue(outcome.doneKeys.isEmpty())
        assertEquals(2, outcome.failedCount)
        assertNull(outcome.consent)
    }
}

private class FakeVideoPrefs : VideoPreferencesRepository {
    private val rows = HashMap<String, VideoPrefs>()
    override suspend fun get(mediaKey: String): VideoPrefs = rows[mediaKey] ?: VideoPrefs()
    override suspend fun save(mediaKey: String, p: VideoPrefs) { rows[mediaKey] = p }
    override suspend fun ensureReady() {}
    override suspend fun renameKey(oldKey: String, newKey: String) {}
    override suspend fun renameKeyEffects(oldKey: String, newKey: String) {}
    override suspend fun cleanupOrphans() {}
    override val legacyImportFailed = MutableStateFlow(false)
    override fun acknowledgeLegacyImportFailure() {}
}

private class FakeStorage : StorageSettingsRepository {
    private val treeState = MutableStateFlow<Set<String>>(emptySet())
    override fun sortFlow(type: MediaType): Flow<Pair<SortField, Boolean>> =
        MutableStateFlow(SortField.NAME to true)
    override suspend fun setSort(type: MediaType, field: SortField, asc: Boolean) {}
    override val safTrees: Flow<Set<String>> = treeState
    override suspend fun safTreesNow(): Set<String> = treeState.value
    override suspend fun addSafTree(tree: String) { treeState.value = treeState.value + tree }
    override suspend fun removeSafTree(tree: String) { treeState.value = treeState.value - tree }
    override val showHiddenFiles: Flow<Boolean> = MutableStateFlow(false)
    override suspend fun showHiddenFilesNow(): Boolean = false
    override suspend fun setShowHiddenFiles(enabled: Boolean) {}
}

private class FakeSubtitles : SubtitleSettingsRepository {
    override val subtitleStyle: Flow<SubtitleStyle> = MutableStateFlow(SubtitleStyle())
    override suspend fun setSubtitleStyle(style: SubtitleStyle) {}
    override val preferredSubLanguage: Flow<String> = MutableStateFlow("")
    override suspend fun setPreferredSubLanguage(lang: String) {}
    override val globalSubDelayUs: Flow<Long> = MutableStateFlow(0L)
    override suspend fun setGlobalSubDelayUs(us: Long) {}
    override suspend fun lastSubBottomNow(): Float? = null
    override suspend fun setLastSubBottom(v: Float) {}
    override suspend fun subTreesNow(): Set<String> = emptySet()
    override suspend fun addSubTree(tree: String) {}
}
