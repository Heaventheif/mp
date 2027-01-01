package app.player.data.repo
import app.player.core.database.DbTransactionRunner

import app.player.core.log.AppLogger
import android.os.Build
import app.player.core.suspendCatching
import app.player.core.database.MediaDao
import app.player.core.database.PlaybackStateDao
import app.player.core.database.SyncFingerprint
import app.player.data.source.MediaStoreScanner
import app.player.data.source.VolumeKeys
import app.player.data.source.VolumeScanResult
import app.player.domain.StorageSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ScanCoordinator(
    private val mediaDao: MediaDao,
    private val playbackStateDao: PlaybackStateDao,

    private val storage: StorageSettingsRepository,

    private val videoPrefs: VideoPreferencesRepository,

    // D-23: when present, pending video_prefs writes are remapped before scan rekeys.
    private val videoPrefsPersistence: VideoPrefsPersistence? = null,

    private val sources: ScanSources,
    private val tx: DbTransactionRunner,

    private val scanScope: CoroutineScope,

    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,

    private val probeTimeoutMs: Long = 10_000L,

    private val elapsedRealtime: () -> Long = { android.os.SystemClock.elapsedRealtime() },

    private val nowMs: () -> Long = System::currentTimeMillis,

    private val log: AppLogger = app.player.core.log.NoopAppLogger,
    coordinationMutex: Mutex = Mutex()
) {
    private val scanMutex = coordinationMutex

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _lastScanErrors = MutableStateFlow<List<String>>(emptyList())
    val lastScanErrors: StateFlow<List<String>> = _lastScanErrors.asStateFlow()

    private val neverScanned = Long.MIN_VALUE

    @Volatile
    private var lastScanAt = neverScanned

    @Volatile
    private var staleScanInFlight = false

    // Last successful scan time, restored if a stale-triggered refresh fails.
    private var previousScanAt = neverScanned

    private var dupJob: Job? = null
    private val dupIo = Dispatchers.IO.limitedParallelism(1)

    private val scanCount = java.util.concurrent.atomic.AtomicInteger(0)

    private val safProbe = SafDurationProbe(
        mediaDao, sources, scanMutex, io, probeTimeoutMs, elapsedRealtime, log
    )

    fun refreshIfStale(minIntervalMs: Long = 60_000) {

        val now = elapsedRealtime()
        synchronized(this) {
            if (staleScanInFlight || scanMutex.isLocked) return
            if (lastScanAt != neverScanned && now - lastScanAt < minIntervalMs) return

            previousScanAt = lastScanAt
            lastScanAt = now
            staleScanInFlight = true
        }
        scanScope.launch {
            try {
                val healthy = refresh()

                synchronized(this@ScanCoordinator) {
                    lastScanAt = if (healthy) elapsedRealtime() else previousScanAt
                }
            } catch (t: Throwable) {

                synchronized(this@ScanCoordinator) { lastScanAt = previousScanAt }
                throw t
            } finally {

                synchronized(this@ScanCoordinator) { staleScanInFlight = false }
            }
        }
    }

    suspend fun refresh(): Boolean {
        if (scanCount.incrementAndGet() == 1) _scanning.value = true
        var fatalFailure = false
        try {
            scanMutex.withLock {
                withContext(io) {
                    val scanErrors = mutableListOf<String>()
                    var scanClean = true

                    val storeScan = sources.scanMediaStore()
                    if (storeScan != null) {
                        val scans = storeScan.results

                        val knownVolumes = suspendCatching { mediaDao.volumesOf(0) }
                            .onFailure {
                                scanClean = false
                                scanErrors += "MediaStore: volume lookup failed: ${it.message}"
                            }
                            .getOrNull()
                        val legacyFingerprints = if (
                            Build.VERSION.SDK_INT >= 29 && knownVolumes != null &&
                            VolumeKeys.LEGACY_MERGED_VOLUME !in knownVolumes
                        ) {
                            emptyList()
                        } else {
                            suspendCatching {
                                mediaDao.syncFingerprints(0, VolumeKeys.LEGACY_MERGED_VOLUME)
                            }.onFailure {
                                scanClean = false
                                scanErrors += "MediaStore: legacy fingerprints failed: ${it.message}"
                            }.getOrDefault(emptyList())
                        }
                        for ((volume, scan) in scans) {
                            if (scan.errors.isNotEmpty()) scanClean = false
                            scanErrors.addAll(scan.errors)
                            suspendCatching { syncMediaStoreVolume(volume, scan, legacyFingerprints) }
                                .onFailure {
                                    scanClean = false
                                    scanErrors += "$volume: ${it.message}"
                                }
                        }

                        if (!storeScan.enumerated) {
                            scanClean = false
                            scanErrors += "MediaStore: volume enumeration failed"
                        }
                        if (storeScan.enumerated && scans.values.any { it.scannedTypes.isNotEmpty() }) {
                            val live = scans.keys
                            suspendCatching {
                                mediaDao.volumesOf(0).filter { it !in live }.forEach { v ->
                                    mediaDao.markAllMissing(0, v, 0)
                                    mediaDao.markAllMissing(0, v, 1)
                                }
                            }.onFailure {
                                scanClean = false
                                scanErrors += "MediaStore: missing-volume update failed: ${it.message}"
                            }
                        }
                    } else {
                        scanClean = false
                        scanErrors += "MediaStore: scan failed"
                    }

                    val safTrees = storage.safTreesNow()
                    var safFailures = 0
                    val storeFingerprints =
                        if (safTrees.isEmpty()) emptyList()
                        else suspendCatching { mediaDao.mediaStoreFingerprints() }
                            .onFailure {
                                scanClean = false
                                scanErrors += "SAF: fingerprint lookup failed: ${it.message}"
                            }
                            .getOrDefault(emptyList())
                    for (tree in safTrees) {
                        val scanned = sources.scanSafTree(tree)
                        if (scanned.error != null) {
                            scanClean = false
                            safFailures++
                            scanErrors += "SAF: ${scanned.error}"
                            continue
                        }
                        if (scanned.errors.isNotEmpty() || scanned.incomplete) scanClean = false
                        scanErrors.addAll(scanned.errors)

                        if (scanned.rootAccessDenied) {
                            scanClean = false
                            suspendCatching {
                                mediaDao.markAllMissing(1, tree, 0)
                                mediaDao.markAllMissing(1, tree, 1)
                            }.onFailure {
                                scanErrors += "SAF: missing-tree update failed: ${it.message}"
                            }
                            // The tree is gone: no rows to sync — skip the
                            // redundant DB queries of an empty syncSafTree.
                            continue
                        }
                        val rows = scanned.rows

                        val complete = !scanned.incomplete
                        suspendCatching { syncSafTree(tree, rows, complete, storeFingerprints) }
                            .onFailure {
                                scanClean = false
                                scanErrors += "SAF sync: ${it.message}"
                            }
                    }

                    if (dupJob?.isActive != true && sources.dupCandidatesExist()) {
                        dupJob = scanScope.launch(dupIo) {
                            suspendCatching { sources.runDupFinder() }
                                .onFailure { log.warn("ScanCoordinator", "duplicate finder failed", it) }
                        }
                    }

                    if (scanClean) {
                        suspendCatching { videoPrefs.cleanupOrphans() }
                            .onFailure { log.warn("ScanCoordinator", "video prefs cleanup failed", it) }
                        suspendCatching { cleanupStaleMissing(nowMs() - MEDIA_MISSING_GRACE_MS) }
                            .onFailure { log.warn("ScanCoordinator", "missing media cleanup failed", it) }
                    }

                    // Total failure (MediaStore failed and every SAF tree failed or none exist)
                    // must not trigger the 15s/60s backoff in refreshIfStale().
                    fatalFailure = storeScan == null && (safTrees.isEmpty() || safFailures == safTrees.size)
                    _lastScanErrors.value = scanErrors.toList()
                }
            }

            safProbe.run()

            if (!fatalFailure) {
                synchronized(this) { lastScanAt = elapsedRealtime() }
            }
            return !fatalFailure
        } finally {
            if (scanCount.decrementAndGet() == 0) _scanning.value = false
        }
    }

    private companion object {
        const val MEDIA_MISSING_GRACE_MS = 7L * 24 * 60 * 60 * 1000
    }

    private suspend fun cleanupStaleMissing(cutoff: Long) {
        tx.withTransaction {
            mediaDao.staleMissingKeys(cutoff).chunked(500).forEach { chunk ->
                mediaDao.deleteStaleMissingKeysIfStillStale(chunk, cutoff)
            }
        }
    }

    private fun contentKey(folderPath: String, displayName: String, sizeBytes: Long): String =
        "$folderPath|$displayName|$sizeBytes"

    private fun preserveHash(row: app.player.core.database.MediaEntity, prev: SyncFingerprint): app.player.core.database.MediaEntity =
        if (prev.dupKey == row.dupKey) row.copy(contentHash = prev.contentHash ?: row.contentHash)
        else row.copy(contentHash = null)

    private fun fingerprintChanged(row: app.player.core.database.MediaEntity, prev: SyncFingerprint): Boolean =
        prev.dateModifiedSec != row.dateModifiedSec ||
                prev.sizeBytes != row.sizeBytes ||
                prev.displayName != row.displayName ||
                prev.durationMs != row.durationMs ||
                prev.searchKey != row.searchKey ||
                prev.sortKey != row.sortKey ||
                prev.mime != row.mime ||
                prev.artist != row.artist ||
                prev.folderPath != row.folderPath

    private suspend fun syncMediaStoreVolume(
        volume: String,
        scan: VolumeScanResult,
        legacyFingerprints: List<SyncFingerprint>
    ) {
        val rows = scan.rows
        if (rows.isEmpty() && scan.scannedTypes.isEmpty()) return
        val scannedKeys = HashSet<String>(rows.size * 2)
        rows.forEach { scannedKeys.add(it.key) }
        val existing = mediaDao.syncFingerprints(0, volume)

        val existingByKey = HashMap<String, SyncFingerprint>(existing.size * 2)
        existing.forEach { existingByKey[it.key] = it }
        var existingByContent: HashMap<String, SyncFingerprint>? = null

        fun byContent(): HashMap<String, SyncFingerprint> {
            val m = existingByContent ?: HashMap<String, SyncFingerprint>(existing.size * 2).also { built ->
                existing.forEach { fp ->
                    if (fp.key in scannedKeys) return@forEach
                    built[contentKey(fp.folderPath, fp.displayName, fp.sizeBytes)] = fp
                }
                existingByContent = built
            }
            return m
        }

        var legacyByContent: HashMap<String, SyncFingerprint>? = null

        fun legacy(): HashMap<String, SyncFingerprint> {
            if (volume == VolumeKeys.LEGACY_MERGED_VOLUME) {

                return HashMap()
            }
            val m = legacyByContent ?: HashMap<String, SyncFingerprint>(legacyFingerprints.size * 2).also { built ->

                legacyFingerprints.forEach { fp ->
                    built[contentKey(fp.folderPath, fp.displayName, fp.sizeBytes)] = fp
                }
                legacyByContent = built
            }
            return m
        }

        val toWrite = ArrayList<app.player.core.database.MediaEntity>()
        val toMakeAvailable = ArrayList<String>()
        val toDelete = ArrayList<String>()
        val rekeyPairs = ArrayList<Pair<String, String>>()
        val rekeyedFrom = HashSet<String>()
        val claimedContent = HashSet<String>()
        for (row in rows) {
            val prev = existingByKey[row.key]
            when {
                prev == null -> {

                    val contentKey = contentKey(row.folderPath, row.displayName, row.sizeBytes)
                    val legacy = legacy()[contentKey]
                    val byContent = byContent()[contentKey]

                    if (contentKey in claimedContent) {
                        toWrite += row
                    } else {
                        claimedContent += contentKey
                        if (legacy != null && legacy.key != row.key && legacy.key !in scannedKeys) {
                            rekeyedFrom += legacy.key
                            rekeyPairs += legacy.key to row.key
                            toDelete += legacy.key
                        }
                        // else-if: never rekey two different old keys onto the same new key.
                        else if (byContent != null && byContent.key != row.key && byContent.key !in rekeyedFrom) {
                            rekeyedFrom += byContent.key
                            rekeyPairs += byContent.key to row.key
                            toDelete += byContent.key
                        }
                        toWrite += when {
                            legacy != null -> preserveHash(row, legacy)
                            byContent != null -> preserveHash(row, byContent)
                            else -> row
                        }
                    }
                }

                else -> {
                    // MediaStore reports 0 for unindexed files: a probe already filled
                    // the duration, so carry it forward exactly like the SAF path.
                    val effective = carryProbedDuration(row, prev)
                    if (fingerprintChanged(effective, prev)) toWrite += preserveHash(effective, prev)
                    if (!prev.available) toMakeAvailable += row.key
                }

            }
        }

        val missing = existing
            .filter { it.type in scan.scannedTypes && it.key !in scannedKeys }
            .map { it.key }

        if (rekeyPairs.isNotEmpty()) {
            videoPrefs.ensureReady()
        }
        // D-23/D-5 (two-phase): park the whole rekey batch around ONE Room
        // transaction. All pairs commit or roll back together in the coordinator's
        // memory too; a failed transaction can no longer leave half-applied
        // redirects that would send later old-key writes to dead keys.
        val runTx: suspend () -> Unit = {
            tx.withTransaction {

                rekeyPairs.forEach { (oldKey, newKey) -> renamePrefsWithRetry(oldKey, newKey) }
                if (toDelete.isNotEmpty()) {

                    toDelete.chunked(500).forEach { mediaDao.deleteKeys(it) }
                }
                rekeyPairs.forEach { (oldKey, newKey) ->
                    playbackStateDao.rekey(oldKey, newKey)
                }

                toWrite.chunked(500).forEach { mediaDao.upsertAll(it) }
                missing.chunked(500).forEach { mediaDao.markMissingKeys(it) }
                toMakeAvailable.chunked(500).forEach { mediaDao.markAvailable(it) }
            }
        }
        if (rekeyPairs.isNotEmpty() && videoPrefsPersistence != null) {
            videoPrefsPersistence.withMediaKeyRenames(rekeyPairs) { runTx() }
        } else {
            runTx()
        }

        rekeyPairs.forEach { (oldKey, newKey) ->
            suspendCatching { videoPrefs.renameKeyEffects(oldKey, newKey) }
                .onFailure { log.warn("ScanCoordinator", "durable subtitle rename failed after rekey", it) }
        }
    }

    private suspend fun renamePrefsWithRetry(oldKey: String, newKey: String) {
        try {
            videoPrefs.renameKey(oldKey, newKey)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            videoPrefs.renameKey(oldKey, newKey)
        }
    }

    private fun isPrimaryVolumeTree(tree: String): Boolean = try {
        android.provider.DocumentsContract
            .getTreeDocumentId(android.net.Uri.parse(tree))
            .substringBefore(':') == "primary"
    } catch (_: IllegalArgumentException) {
        false
    }

    private suspend fun syncSafTree(
        tree: String,
        rowsIn: List<app.player.core.database.MediaEntity>,
        complete: Boolean,

        storeFingerprints: List<app.player.core.database.ContentFingerprint>
    ) {
        // folder|name|size has no volume identity, so only primary-volume trees may be
        // matched against MediaStore; removable volumes must never lose rows to it.
        val storeMatches = if (isPrimaryVolumeTree(tree)) {
            val primary = VolumeKeys.primaryVolume()
            storeFingerprints.filter {
                it.volume == primary || it.volume == VolumeKeys.LEGACY_MERGED_VOLUME
            }
        } else emptyList()
        val storeKeys = storeMatches.mapTo(HashSet()) {
            contentKey(it.folderPath, it.displayName, it.sizeBytes)
        }
        val storeKeyByContent = HashMap<String, String>()
        run {
            val ambiguous = HashSet<String>()
            for (fp in storeMatches) {
                val ck = contentKey(fp.folderPath, fp.displayName, fp.sizeBytes)
                if (ck in ambiguous) continue
                val prev = storeKeyByContent.putIfAbsent(ck, fp.key)
                if (prev != null && prev != fp.key) {
                    storeKeyByContent.remove(ck)
                    ambiguous += ck
                }
            }
        }
        val existing = mediaDao.syncFingerprints(1, tree)
        val existingByKey = HashMap<String, SyncFingerprint>(existing.size * 2)
        existing.forEach { existingByKey[it.key] = it }

        val rows = ArrayList<app.player.core.database.MediaEntity>(rowsIn.size)
        for (row in rowsIn) {
            if (contentKey(row.folderPath, row.displayName, row.sizeBytes) in storeKeys) continue
            val prev = existingByKey[row.key]
            rows += if (row.durationMs == 0L && prev != null) carryProbedDuration(row, prev) else row
        }

        val scannedKeys = HashSet<String>(rows.size * 2)
        rows.forEach { scannedKeys.add(it.key) }
        val toWrite = ArrayList<app.player.core.database.MediaEntity>()
        val toMakeAvailable = ArrayList<String>()
        for (row in rows) {
            val prev = existingByKey[row.key]
            when {
                prev == null -> toWrite += row
                fingerprintChanged(row, prev) -> toWrite += preserveHash(row, prev)
                !prev.available -> toMakeAvailable += row.key
            }
        }

        val missing = if (complete) {
            existing.filter { it.key !in scannedKeys }.map { it.key }
        } else emptyList()

        val legacyRows = existing
            .filter { contentKey(it.folderPath, it.displayName, it.sizeBytes) in storeKeys }
        val legacyDupes = legacyRows.map { it.key }
        // A SAF row that now matches a MediaStore row is the same logical file.
        // Rekey its state onto the MediaStore key instead of discarding it.
        val legacyRekeyPairs = ArrayList<Pair<String, String>>()
        val rekeyedTargets = HashSet<String>()
        for (row in legacyRows) {
            val target = storeKeyByContent[contentKey(row.folderPath, row.displayName, row.sizeBytes)]
            if (target != null && target != row.key && rekeyedTargets.add(target)) {
                legacyRekeyPairs += row.key to target
            }
        }
        val legacyRekeyedOldKeys = legacyRekeyPairs.mapTo(HashSet()) { it.first }
        val legacyUnpaired = legacyDupes.filter { it !in legacyRekeyedOldKeys }

        if (legacyRekeyPairs.isNotEmpty()) videoPrefs.ensureReady()
        val runTx: suspend () -> Unit = {
            tx.withTransaction {

                legacyRekeyPairs.forEach { (oldKey, newKey) ->
                    renamePrefsWithRetry(oldKey, newKey)
                }
                toWrite.chunked(500).forEach { mediaDao.upsertAll(it) }
                missing.chunked(500).forEach { mediaDao.markMissingKeys(it) }
                toMakeAvailable.chunked(500).forEach { mediaDao.markAvailable(it) }

                if (legacyDupes.isNotEmpty()) {

                    legacyDupes.chunked(500).forEach { mediaDao.deleteKeys(it) }
                    legacyRekeyPairs.forEach { (oldKey, newKey) ->
                        playbackStateDao.rekey(oldKey, newKey)
                    }
                    legacyUnpaired.chunked(500).forEach {
                        playbackStateDao.deleteStatesByKeys(it)
                    }
                }
            }
        }
        if (legacyRekeyPairs.isNotEmpty() && videoPrefsPersistence != null) {
            videoPrefsPersistence.withMediaKeyRenames(legacyRekeyPairs) { runTx() }
        } else {
            runTx()
        }

        legacyRekeyPairs.forEach { (oldKey, newKey) ->
            suspendCatching { videoPrefs.renameKeyEffects(oldKey, newKey) }
                .onFailure { log.warn("ScanCoordinator", "legacy SAF subtitle rename failed", it) }
        }
    }
}

    /**
 * Keeps a probe result when the scanner reports no duration. The stored value is
 * trusted only for an unchanged file: a new size or mtime invalidates it and the
 * row goes back to the zero-duration probe queue.
 */
internal fun carryProbedDuration(
    row: app.player.core.database.MediaEntity,
    prev: SyncFingerprint
): app.player.core.database.MediaEntity {
    val unchanged = prev.sizeBytes == row.sizeBytes && prev.dateModifiedSec == row.dateModifiedSec
    return when {
        !unchanged -> row
        prev.durationMs > 0 -> row.copy(
            durationMs = prev.durationMs,
            dupKey = MediaStoreScanner.dupKey(row.sizeBytes, prev.durationMs)
        )
        prev.durationMs == app.player.core.database.MediaEntity.DURATION_PROBE_FAILED ->
            row.copy(durationMs = prev.durationMs)
        else -> row
    }
}


