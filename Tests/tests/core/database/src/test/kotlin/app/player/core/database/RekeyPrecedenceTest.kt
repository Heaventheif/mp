package app.player.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rekey must not let an older legacy/SAF row overwrite newer MediaStore state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RekeyPrecedenceTest {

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

    @Test
    fun `playback rekey keeps newer target row`() = runBlocking {
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("old", 100L, 1f, lastPlayedAt = 10L, playCount = 1)
        )
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("new", 200L, 1.5f, lastPlayedAt = 20L, playCount = 5)
        )

        db.playbackStateDao().rekey("old", "new")

        assertNull(db.playbackStateDao().byKey("old"))
        val target = db.playbackStateDao().byKey("new")
        assertNotNull(target)
        assertEquals(200L, target?.positionMs)
        assertEquals(5, target?.playCount)
    }

    @Test
    fun `playback rekey moves an older row over nothing`() = runBlocking {
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("old", 100L, 1f, lastPlayedAt = 10L, playCount = 1)
        )

        db.playbackStateDao().rekey("old", "new")

        assertNull(db.playbackStateDao().byKey("old"))
        assertEquals(100L, db.playbackStateDao().byKey("new")?.positionMs)
    }

    @Test
    fun `playback rekey lets a newer legacy row replace an older target`() = runBlocking {
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("old", 300L, 1f, lastPlayedAt = 30L, playCount = 9)
        )
        db.playbackStateDao().insertIfAbsent(
            PlaybackStateEntity("new", 200L, 1f, lastPlayedAt = 20L, playCount = 2)
        )

        db.playbackStateDao().rekey("old", "new")

        assertNull(db.playbackStateDao().byKey("old"))
        assertEquals(300L, db.playbackStateDao().byKey("new")?.positionMs)
        assertEquals(9, db.playbackStateDao().byKey("new")?.playCount)
    }

    @Test
    fun `video prefs rekey keeps newer target row`() = runBlocking {
        db.videoPrefsDao().upsert(
            VideoPrefsEntity("old", brightness = 0.2f, modifiedAt = 10L)
        )
        db.videoPrefsDao().upsert(
            VideoPrefsEntity("new", brightness = 0.8f, modifiedAt = 20L)
        )

        db.videoPrefsDao().rekey("old", "new")

        assertNull(db.videoPrefsDao().byKey("old"))
        assertEquals(0.8f, db.videoPrefsDao().byKey("new")?.brightness ?: -1f, 0.0001f)
    }

    @Test
    fun `video prefs rekey moves a newer legacy row`() = runBlocking {
        db.videoPrefsDao().upsert(
            VideoPrefsEntity("old", brightness = 0.4f, modifiedAt = 30L)
        )
        db.videoPrefsDao().upsert(
            VideoPrefsEntity("new", brightness = 0.8f, modifiedAt = 20L)
        )

        db.videoPrefsDao().rekey("old", "new")

        assertNull(db.videoPrefsDao().byKey("old"))
        assertEquals(0.4f, db.videoPrefsDao().byKey("new")?.brightness ?: -1f, 0.0001f)
    }
}
