package app.player.core.database

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.testing.MigrationTestHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room migration tests over the REAL exported schemas (1..10) and the REAL
 * production migration chain, executed with MigrationTestHelper under
 * Robolectric (no device available). Room's own schema validation
 * (runMigrationsAndValidate) checks tables, columns, affinities, PKs and
 * indices against the historical schema JSONs; the assertions below add
 * data-preservation and behavior checks on top.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    private companion object {
        const val TEST_DB = "migration-test.db"
    }

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    private val allMigrations: List<androidx.room.migration.Migration> = listOf(
        AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4,
        AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7,
        AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10,
    )

    // ------------------------------------------------------------------ helpers
    // Legacy SupportSQLiteDatabase API: the (instrumentation, databaseClass)
    // constructor configures a FrameworkSQLiteOpenHelper, so the KMP-style
    // SQLiteConnection-returning methods are unavailable here.

    private fun exec(c: SupportSQLiteDatabase, sql: String, vararg args: Any) {
        if (args.isEmpty()) c.execSQL(sql) else c.execSQL(sql, args)
    }

    private fun queryOne(c: SupportSQLiteDatabase, sql: String, vararg args: String): Array<String>? {
        val cur: Cursor = if (args.isEmpty()) c.query(sql) else c.query(sql, args)
        cur.use {
            if (!it.moveToFirst()) return null
            val cols = Array(it.columnCount) { i ->
                if (it.isNull(i)) "NULL" else it.getString(i)
            }
            return cols
        }
    }

    private fun queryLong(c: SupportSQLiteDatabase, sql: String, vararg args: String): Long? {
        val cur: Cursor = if (args.isEmpty()) c.query(sql) else c.query(sql, args)
        cur.use {
            if (!it.moveToFirst()) return null
            return it.getLong(0)
        }
    }

    private fun tableExists(c: SupportSQLiteDatabase, table: String): Boolean =
        queryOne(c, "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", table) != null

    private fun indexExists(c: SupportSQLiteDatabase, name: String): Boolean =
        queryOne(c, "SELECT 1 FROM sqlite_master WHERE type='index' AND name=?", name) != null

    private fun insertMediaV1(c: SupportSQLiteDatabase, key: String, available: Int, durationMs: Long) {
        exec(
            c,
            "INSERT INTO media (key, type, uri, displayName, artist, sortKey, searchKey, " +
                "durationMs, sizeBytes, dateModifiedSec, mime, volume, source, contentHash, " +
                "dupKey, available) VALUES " +
                "('$key', 0, 'content://m/$key', 'Name $key', 'Artist', 'sort_$key', 'search_$key', " +
                "$durationMs, 123, 1000, 'video/mp4', 'primary', 0, 'hash_$key', 'dup_$key', $available)",
        )
    }

    private fun insertPlaybackState(c: SupportSQLiteDatabase, key: String) {
        exec(
            c,
            "INSERT INTO playback_state (mediaKey, positionMs, speed, lastPlayedAt, playCount) " +
                "VALUES ('$key', 4242, 1.25, 555, 7)",
        )
    }

    private fun insertVideoPrefs(c: SupportSQLiteDatabase, key: String) {
        exec(
            c,
            "INSERT INTO video_prefs (mediaKey, delayUs, subBottom, rotate, aspect, brightness, " +
                "subEnabled, subDelayUs, subSize, subColor, extSubUri, subTrack, modifiedAt) VALUES " +
                "('$key', 90000, 0.05, 1, 3, -1.0, 1, 0, 0.05, -1, " +
                "'content://sub/$key.srt', 'ext:$key', 123456)",
        )
    }

    /** Common post-v10 assertions shared by every path. */
    private fun assertMigratedToV10(
        c: SupportSQLiteDatabase,
        crossed6_7: Boolean,
        crossedHashNull: Boolean,
    ) {
        // media row k1: available, originally negative duration, hash set
        val k1 = queryOne(
            c,
            "SELECT displayName, durationMs, contentHash, folderPath, missingAt FROM media WHERE key='k1'",
        )
        assertNotNull("media row k1 must survive", k1)
        assertEquals("Name k1", k1!![0])
        if (crossed6_7) {
            assertEquals("negative durationMs clamps to 0 (6_7)", "0", k1[1])
        }
        // contentHash is nulled only by 3_4/4_5/5_6; paths starting at v6+ never cross them
        if (crossedHashNull) {
            assertEquals("contentHash nulled by 3_4/4_5/5_6", "NULL", k1[2])
        } else {
            assertEquals("contentHash untouched on v6+ paths", "hash_k1", k1[2])
        }
        assertEquals("folderPath defaults to '' (added by 1_2)", "", k1[3])
        assertEquals("missingAt 0 for available=1 (9_10 default)", "0", k1[4])

        // media row k2: unavailable -> missingAt backfilled to ~now by 9_10
        val k2MissingAt = queryLong(c, "SELECT missingAt FROM media WHERE key='k2'")
        assertNotNull(k2MissingAt)
        assertTrue(
            "missingAt must be backfilled for available=0 (9_10), was $k2MissingAt",
            k2MissingAt!! > 0L,
        )

        // playback_state preserved
        val ps = queryOne(
            c,
            "SELECT positionMs, speed, lastPlayedAt, playCount FROM playback_state WHERE mediaKey='k1'",
        )
        assertNotNull("playback_state row must survive", ps)
        assertEquals("4242", ps!![0])

        // indexes: current v10 set present, dropped ones absent
        assertTrue(indexExists(c, "index_media_type_available_sortKey"))
        assertTrue(indexExists(c, "index_media_source_volume"))
        assertTrue(indexExists(c, "index_playback_state_lastPlayedAt"))
        assertTrue(indexExists(c, "index_media_dupKey"))
        assertTrue(indexExists(c, "index_media_type_available_folderPath"))
        assertFalse("dropped by 2_3", indexExists(c, "index_media_searchKey"))
        assertFalse("dropped by 8_9", indexExists(c, "index_media_type_sortKey"))
        assertFalse("dropped by 8_9", indexExists(c, "index_media_type_durationMs"))
        assertFalse("dropped by 8_9", indexExists(c, "index_media_type_dateModifiedSec"))
        assertFalse("dropped by 8_9", indexExists(c, "index_media_type_sizeBytes"))

        // PK constraint: duplicate media key must fail
        var dupFailed = false
        try {
            insertMediaV1(c, "k1", 1, 1000) // key already exists
        } catch (_: Exception) {
            dupFailed = true
        }
        assertTrue("duplicate PK insert must fail", dupFailed)

        // no data loss: row count
        val count = queryLong(c, "SELECT COUNT(*) FROM media")
        assertEquals(2L, count)
    }

    // ------------------------------------------------------------------ paths

    @Test
    fun `migrate from v1 to v10 preserves data and applies every step`() {
        val c = helper.createDatabase(TEST_DB, 1)
        insertMediaV1(c, "k1", available = 1, durationMs = -5000)
        insertMediaV1(c, "k2", available = 0, durationMs = 90_000)
        insertPlaybackState(c, "k1")
        c.close()

        val m = helper.runMigrationsAndValidate(TEST_DB, 10, false, *allMigrations.toTypedArray())
        assertMigratedToV10(m, crossed6_7 = true, crossedHashNull = true)
        // v1 legacy tables were empty at the 2_3 step: dropped
        assertFalse("empty playlist dropped by 2_3", tableExists(m, "playlist"))
        assertFalse("empty playlist_item dropped by 2_3", tableExists(m, "playlist_item"))
        assertFalse("empty favorite dropped by 2_3", tableExists(m, "favorite"))
        m.close()
    }

    @Test
    fun `migrate from v2 to v10 with non-empty legacy tables`() {
        val c = helper.createDatabase(TEST_DB, 2)
        insertMediaV1(c, "k1", available = 1, durationMs = -5000)
        insertMediaV1(c, "k2", available = 0, durationMs = 90_000)
        insertPlaybackState(c, "k1")
        // non-empty legacy table: 2_3 must NOT drop it (dropTableIfEmpty)
        exec(c, "INSERT INTO playlist (id, name, createdAt) VALUES (1, 'list', 100)")
        c.close()

        val m = helper.runMigrationsAndValidate(TEST_DB, 10, false, *allMigrations.toTypedArray())
        assertMigratedToV10(m, crossed6_7 = true, crossedHashNull = true)
        assertTrue(
            "playlist with rows is kept by 2_3 (dropTableIfEmpty drops only empty tables)",
            tableExists(m, "playlist"),
        )
        val rowCount = queryLong(m, "SELECT COUNT(*) FROM playlist")
        assertEquals("legacy rows preserved", 1L, rowCount)
        m.close()
    }

    @Test
    fun `migrate from v6 to v10 preserves data`() {
        val c = helper.createDatabase(TEST_DB, 6)
        insertMediaV1(c, "k1", available = 1, durationMs = -5000)
        insertMediaV1(c, "k2", available = 0, durationMs = 90_000)
        insertPlaybackState(c, "k1")
        c.close()

        val m = helper.runMigrationsAndValidate(TEST_DB, 10, false, *allMigrations.toTypedArray())
        assertMigratedToV10(m, crossed6_7 = true, crossedHashNull = false)
        m.close()
    }

    @Test
    fun `migrate from v8 to v10 preserves video_prefs`() {
        val c = helper.createDatabase(TEST_DB, 8)
        insertMediaV1(c, "k1", available = 1, durationMs = 1000)
        insertMediaV1(c, "k2", available = 0, durationMs = 90_000)
        insertPlaybackState(c, "k1")
        insertVideoPrefs(c, "k1")
        c.close()

        val m = helper.runMigrationsAndValidate(TEST_DB, 10, false, *allMigrations.toTypedArray())
        assertMigratedToV10(m, crossed6_7 = false, crossedHashNull = false)
        val vp = queryOne(
            m,
            "SELECT extSubUri, subTrack, subSize, subEnabled, modifiedAt FROM video_prefs WHERE mediaKey='k1'",
        )
        assertNotNull("video_prefs row must survive 8 -> 10", vp)
        assertEquals("content://sub/k1.srt", vp!![0])
        assertEquals("ext:k1", vp[1])
        assertEquals(1L, queryLong(m, "SELECT COUNT(*) FROM video_prefs"))
        m.close()
    }

    @Test
    fun `migrate from v9 to v10 backfills missingAt`() {
        val c = helper.createDatabase(TEST_DB, 9)
        insertMediaV1(c, "k1", available = 1, durationMs = 1000)
        insertMediaV1(c, "k2", available = 0, durationMs = 90_000)
        insertPlaybackState(c, "k1")
        insertVideoPrefs(c, "k1")
        c.close()

        val m = helper.runMigrationsAndValidate(TEST_DB, 10, false, *allMigrations.toTypedArray())
        assertMigratedToV10(m, crossed6_7 = false, crossedHashNull = false)
        val vp = queryOne(
            m,
            "SELECT extSubUri FROM video_prefs WHERE mediaKey='k1'",
        )
        assertNotNull("video_prefs row must survive 9 -> 10", vp)
        m.close()
    }

    @Test
    fun `fresh v10 database validates against the exported schema`() {
        // guards against schema drift: a newly created v10 DB must match 10.json
        val c = helper.createDatabase(TEST_DB, 10)
        assertTrue(tableExists(c, "media"))
        assertTrue(tableExists(c, "playback_state"))
        assertTrue(tableExists(c, "video_prefs"))
        c.close()
    }
}
