package app.player.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rows whose hash failed once must still wake the duplicate finder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DupCandidateQueryTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(key: String, hash: String?, dupKey: String? = "1000:5000") = MediaEntity(
        key = key, type = 1, uri = "content://media/external/video/media/$key", displayName = "$key.mp4",
        sortKey = key, searchKey = key, durationMs = 5000L, sizeBytes = 1000L, dateModifiedSec = 1L,
        volume = "external", source = 0, contentHash = hash, dupKey = dupKey
    )

    @Test
    fun `a pair of failed hashes is a candidate`() = runBlocking {
        db.mediaDao().upsertAll(listOf(row("a", ""), row("b", "")))
        assertTrue(db.mediaDao().hasUnhashedDupCandidates())
    }

    @Test
    fun `a hashed pair is not a candidate`() = runBlocking {
        db.mediaDao().upsertAll(listOf(row("a", "x"), row("b", "x")))
        assertFalse(db.mediaDao().hasUnhashedDupCandidates())
    }

    @Test
    fun `an unhashed row without a duplicate is not a candidate`() = runBlocking {
        db.mediaDao().upsertAll(listOf(row("a", ""), row("b", "y", dupKey = "2000:5000")))
        assertFalse(db.mediaDao().hasUnhashedDupCandidates())
    }
}
