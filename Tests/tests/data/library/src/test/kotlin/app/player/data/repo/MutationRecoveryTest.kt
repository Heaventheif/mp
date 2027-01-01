package app.player.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.player.core.database.AppDatabase
import app.player.core.database.MediaEntity
import app.player.core.database.PlaybackStateEntity
import app.player.core.database.RoomTransactionRunner
import app.player.core.model.MediaType
import app.player.core.model.Normalize
import app.player.core.model.SortField
import app.player.core.model.SubtitleStyle
import app.player.core.model.VideoPrefs
import app.player.core.database.DbTransactionRunner
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import app.player.data.source.VolumeScanResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 4 §7 (defect D-1): the rename crash window. If the process dies after the
 * file rename succeeded but before the second journal write, the journal record
 * carries newKey == null. Before the fix, recovery dropped the record and the next
 * scan inserted a fresh row for the renamed file, permanently losing the playback
 * position, per-video prefs and durable subtitle binding (the old row was never
 * rekeyed). The fix reconciles against the scan-created row when it exists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MutationRecoveryTest {

    private lateinit var db: AppDatabase
    private lateinit var journal: File

    private val videoPrefs = FakeVideoPrefsRepo()
    private val removedSubtitleKeys = mutableListOf<String>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        journal = File.createTempFile("pending_rename", ".properties")
        journal.delete()
        FakeStorage.treeState.value = emptySet()
        FakeStorage.removeCalls = 0
        FakeStorage.failNextRemove = false
        removedSubtitleKeys.clear()
        videoPrefs.renamedKeys.clear()
        videoPrefs.renameEffectKeys.clear()
        videoPrefs.failNextRenameEffects = false
    }

    @After
    fun tearDown() {
        db.close()
        journal.delete()
    }

    private fun mutations(
        videoPrefsPersistence: VideoPrefsPersistence? = null,
        onMediaKeyRemoved: (String) -> Unit = { removedSubtitleKeys += it },
        renamer: FileRenamer = FakeRenamer
    ): MutationOperations =
        MutationOperations(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            videoPrefsDao = db.videoPrefsDao(),
            videoPrefs = videoPrefs,
            videoPrefsPersistence = videoPrefsPersistence,
            tx = RoomTransactionRunner(db),
            renamer = renamer,
            storage = FakeStorage,
            subtitles = FakeSubtitles,
            contentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            pendingRenames = PendingRenameStore(journal),
            onMediaKeyRemoved = onMediaKeyRemoved
        )

    /** SAF rows belong to source = 1 with volume = tree. */
    private fun safRow(key: String, tree: String, name: String = "clip.mkv"): MediaEntity =
        MediaEntity(
            key = key,
            type = MediaType.VIDEO.code,
            uri = key,
            displayName = name,
            sortKey = Normalize.naturalKey(name),
            searchKey = Normalize.searchKey(name),
            durationMs = 90_000L,
            sizeBytes = 1_000L,
            dateModifiedSec = 100L,
            volume = tree,
            source = 1,
            folderPath = tree
        )

    private fun row(
        key: String,
        name: String = "movie.mkv",
        folder: String = "/movies",
        available: Boolean = true
    ): MediaEntity = MediaEntity(
        key = key,
        type = MediaType.VIDEO.code,
        uri = key,
        displayName = name,
        sortKey = Normalize.naturalKey(name),
        searchKey = Normalize.searchKey(name),
        durationMs = 90_000L,
        sizeBytes = 1_000L,
        dateModifiedSec = 100L,
        volume = "external_primary",
        source = 0,
        folderPath = folder,
        available = available,
        missingAt = if (available) 0L else 1L
    )

    // -------------------------------------------------------------- case A (fix)

    @Test
    fun `crash before second journal write - scan-created row is adopted and associations preserved`() = runTest {
        val oldKey = "content://media/old"
        val scannedNewKey = "content://media/scanned-new"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 42_000L, speed = 1f, lastPlayedAt = 5L, playCount = 3)
        )

        // Simulate the crash state: file WAS renamed, journal only has (oldKey, null).
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")
        // The next scan already produced a row for the renamed file in the same folder.
        db.mediaDao().upsert(row(scannedNewKey, name = "new-name.mkv"))

        mutations().recoverPendingRename()

        assertNull(db.mediaDao().byKey(oldKey))
        val adopted = db.mediaDao().byKey(scannedNewKey)
        assertNotNull(adopted)
        assertEquals("new-name.mkv", adopted?.displayName)
        // Playback position survived the crash window.
        assertEquals(42_000L, db.playbackStateDao().byKey(scannedNewKey)?.positionMs)
        // video_prefs was rekeyed to the adopted key.
        assertTrue(videoPrefs.renamedKeys.contains(oldKey to scannedNewKey))
        // Journal drained.
        assertNull(PendingRenameStore(journal).read())
    }

    @Test
    fun `a same-name row of another size is not adopted as the renamed file`() = runTest {
        val oldKey = "content://media/old"
        val otherKey = "content://media/other"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 42_000L, speed = 1f, lastPlayedAt = 5L, playCount = 3)
        )
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")
        // An unrelated file with the target name appeared in the same folder.
        db.mediaDao().upsert(row(otherKey, name = "new-name.mkv").copy(sizeBytes = 2_000L))

        mutations().recoverPendingRename()

        assertNotNull("the old row must survive", db.mediaDao().byKey(oldKey))
        assertEquals(2_000L, db.mediaDao().byKey(otherKey)?.sizeBytes)
        assertNull(db.playbackStateDao().byKey(otherKey))
        assertEquals(42_000L, db.playbackStateDao().byKey(oldKey)?.positionMs)
        assertTrue(videoPrefs.renamedKeys.isEmpty())
    }

    // -------------------------------------------------------- case B (keep retrying)

    @Test
    fun `crash window with scan not yet run - journal is kept for later recovery`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")

        mutations().recoverPendingRename()

        // No candidate row yet and the old row is still available: keep the record so
        // the recovery after the next scan can complete the rekey.
        assertNotNull(PendingRenameStore(journal).read())
        assertNotNull(db.mediaDao().byKey(oldKey))
    }

    @Test
    fun `in-place MediaStore rename with the same key clears the stuck journal`() = runTest {
        val key = "content://media/1"
        // MediaStore API 29+ keeps the key on rename; a scan already set the final name.
        db.mediaDao().upsert(row(key, name = "new-name.mkv"))
        PendingRenameStore(journal).write(oldKey = key, newKey = null, finalName = "new-name.mkv")

        mutations().recoverPendingRename()

        assertNotNull(db.mediaDao().byKey(key))
        assertNull(PendingRenameStore(journal).read())
    }

    // ---------------------------------------------------------- case C (file gone)

    @Test
    fun `crash window with old file missing and no candidate - record is dropped`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv", available = false))
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")

        mutations().recoverPendingRename()

        // A scan ran after the crash and found no renamed file: drop the record.
        assertNull(PendingRenameStore(journal).read())
    }

    // ------------------------------------- case D (regression: recorded newKey path)

    @Test
    fun `crash after second journal write - rekey completes as before`() = runTest {
        val oldKey = "content://media/old"
        val newKey = "content://media/new"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 7_000L, speed = 1f, lastPlayedAt = 1L, playCount = 1)
        )
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = newKey, finalName = "new-name.mkv")

        mutations().recoverPendingRename()

        assertNull(db.mediaDao().byKey(oldKey))
        val recovered = db.mediaDao().byKey(newKey)
        assertNotNull(recovered)
        assertEquals("new-name.mkv", recovered?.displayName)
        assertEquals(7_000L, db.playbackStateDao().byKey(newKey)?.positionMs)
        assertNull(PendingRenameStore(journal).read())
    }

    // ---------------------------------------------------- happy path (regression)

    @Test
    fun `rename uses provider disambiguated display name`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        val providerRenamer = object : FileRenamer {
            override fun isValidName(name: String) = FakeRenamer.isValidName(name)
            override fun buildNewName(originalName: String, input: String) =
                FakeRenamer.buildNewName(originalName, input)
            override fun rename(uri: String, displayName: String) =
                FakeRenamer.rename(uri, displayName)
            override fun renameWithName(uri: String, displayName: String): Pair<String, String> {
                val actual = displayName.substringBeforeLast('.') + " (1)." + displayName.substringAfterLast('.')
                return (uri.substringBeforeLast('/') + "/" + actual) to actual
            }
        }
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 3_000L, speed = 1f, lastPlayedAt = 1L, playCount = 1)
        )

        val result = mutations(renamer = providerRenamer).rename(db.mediaDao().byKey(oldKey)!!, "renamed")

        assertTrue(result.isSuccess)
        val renamed = result.getOrThrow()
        assertEquals("renamed (1).mkv", renamed.displayName)
        assertEquals("renamed (1).mkv", db.mediaDao().byKey(renamed.key)?.displayName)
        assertEquals(3_000L, db.playbackStateDao().byKey(renamed.key)?.positionMs)
        assertNull(db.mediaDao().byKey(oldKey))
    }

    @Test
    fun `normal rename still works and rekeys everything`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 11_000L, speed = 1f, lastPlayedAt = 2L, playCount = 1)
        )

        val result = mutations().rename(db.mediaDao().byKey(oldKey)!!, "renamed")

        assertTrue(result.isSuccess)
        assertEquals("renamed.mkv", result.getOrNull()?.displayName)
        assertNull(db.mediaDao().byKey(oldKey))
        assertNotNull(db.mediaDao().byKey(result.getOrThrow().key))
        assertEquals(11_000L, db.playbackStateDao().byKey(result.getOrThrow().key)?.positionMs)
        assertNull(PendingRenameStore(journal).read())
    }

    @Test
    fun `failed durable subtitle effect keeps journal and recovery retries it`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        videoPrefs.failNextRenameEffects = true

        val result = mutations().rename(db.mediaDao().byKey(oldKey)!!, "renamed")

        assertTrue(result.isSuccess)
        val newKey = result.getOrThrow().key
        assertNotNull("journal must survive a failed durable effect", PendingRenameStore(journal).read())
        assertTrue(videoPrefs.renameEffectKeys.isEmpty())

        // Next recovery reaches the recorded-newKey branch and retries the effect.
        mutations().recoverPendingRename()
        assertTrue(videoPrefs.renameEffectKeys.contains(oldKey to newKey))
        assertNull(PendingRenameStore(journal).read())
    }

    // ------------------------------------- fix 3: journal survives rekey failure

    /**
     * Fix 3: when completeRekey's Room transaction fails, the journal must survive
     * (the old code cleared pendingRenames unconditionally after the call), and a
     * later recovery must finish the rekey against the scan-created row.
     */
    @Test
    fun `crash window with candidate row - completeRekey failure keeps journal and retry succeeds`() = runTest {
        val oldKey = "content://media/old"
        val scannedNewKey = "content://media/scanned-new"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 42_000L, speed = 1f, lastPlayedAt = 5L, playCount = 3)
        )
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")
        db.mediaDao().upsert(row(scannedNewKey, name = "new-name.mkv"))

        // One-shot failure inside the rekey transaction path.
        videoPrefs.failNextRenameKey = true
        mutations().recoverPendingRename()

        // Journal kept: the rekey did NOT commit, so nothing must be lost.
        val kept = PendingRenameStore(journal).read()
        assertNotNull(kept)
        assertNotNull(db.mediaDao().byKey(oldKey))
        assertEquals(42_000L, db.playbackStateDao().byKey(oldKey)?.positionMs)
        assertTrue(videoPrefs.renamedKeys.isEmpty())

        // Store recovered: the second recovery adopts the scanned row.
        videoPrefs.failNextRenameKey = false
        mutations().recoverPendingRename()

        assertNull(db.mediaDao().byKey(oldKey))
        val adopted = db.mediaDao().byKey(scannedNewKey)
        assertNotNull(adopted)
        assertEquals(42_000L, db.playbackStateDao().byKey(scannedNewKey)?.positionMs)
        assertTrue(videoPrefs.renamedKeys.contains(oldKey to scannedNewKey))
        assertNull(PendingRenameStore(journal).read())
    }

    /**
     * Fix 3: a DB error while looking up the candidate row must keep the journal —
     * previously suspendCatching().getOrNull() turned the error into `null`, which
     * read as "no renamed file" and (with the row available) kept the record only
     * by accident of the else-branch order; the explicit isFailure path now both
     * logs and preserves the record deterministically.
     */
    @Test
    fun `crash window with DB error on candidate lookup keeps journal`() = runTest {
        val oldKey = "content://media/old"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")

        // Close the DB: every DAO call now fails (candidate lookup included).
        db.close()

        try {
            mutations().recoverPendingRename()
        } catch (_: Throwable) {
            // suspendCatching swallows DAO errors inside recoverLocked; any escape
            // still must not have cleared the journal.
        }

        assertNotNull(PendingRenameStore(journal).read())
    }

    /**
     * Fix 3: the recorded-newKey recovery path must also keep the journal when the
     * completeRekey transaction fails (single owner of clearing).
     */
    @Test
    fun `recorded newKey path also keeps journal when completeRekey fails`() = runTest {
        val oldKey = "content://media/old"
        val newKey = "content://media/new"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, positionMs = 7_000L, speed = 1f, lastPlayedAt = 1L, playCount = 1)
        )
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = newKey, finalName = "new-name.mkv")

        videoPrefs.failNextRenameKey = true
        mutations().recoverPendingRename()

        // Journal kept, nothing rekeyed.
        assertNotNull(PendingRenameStore(journal).read())
        assertNotNull(db.mediaDao().byKey(oldKey))
        assertEquals(7_000L, db.playbackStateDao().byKey(oldKey)?.positionMs)
        assertTrue(videoPrefs.renamedKeys.isEmpty())

        // Recovery after the transient failure completes as in case D.
        videoPrefs.failNextRenameKey = false
        mutations().recoverPendingRename()
        assertNull(db.mediaDao().byKey(oldKey))
        assertEquals(7_000L, db.playbackStateDao().byKey(newKey)?.positionMs)
        assertNull(PendingRenameStore(journal).read())
    }

    /**
     * Fix 4 wiring: a rename flows through the coordinator's two-phase
     * withMediaKeyRenames — prepare before the transaction, commit after — and a
     * failing transaction leaves the coordinator's rename map unpoisoned.
     */
    @Test
    fun `rename uses two-phase remap and failed transaction does not poison coordinator`() = runTest {
        val oldKey = "content://media/old"
        val persistence = RecordingVideoPrefsPersistence()
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))

        // The tx runner fails once: the rekey transaction must abort.
        val ops = MutationOperations(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            videoPrefsDao = db.videoPrefsDao(),
            videoPrefs = videoPrefs,
            videoPrefsPersistence = persistence,
            tx = FailingOnceTxRunner(RoomTransactionRunner(db)),
            renamer = FakeRenamer,
            storage = FakeStorage,
            subtitles = FakeSubtitles,
            contentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            pendingRenames = PendingRenameStore(journal)
        )

        val result = ops.rename(db.mediaDao().byKey(oldKey)!!, "renamed")

        // The transaction failed once; the file name was rolled back and the
        // coordinator saw prepare->rollback, never a committed mapping.
        assertTrue(result.isFailure)
        // Rollback observed for the (oldKey -> newUri) pair the rename attempted.
        val expectedPair = "content://media/old" to "content://media/renamed.mkv"
        assertTrue(persistence.rollbackPairs.contains(expectedPair))
        assertTrue(persistence.committedPairs.isEmpty())
        // The DB row was never rekeyed.
        assertNotNull(db.mediaDao().byKey(oldKey))
    }

    // ------------------------------------- review fix 1: SAF tree delete orphans

    /**
     * Fix 1: removing a SAF tree must delete the tree's playback_state and
     * video_prefs rows together with the media rows — no orphans left behind.
     */
    @Test
    fun `removeSafTree deletes playback states and prefs with the media rows`() = runTest {
        val tree = "content://tree/primary"
        db.mediaDao().upsert(safRow("content://tree/primary/doc/a", tree, "a.mkv"))
        db.mediaDao().upsert(safRow("content://tree/primary/doc/b", tree, "b.mkv"))
        db.mediaDao().upsert(row("content://media/local", name = "local.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("content://tree/primary/doc/a", 1_000L, 1f, 1L, 1)
        )
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("content://tree/primary/doc/b", 2_000L, 1f, 2L, 1)
        )
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("content://media/local", 3_000L, 1f, 3L, 1)
        )
        db.videoPrefsDao().upsert(
            app.player.core.database.VideoPrefsEntity(
                mediaKey = "content://tree/primary/doc/a", modifiedAt = 1L
            )
        )
        FakeStorage.addSafTree(tree)

        mutations().removeSafTree(tree)
        assertTrue(tree !in FakeStorage.safTreesNow())
        assertEquals(1, FakeStorage.removeCalls)

        // Media rows of the tree are gone; local media survives.
        assertNull(db.mediaDao().byKey("content://tree/primary/doc/a"))
        assertNull(db.mediaDao().byKey("content://tree/primary/doc/b"))
        assertNotNull(db.mediaDao().byKey("content://media/local"))
        // No orphaned playback_state rows for the tree; the local one survives.
        assertNull(db.playbackStateDao().byKey("content://tree/primary/doc/a"))
        assertNull(db.playbackStateDao().byKey("content://tree/primary/doc/b"))
        assertNotNull(db.playbackStateDao().byKey("content://media/local"))
        // No orphaned video_prefs row either.
        assertNull(db.videoPrefsDao().byKey("content://tree/primary/doc/a"))
    }

    /**
     * Fix 1 atomicity: if the delete transaction fails, media rows, playback
     * states, and prefs rows must ALL survive (all-or-nothing).
     */
    @Test
    fun `removeSafTree failed transaction keeps media rows states and prefs`() = runTest {
        val tree = "content://tree/primary"
        db.mediaDao().upsert(safRow("content://tree/primary/doc/a", tree, "a.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("content://tree/primary/doc/a", 1_000L, 1f, 1L, 1)
        )
        db.videoPrefsDao().upsert(
            app.player.core.database.VideoPrefsEntity(
                mediaKey = "content://tree/primary/doc/a", modifiedAt = 1L
            )
        )
        FakeStorage.addSafTree(tree)

        // The next withTransaction throws: the whole tree delete must roll back.
        val ops = MutationOperations(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            videoPrefsDao = db.videoPrefsDao(),
            videoPrefs = videoPrefs,
            tx = AlwaysFailingTxRunner,
            renamer = FakeRenamer,
            storage = FakeStorage,
            subtitles = FakeSubtitles,
            contentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            pendingRenames = PendingRenameStore(journal),
            onMediaKeyRemoved = { removedSubtitleKeys += it }
        )
        try {
            ops.removeSafTree(tree)
        } catch (_: IllegalStateException) {
        }

        assertTrue(removedSubtitleKeys.isEmpty())
        assertNotNull(db.mediaDao().byKey("content://tree/primary/doc/a"))
        assertNotNull(db.playbackStateDao().byKey("content://tree/primary/doc/a"))
        assertNotNull(db.videoPrefsDao().byKey("content://tree/primary/doc/a"))
        // Room failure must not unregister the SAF source.
        assertTrue(tree in FakeStorage.safTreesNow())
        assertEquals(0, FakeStorage.removeCalls)
    }

    /**
     * Commit-first: if removing the tree from storage prefs fails after the Room
     * commit, the error propagates and a retry completes idempotently.
     */
    @Test
    fun `removeSafTree storage failure after commit propagates and retry succeeds`() = runTest {
        val tree = "content://tree/primary"
        val key = "content://tree/primary/doc/a"
        db.mediaDao().upsert(safRow(key, tree, "a.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(key, 1_000L, 1f, 1L, 1)
        )
        db.videoPrefsDao().upsert(
            app.player.core.database.VideoPrefsEntity(mediaKey = key, modifiedAt = 1L)
        )
        FakeStorage.addSafTree(tree)
        FakeStorage.failNextRemove = true

        val ops = mutations()
        var failure: Throwable? = null
        try {
            ops.removeSafTree(tree)
        } catch (t: Throwable) {
            failure = t
        }

        assertTrue(failure is IllegalStateException)
        assertEquals(1, FakeStorage.removeCalls)
        // Room committed before the storage failure: rows are already gone.
        assertNull(db.mediaDao().byKey(key))
        assertNull(db.playbackStateDao().byKey(key))
        assertNull(db.videoPrefsDao().byKey(key))
        assertTrue(tree in FakeStorage.safTreesNow())

        ops.removeSafTree(tree)

        assertEquals(2, FakeStorage.removeCalls)
        assertTrue(tree !in FakeStorage.safTreesNow())
    }

    // ------------------------------------- review fix 2: atomic single delete

    /**
     * Fix 2: deleteMediaAndPlaybackState removes the media row AND its
     * playback_state row together; a failure mid-transaction keeps both.
     */
    @Test
    fun `deleteMediaAndPlaybackState is atomic and a failure keeps both rows`() = runTest {
        val key = "content://media/x"
        db.mediaDao().upsert(row(key, name = "x.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(key, 5_000L, 1f, 5L, 2)
        )
        db.videoPrefsDao().upsert(
            app.player.core.database.VideoPrefsEntity(mediaKey = key, modifiedAt = 1L)
        )

        // Failing tx: nothing may disappear (no orphaned state, no missing row).
        val failingOps = MutationOperations(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            videoPrefsDao = db.videoPrefsDao(),
            videoPrefs = videoPrefs,
            tx = AlwaysFailingTxRunner,
            renamer = FakeRenamer,
            storage = FakeStorage,
            subtitles = FakeSubtitles,
            contentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            pendingRenames = PendingRenameStore(journal),
            onMediaKeyRemoved = { removedSubtitleKeys += it }
        )
        try {
            failingOps.deleteMediaAndPlaybackState(key)
        } catch (_: IllegalStateException) {
        }
        assertTrue(removedSubtitleKeys.isEmpty())
        assertNotNull(db.mediaDao().byKey(key))
        assertNotNull(db.playbackStateDao().byKey(key))
        assertNotNull(db.videoPrefsDao().byKey(key))

        // Healthy tx: all associated rows go together.
        mutations().deleteMediaAndPlaybackState(key)
        assertNull(db.mediaDao().byKey(key))
        assertNull(db.playbackStateDao().byKey(key))
        assertNull(db.videoPrefsDao().byKey(key))
        assertEquals(listOf(key), removedSubtitleKeys)
    }

    /**
     * Fix 2 (bulk): removeManyFromDb also removes playback states and prefs rows.
     */
    @Test
    fun `removeManyFromDb deletes states and prefs for all keys`() = runTest {
        val k1 = "content://media/1"
        val k2 = "content://media/2"
        val k3 = "content://media/3"
        listOf(k1, k2, k3).forEach {
            db.mediaDao().upsert(row(it, name = "$it.mkv"))
            db.playbackStateDao().insertIfAbsent(PlaybackStateEntity(it, 1L, 1f, 1L, 1))
        }
        db.videoPrefsDao().upsert(
            app.player.core.database.VideoPrefsEntity(mediaKey = k2, modifiedAt = 1L)
        )

        mutations().removeManyFromDb(listOf(k1, k2))

        assertNull(db.mediaDao().byKey(k1))
        assertNull(db.mediaDao().byKey(k2))
        assertNotNull(db.mediaDao().byKey(k3))
        assertNull(db.playbackStateDao().byKey(k1))
        assertNull(db.playbackStateDao().byKey(k2))
        assertNotNull(db.playbackStateDao().byKey(k3))
        assertNull(db.videoPrefsDao().byKey(k2))
        assertEquals(setOf(k1, k2), removedSubtitleKeys.toSet())
    }

    // ------------------------------------- review fix 3: conditional hash write

    /**
     * Fix 3: a hash computed from old metadata must NOT be pinned onto a row
     * whose file identity changed meanwhile; an unchanged row still gets it.
     */
    @Test
    fun `updateHashIfUnchanged discards stale hash and applies fresh one`() = runTest {
        val key = "content://media/h"
        db.mediaDao().upsert(row(key, name = "h.mkv"))
        val before = db.mediaDao().byKey(key)!!

        // Row unchanged: the hash lands.
        val applied = db.mediaDao().updateHashIfUnchanged(
            key, before.uri, before.sizeBytes, before.dateModifiedSec, "hash-a"
        )
        assertEquals(1, applied)
        assertEquals("hash-a", db.mediaDao().byKey(key)?.contentHash)

        // File replaced (mtime changed on disk and rescanned): the stale hash
        // computed against the OLD identity is discarded.
        val replaced = before.copy(
            dateModifiedSec = before.dateModifiedSec + 10L,
            contentHash = null
        )
        db.mediaDao().upsert(replaced)
        val discarded = db.mediaDao().updateHashIfUnchanged(
            key, before.uri, before.sizeBytes, before.dateModifiedSec, "hash-stale"
        )
        assertEquals(0, discarded)
        assertNull(db.mediaDao().byKey(key)?.contentHash)
    }

    @Test
    fun `direct refresh returning false does not suppress follow-up refreshIfStale`() = runTest {
        var storeCalls = 0
        val sources = object : ScanSources {
            override suspend fun scanMediaStore(): MediaStoreScan? {
                storeCalls++
                return null
            }
            override suspend fun scanSafTree(tree: String): SafScan = error("no SAF trees")
            override suspend fun dupCandidatesExist(): Boolean = false
            override suspend fun runDupFinder() {}
        }
        var now = 1_000L
        val scans = ScanCoordinator(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            storage = FakeStorage,
            videoPrefs = videoPrefs,
            sources = sources,
            tx = RoomTransactionRunner(db),
            scanScope = this,
            io = Dispatchers.Unconfined,
            elapsedRealtime = { now }
        )

        assertFalse("total failure must report false", scans.refresh())
        assertEquals(1, storeCalls)

        now += 1_000L // inside the 60s backoff window
        scans.refreshIfStale(minIntervalMs = 60_000)
        advanceUntilIdle()
        assertEquals("failed direct refresh must not arm the backoff", 2, storeCalls)
    }

    // ------------------------------------- review fixes: recovery scope and live state

    @Test
    fun `rename recovery ignores a same-name row on another volume`() = runTest {
        val oldKey = "content://media/old"
        val wrongKey = "content://media/sd-new"
        val rightKey = "content://media/primary-new"
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, 31_000L, 1f, 2L, 1)
        )
        // Insert the other-volume row first so an unscoped LIMIT 1 lookup would pick it.
        db.mediaDao().upsert(row(wrongKey, name = "new-name.mkv").copy(volume = "sdcard"))
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")

        mutations().recoverPendingRename()

        // No same-volume candidate yet: keep old row and journal, leave other volume alone.
        assertNotNull(db.mediaDao().byKey(oldKey))
        assertNotNull(PendingRenameStore(journal).read())
        assertNotNull(db.mediaDao().byKey(wrongKey))
        assertNull(db.playbackStateDao().byKey(wrongKey))
        assertFalse(videoPrefs.renamedKeys.contains(oldKey to wrongKey))

        // A scan creates the renamed row on the same volume; recovery adopts that one.
        db.mediaDao().upsert(row(rightKey, name = "new-name.mkv"))
        mutations().recoverPendingRename()

        assertNull(db.mediaDao().byKey(oldKey))
        assertTrue(videoPrefs.renamedKeys.contains(oldKey to rightKey))
        assertNotNull(db.mediaDao().byKey(wrongKey))
        assertEquals(31_000L, db.playbackStateDao().byKey(rightKey)?.positionMs)
        assertNull(PendingRenameStore(journal).read())
    }

    @Test
    fun `rename recovery clears stale missing flags on adopted candidate`() = runTest {
        val oldKey = "content://media/old"
        val scannedNewKey = "content://media/scanned-new"
        // A scan marked the old row missing before recovery ran.
        db.mediaDao().upsert(row(oldKey, name = "old-name.mkv", available = false))
        PendingRenameStore(journal).write(oldKey = oldKey, newKey = null, finalName = "new-name.mkv")
        db.mediaDao().upsert(row(scannedNewKey, name = "new-name.mkv"))

        mutations().recoverPendingRename()

        val adopted = db.mediaDao().byKey(scannedNewKey)
        assertNotNull(adopted)
        assertTrue(adopted!!.available)
        assertEquals(0L, adopted.missingAt)
    }

    @Test
    fun `pending rename journal write leaves no temporary file`() = runTest {
        val store = PendingRenameStore(journal)
        store.write(oldKey = "old-1", newKey = null, finalName = "one.mkv")
        store.write(oldKey = "old-2", newKey = "new-2", finalName = "two.mkv")

        assertEquals(
            PendingRenameStore.Record("old-2", "new-2", "two.mkv"),
            store.read()
        )
        assertFalse(File(journal.parentFile, journal.name + ".tmp").exists())
    }

    // ------------------------------------- review fix: durable subtitle cleanup

    @Test
    fun `removeSafTree cleanup removes durable subtitles for tree keys after commit`() = runTest {
        val tree = "content://tree/primary"
        val a = "content://tree/primary/doc/a"
        val b = "content://tree/primary/doc/b"
        db.mediaDao().upsert(safRow(a, tree, "a.mkv"))
        db.mediaDao().upsert(safRow(b, tree, "b.mkv"))
        db.mediaDao().upsert(row("content://media/local", name = "local.mkv"))
        FakeStorage.addSafTree(tree)

        mutations().removeSafTree(tree)

        assertEquals(setOf(a, b), removedSubtitleKeys.toSet())
        assertEquals(2, removedSubtitleKeys.size)
    }

    // ------------------------------------- review fix: legacy SAF rekey

    @Test
    fun `legacy SAF duplicate keeps state and subtitle binding on MediaStore key`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"
        val oldKey = "content://com.android.externalstorage.documents/tree/primary%3AMovies/document/clip"
        val storeKey = "content://media/external/video/media/42"
        db.mediaDao().upsert(
            safRow(oldKey, tree, "clip.mkv").copy(folderPath = "Movies")
        )
        db.mediaDao().upsert(row(storeKey, name = "clip.mkv", folder = "Movies"))
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity(oldKey, 12_345L, 1f, 3L, 2)
        )
        FakeStorage.treeState.value = setOf(tree)

        val sources = object : ScanSources {
            override suspend fun scanMediaStore(): MediaStoreScan = object : MediaStoreScan {
                override val results: Map<String, VolumeScanResult> = emptyMap()
                override val enumerated = true
            }
            override suspend fun scanSafTree(tree: String): SafScan = object : SafScan {
                override val rows: List<MediaEntity> = emptyList()
                override val errors: List<String> = emptyList()
                override val rootAccessDenied = false
                override val incomplete = false
            }
            override suspend fun dupCandidatesExist(): Boolean = false
            override suspend fun runDupFinder() {}
        }
        val scans = ScanCoordinator(
            mediaDao = db.mediaDao(),
            playbackStateDao = db.playbackStateDao(),
            storage = FakeStorage,
            videoPrefs = videoPrefs,
            sources = sources,
            tx = RoomTransactionRunner(db),
            scanScope = backgroundScope,
            io = kotlinx.coroutines.Dispatchers.Unconfined
        )

        scans.refresh()

        assertNull(db.mediaDao().byKey(oldKey))
        assertNotNull(db.mediaDao().byKey(storeKey))
        assertEquals(12_345L, db.playbackStateDao().byKey(storeKey)?.positionMs)
        assertNull(db.playbackStateDao().byKey(oldKey))
        assertTrue(videoPrefs.renamedKeys.contains(oldKey to storeKey))
        assertTrue(videoPrefs.renameEffectKeys.contains(oldKey to storeKey))
    }
}

/** Tx runner whose every withTransaction call fails. */
private object AlwaysFailingTxRunner : DbTransactionRunner {
    override suspend fun <R> withTransaction(block: suspend () -> R): R =
        throw IllegalStateException("injected transaction failure")
}

/** Tx runner whose first withTransaction call fails once. */
private class FailingOnceTxRunner(
    private val inner: RoomTransactionRunner
) : DbTransactionRunner {
    private var failedOnce = false
    override suspend fun <R> withTransaction(block: suspend () -> R): R {
        if (!failedOnce) {
            failedOnce = true
            throw IllegalStateException("injected transaction failure")
        }
        return inner.withTransaction(block)
    }
}

/** Records two-phase rename phases without touching real slots. */
private class RecordingVideoPrefsPersistence : VideoPrefsPersistence {
    val committedPairs = mutableListOf<Pair<String, String>>()
    val rollbackPairs = mutableListOf<Pair<String, String>>()

    override fun offerSnapshot(key: String, prefs: VideoPrefs): Boolean = true
    override fun pendingSnapshotFor(key: String): VideoPrefs? = null
    override suspend fun applyDurableExtSubUri(key: String, uri: String?) {}
    override suspend fun onMediaKeyRenamed(oldKey: String, newKey: String) {}
    override suspend fun flushNow() {}
    override val persisted = MutableSharedFlow<Pair<String, VideoPrefs>>()
    override suspend fun <R> withMediaKeyRenames(
        pairs: List<Pair<String, String>>,
        commit: suspend () -> R
    ): R =
        try {
            val result = commit()
            committedPairs += pairs
            result
        } catch (t: Throwable) {
            rollbackPairs += pairs
            throw t
        }
}

private object FakeRenamer : FileRenamer {
    override fun isValidName(name: String): Boolean = name.isNotBlank() && !name.contains('/')

    override fun buildNewName(originalName: String, input: String): String {
        val ext = originalName.substringAfterLast('.', "mkv")
        return if (input.contains('.')) input else "$input.$ext"
    }

    override fun rename(uri: String, displayName: String): String? =
        uri.substringBeforeLast('/') + "/" + displayName
}

private class FakeVideoPrefsRepo : VideoPreferencesRepository {
    val renamedKeys = mutableListOf<Pair<String, String>>()
    private val rows = HashMap<String, VideoPrefs>()

    /** One-shot failure injection for the next renameKey call. */
    var failNextRenameKey: Boolean = false

    override suspend fun get(mediaKey: String): VideoPrefs = rows[mediaKey] ?: VideoPrefs()
    override suspend fun save(mediaKey: String, p: VideoPrefs) { rows[mediaKey] = p }
    override suspend fun ensureReady() {}
    override suspend fun renameKey(oldKey: String, newKey: String) {
        if (failNextRenameKey) {
            failNextRenameKey = false
            throw IllegalStateException("injected rekey failure")
        }
        renamedKeys += oldKey to newKey
    }
    val renameEffectKeys = mutableListOf<Pair<String, String>>()

    /** One-shot failure injection for the next renameKeyEffects call. */
    var failNextRenameEffects: Boolean = false

    override suspend fun renameKeyEffects(oldKey: String, newKey: String) {
        if (failNextRenameEffects) {
            failNextRenameEffects = false
            throw IllegalStateException("injected durable effect failure")
        }
        renameEffectKeys += oldKey to newKey
    }
    override suspend fun cleanupOrphans() {}
    override val legacyImportFailed = MutableStateFlow(false)
    override fun acknowledgeLegacyImportFailure() {}
}

private object FakeStorage : StorageSettingsRepository {
    val treeState = MutableStateFlow<Set<String>>(emptySet())
    var removeCalls = 0
    var failNextRemove = false
    override fun sortFlow(type: MediaType): Flow<Pair<SortField, Boolean>> = MutableStateFlow(SortField.NAME to true)
    override suspend fun setSort(type: MediaType, field: SortField, asc: Boolean) {}
    override val safTrees: Flow<Set<String>> = treeState
    override suspend fun safTreesNow(): Set<String> = treeState.value
    override suspend fun addSafTree(tree: String) { treeState.value = treeState.value + tree }
    override suspend fun removeSafTree(tree: String) {
        removeCalls++
        if (failNextRemove) {
            failNextRemove = false
            throw IllegalStateException("injected storage remove failure")
        }
        treeState.value = treeState.value - tree
    }
    override val showHiddenFiles: Flow<Boolean> = MutableStateFlow(false)
    override suspend fun showHiddenFilesNow(): Boolean = false
    override suspend fun setShowHiddenFiles(enabled: Boolean) {}
}

private object FakeSubtitles : SubtitleSettingsRepository {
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
