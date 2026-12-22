package app.player.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MediaEntity::class,
        PlaybackStateEntity::class,
        VideoPrefsEntity::class
    ],
    version = 10,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun mediaDao(): MediaDao

    abstract fun playbackStateDao(): PlaybackStateDao

    abstract fun videoPrefsDao(): VideoPrefsDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        internal val MIGRATION_1_2 = object : Migration(1, 2) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN folderPath TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_type_folderPath ON media (type, folderPath)"
                )
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {

            override fun migrate(db: SupportSQLiteDatabase) {

                for (table in listOf("playlist_item", "playlist", "favorite")) {
                    dropTableIfEmpty(db, table)
                }
                db.execSQL("DROP INDEX IF EXISTS index_media_searchKey")
            }
        }

        private fun dropTableIfEmpty(db: SupportSQLiteDatabase, table: String) {
            val exists = db.query(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='$table'"
            ).use { it.moveToFirst() }
            if (!exists) return
            val hasRows = db.query("SELECT 1 FROM `$table` LIMIT 1").use { it.moveToFirst() }
            if (!hasRows) db.execSQL("DROP TABLE IF EXISTS `$table`")
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_playback_state_lastPlayedAt ON playback_state (lastPlayedAt)"
                )
                db.execSQL("UPDATE media SET contentHash = NULL")
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE media SET contentHash = NULL")
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_type_available_sortKey ON media (type, available, sortKey)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_source_volume ON media (source, volume)"
                )
                db.execSQL("UPDATE media SET contentHash = NULL")
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE media SET durationMs = 0 WHERE durationMs < 0")
            }
        }

        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `video_prefs` (" +
                        "`mediaKey` TEXT NOT NULL, " +
                        "`delayUs` INTEGER NOT NULL, " +
                        "`subBottom` REAL, " +
                        "`rotate` INTEGER NOT NULL, " +
                        "`aspect` INTEGER NOT NULL, " +
                        "`brightness` REAL NOT NULL, " +
                        "`subEnabled` INTEGER, " +
                        "`subDelayUs` INTEGER, " +
                        "`subSize` REAL, " +
                        "`subColor` INTEGER, " +
                        "`extSubUri` TEXT, " +
                        "`subTrack` TEXT, " +
                        "`modifiedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`mediaKey`))"
                )
            }
        }

        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS index_media_type_sortKey")
                db.execSQL(
                    "DROP INDEX IF EXISTS index_media_type_dateModifiedSec"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_type_available_dateModifiedSec`" +
                        " ON `media` (`type`, `available`, `dateModifiedSec`)"
                )

                db.execSQL("DROP INDEX IF EXISTS index_media_type_sizeBytes")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_type_available_sizeBytes`" +
                        " ON `media` (`type`, `available`, `sizeBytes`)"
                )

                db.execSQL("DROP INDEX IF EXISTS index_media_type_durationMs")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_type_available_durationMs`" +
                        " ON `media` (`type`, `available`, `durationMs`)"
                )

                db.execSQL("DROP INDEX IF EXISTS index_media_type_folderPath")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_type_available_folderPath`" +
                        " ON `media` (`type`, `available`, `folderPath`)"
                )
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `media` ADD COLUMN `missingAt` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "UPDATE media SET missingAt = CAST(strftime('%s','now') AS INTEGER) * 1000 " +
                        "WHERE available = 0"
                )
            }
        }

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "player.db"
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                        MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
                        MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10
                    )
                    .build()
                    .also { instance = it }
            }
    }
}
