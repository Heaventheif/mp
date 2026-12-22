package app.player.data.repo
import app.player.core.database.DbTransactionRunner

import app.player.core.suspendCatching
import android.content.Context
import app.player.core.database.MediaDao
import app.player.core.database.MediaEntity
import app.player.core.database.SafProbeRow
import app.player.data.source.MediaStoreScanner
import app.player.data.source.SafScanner
import app.player.data.source.VolumeScanResult
import app.player.domain.StorageSettingsRepository
import app.player.core.log.AppLogger
import app.player.core.log.tryOrLog
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface ScanSources {

    suspend fun scanMediaStore(): MediaStoreScan?

    suspend fun scanSafTree(tree: String): SafScan

    suspend fun dupCandidatesExist(): Boolean

    suspend fun runDupFinder()

    suspend fun safZeroDurationRows(limit: Int): List<SafProbeRow> = emptyList()

    suspend fun probeDurationMs(uri: String): Long = -1L
}

interface MediaStoreScan {
    val results: Map<String, VolumeScanResult>
    val enumerated: Boolean
}

interface SafScan {
    val rows: List<MediaEntity>
    val errors: List<String>
    val rootAccessDenied: Boolean
    val incomplete: Boolean

    val error: String? get() = null
}

class DefaultScanSources(
    private val context: Context,
    private val mediaDao: MediaDao,
    private val tx: DbTransactionRunner,

    private val storage: StorageSettingsRepository,
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) : ScanSources {

    override suspend fun scanMediaStore(): MediaStoreScan? {
        val showHidden = storage.showHiddenFilesNow()
        val store = tryOrLog(log, "LibScan") { MediaStoreScanner(context, showHidden, log).scanAll() } ?: return null
        return object : MediaStoreScan {
            override val results = store.results
            override val enumerated = store.enumerated
        }
    }

    override suspend fun scanSafTree(tree: String): SafScan {
        val scanner = SafScanner(context, storage.showHiddenFilesNow(), log)
        val scanned = suspendCatching { scanner.scan(tree) }
        if (scanned.isFailure) {
            return object : SafScan {
                override val rows = emptyList<MediaEntity>()
                override val errors = emptyList<String>()
                override val rootAccessDenied = false
                override val incomplete = true
                override val error =
                    scanned.exceptionOrNull()?.message ?: "scan failed"
            }
        }
        return object : SafScan {
            override val rows = scanned.getOrDefault(emptyList())
            override val errors = scanner.errors
            override val rootAccessDenied = scanner.rootAccessDenied
            override val incomplete = scanner.incomplete
        }
    }

    override suspend fun dupCandidatesExist(): Boolean =
        mediaDao.hasUnhashedDupCandidates()

    override suspend fun safZeroDurationRows(limit: Int): List<SafProbeRow> =
        mediaDao.safZeroDurationKeys(limit)

    override suspend fun probeDurationMs(uri: String): Long =
        withContext(Dispatchers.IO) {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri.toUri())
                suspendCatching {
                    retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull() ?: -1L
                }.getOrDefault(-1L)
            } catch (_: Exception) {
                -1L
            } finally {
                suspendCatching { retriever.release() }
            }
        }

    override suspend fun runDupFinder() {
        app.player.data.source.DupFinder.run(mediaDao, tx, context.contentResolver)
    }
}
