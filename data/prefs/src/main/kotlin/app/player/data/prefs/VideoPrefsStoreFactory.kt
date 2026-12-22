package app.player.data.prefs

import android.content.Context
import app.player.core.database.DbTransactionRunner
import app.player.core.database.VideoPrefsDao
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import java.io.File

class VideoPrefsStoreFactory(
    private val context: Context,
    private val log: AppLogger = NoopAppLogger
) {
    private val appContext = context.applicationContext

    fun create(
        dao: VideoPrefsDao,
        tx: DbTransactionRunner,

        keyRemoved: (String) -> Unit = {},
        keyRenamed: (String, String) -> Boolean = { _, _ -> false },

        remapExtSubUri: (String, String, String?) -> String? = { _, _, uri -> uri }
    ): VideoPrefsRoomStore {
        val legacyFile = LegacyVideoPrefsFile(legacyVideoPrefsFile(appContext))
        val migrator = LegacyVideoPrefsMigrator(
            dao = dao,
            snapshot = { legacyFile.readEntries() },
            removeLegacy = { legacyFile.remove() },
            log = log
        )
        return VideoPrefsRoomStore(
            dao = dao,
            tx = tx,
            legacyImport = { migrator.importOnce() },
            keyRemoved = keyRemoved,
            keyRenamed = keyRenamed,
            remapExtSubUri = remapExtSubUri,
            importFailed = { attempt, error ->
                log.warn("VideoPrefs", "legacy import failed (attempt $attempt)", error)
            }
        )
    }

    companion object {

        internal fun legacyVideoPrefsFile(context: Context): File =
            File(File(context.applicationContext.filesDir, "datastore"), "video_prefs.preferences_pb")
    }
}
