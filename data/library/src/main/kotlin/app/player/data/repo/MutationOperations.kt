package app.player.data.repo
import app.player.core.database.DbTransactionRunner

import androidx.core.net.toUri

import app.player.core.suspendCatching
import android.content.ContentResolver
import android.content.Intent
import app.player.core.database.MediaDao
import app.player.core.database.MediaEntity
import app.player.core.database.PlaybackStateDao
import app.player.core.database.VideoPrefsDao
import app.player.core.model.Normalize
import app.player.core.log.AppLogger
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val SQL_CHUNK = 500

class MutationOperations(
    private val mediaDao: MediaDao,
    private val playbackStateDao: PlaybackStateDao,
    private val videoPrefsDao: VideoPrefsDao,

    private val videoPrefs: VideoPreferencesRepository,

    // D-23: when present, pending video_prefs writes are remapped before any rekey
    // so a debounced snapshot can never resurrect a row under a dead key (D-5).
    private val videoPrefsPersistence: VideoPrefsPersistence? = null,

    private val tx: DbTransactionRunner,
    private val renamer: FileRenamer,

    private val storage: StorageSettingsRepository,
    private val subtitles: SubtitleSettingsRepository,
    private val contentResolver: ContentResolver,

    private val pendingRenames: PendingRenameStore = PendingRenameStore(null),

    private val log: AppLogger = app.player.core.log.NoopAppLogger,
    private val coordinationMutex: Mutex = Mutex(),

    // Durable subtitle files are keyed by media key; remove them after the DB
    // commit that deletes the owning media rows.
    private val onMediaKeyRemoved: (String) -> Unit = {}
) {

    /**
     * Delete the media row and every key-owned state row in one transaction.
     * Keeping playback_state and video_prefs cleanup in this transaction avoids
     * orphaned playback history or delayed per-video settings cleanup.
     */
    suspend fun deleteMediaAndPlaybackState(key: String) = coordinationMutex.withLock {
        tx.withTransaction {
            playbackStateDao.deleteByKey(key)
            videoPrefsDao.deleteKeys(listOf(key))
            mediaDao.delete(key)
        }
        notifyKeysRemoved(listOf(key))
    }

    /**
     * Fix 2 (review), bulk form: rows, their playback states and their
     * video_prefs rows go in ONE transaction.
     */
    suspend fun removeManyFromDb(keys: List<String>) {
        if (keys.isEmpty()) return
        val distinctKeys = keys.distinct()
        coordinationMutex.withLock {
            tx.withTransaction {
                distinctKeys.chunked(SQL_CHUNK).forEach { playbackStateDao.deleteStatesByKeys(it) }
                distinctKeys.chunked(SQL_CHUNK).forEach { videoPrefsDao.deleteKeys(it) }
                distinctKeys.chunked(SQL_CHUNK).forEach { mediaDao.deleteKeys(it) }
            }
            notifyKeysRemoved(distinctKeys)
        }
    }

    /**
     * Fix 1 (review): removing a SAF tree deleted only `media` rows and left
     * every playback_state (and video_prefs) row behind as an orphan, because
     * no FK cascade exists. Keys are collected BEFORE the rows are gone, then
     * states, prefs, and rows are deleted atomically in one transaction.
     */
    suspend fun removeSafTree(tree: String) = coordinationMutex.withLock {
        val keys = tx.withTransaction {
            val keys = mediaDao.keysOfTree(tree)
            keys.chunked(SQL_CHUNK).forEach { playbackStateDao.deleteStatesByKeys(it) }
            keys.chunked(SQL_CHUNK).forEach { videoPrefsDao.deleteKeys(it) }
            mediaDao.deleteTree(tree)
            keys
        }
        notifyKeysRemoved(keys)

        // Commit-first: forget the tree in DataStore only after Room succeeded.
        // If this step throws, retrying removeSafTree(tree) is safe and idempotent.
        suspendCatching { storage.removeSafTree(tree) }
            .onFailure {
                log.warn("MutationOps", "tree removed from DB but failed to remove from storage prefs: $tree", it)
                throw it
            }

        if (tree !in subtitles.subTreesNow()) {
            suspendCatching {
                contentResolver.releasePersistableUriPermission(
                    tree.toUri(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.onFailure {
                log.warn("MutationOps", "failed to release persistable URI permission for $tree", it)
            }
        }
    }

    suspend fun rename(entity: MediaEntity, newName: String): Result<MediaEntity> {
        if (!renamer.isValidName(newName)) {
            return Result.failure(InvalidRenameName())
        }
        val finalName = renamer.buildNewName(entity.displayName, newName.trim())
        if (finalName == entity.displayName) {
            return Result.failure(SameRenameName())
        }
        if (!renamer.isValidName(finalName)) {
            return Result.failure(InvalidRenameName())
        }
        // Reject audio <-> video extension changes: type/mime would no longer match the row.
        val newType = app.player.core.model.MediaFormats.classify(finalName)?.first
        if (newType != null && newType != entity.type) {
            return Result.failure(InvalidRenameName())
        }
        // M14: a same-type container swap (.mp4 -> .mkv) without remuxing breaks
        // container/MIME expectations in MediaStore and external apps.
        val oldExt = entity.displayName.substringAfterLast('.', "").lowercase()
        val newExt = finalName.substringAfterLast('.', "").lowercase()
        val oldExtIsMedia = oldExt.isNotEmpty() &&
                app.player.core.model.MediaFormats.classify("x.$oldExt") != null
        if (oldExtIsMedia && newExt != oldExt) {
            return Result.failure(ExtensionChangeRename())
        }
        return coordinationMutex.withLock {

            recoverLocked("rename")
            renameInner(entity, finalName)
        }
    }

    suspend fun recoverPendingRename() {
        coordinationMutex.withLock { recoverLocked("refresh") }
    }

    private suspend fun renameInner(entity: MediaEntity, finalName: String): Result<MediaEntity> =
        withContext(Dispatchers.IO) {
            pendingRenames.write(oldKey = entity.key, newKey = null, finalName = finalName)

            val renamed = try {
                renamer.renameWithName(entity.uri, finalName)
            } catch (e: SecurityException) {
                // Nothing was renamed (consent needed): a leftover journal could
                // later adopt an unrelated file with the same name.
                pendingRenames.clear()
                throw e
            }
            if (renamed == null) {

                pendingRenames.clear()
                return@withContext Result.failure<MediaEntity>(RenameFailedException())
            }
            val newUri = renamed.first
            // Provider-disambiguated names must match the database row.
            val actualName = renamed.second
            pendingRenames.write(oldKey = entity.key, newKey = newUri, finalName = actualName)

            val updated = entity.copy(
                key = newUri,
                uri = newUri,
                displayName = actualName,
                sortKey = Normalize.naturalKey(actualName),
                searchKey = Normalize.searchKey(actualName)
            )
            try {
                videoPrefs.ensureReady()
                // D-23/D-5 (two-phase): park the coordinator keys around the Room
                // rekey. The in-memory rename mapping is applied ONLY if the
                // transaction commits; on failure no old-key write is misdirected
                // under the never-renamed new key.
                val runTx: suspend () -> Unit = {
                    tx.withTransaction {
                        mediaDao.delete(entity.key)
                        mediaDao.upsert(updated)

                        playbackStateDao.rekey(entity.key, updated.key)

                        videoPrefs.renameKey(entity.key, updated.key)
                    }
                }
                if (videoPrefsPersistence != null) {
                    videoPrefsPersistence.withMediaKeyRenames(listOf(entity.key to updated.key)) { runTx() }
                } else {
                    runTx()
                }
            } catch (e: Exception) {
                withContext(NonCancellable) {

                    val rolledBack = suspendCatching { renamer.rename(newUri, entity.displayName) }
                        .onFailure { log.warn("MutationOps", "rename rollback failed", it) }
                        .getOrNull() != null
                    if (rolledBack) {

                        pendingRenames.clear()
                    }

                }
                if (e is CancellationException) throw e
                return@withContext Result.failure<MediaEntity>(e)
            }

            val effects = suspendCatching { videoPrefs.renameKeyEffects(entity.key, updated.key) }
            if (effects.isFailure) {
                // Keep the journal so the next recovery (newKey path) retries the
                // durable effect instead of losing it.
                log.warn("MutationOps", "durable subtitle rename failed (recoverable)", effects.exceptionOrNull())
            } else {
                pendingRenames.clear()
            }
            Result.success(updated)
        }

    private suspend fun recoverLocked(reason: String) = withContext(Dispatchers.IO) {
        // Journal read and the durable subtitle renames below are disk work.
        val rec = pendingRenames.read() ?: return@withContext

        // DB errors must not be swallowed into `null`: a transient failure would be
        // misread as "row deleted" and the journal would be dropped. On a lookup
        // failure, keep the journal and retry on the next recovery.
        val oldRowResult = suspendCatching { mediaDao.byKey(rec.oldKey) }
        if (oldRowResult.isFailure) {
            log.warn("MutationOps", "recovery: old row lookup failed; will retry", oldRowResult.exceptionOrNull())
            return@withContext
        }
        val oldRow = oldRowResult.getOrNull()
        val newRowResult = rec.newKey?.let { key -> suspendCatching { mediaDao.byKey(key) } }
        if (newRowResult != null && newRowResult.isFailure) {
            log.warn("MutationOps", "recovery: new row lookup failed; will retry", newRowResult.exceptionOrNull())
            return@withContext
        }
        val newRow = newRowResult?.getOrNull()
        when {
            oldRow != null -> {

                // newKey == null: the file rename was attempted but never confirmed
                // (crash window). Never re-run the file rename silently; instead:
                //  - if a scan already produced a row for the renamed file in the same
                //    folder, finish the rekey against it now (D-1 fix; previously the
                //    record was dropped and playback position / video prefs / subtitle
                //    binding were lost forever);
                //  - if the old row is already missing, a scan ran after the crash and
                //    found no renamed file in the folder (deleted or moved away): drop;
                //  - otherwise keep the record and retry after the next scan/recovery.
                val newUri = rec.newKey
                if (newUri == null) {
                    val candidateResult = suspendCatching {
                        mediaDao.byFolderAndDisplayName(
                            oldRow.folderPath, rec.finalName,
                            oldRow.source, oldRow.volume, oldRow.type
                        )
                    }
                    if (candidateResult.isFailure) {
                        // Candidate lookup failed: never interpret this as "no
                        // renamed file"; keep the journal and retry later.
                        log.warn("MutationOps", "recovery: candidate lookup failed; will retry", candidateResult.exceptionOrNull())
                        return@withContext
                    }
                    val candidate = candidateResult.getOrNull()
                    // A rename cannot change the size: a same-name row of another
                    // size is a different file, never the renamed one.
                    if (candidate != null && candidate.key != rec.oldKey &&
                        candidate.sizeBytes == oldRow.sizeBytes
                    ) {
                        // completeRekey is the ONLY owner of journal clearing on this
                        // path: if the rekey transaction fails, it returns false and
                        // the record survives for the next recovery.
                        completeRekey(oldRow, candidate.key, rec.finalName)
                    } else if (candidate != null) {
                        // In-place rename (MediaStore API 29+ keeps the same key): the
                        // row already carries the final name, so nothing is left to
                        // rekey and the journal must not stay stuck forever.
                        pendingRenames.clear()
                    } else if (!oldRow.available) {
                        pendingRenames.clear()
                    }
                    return@withContext
                }
                completeRekey(oldRow, newUri, rec.finalName)
            }
            newRow != null -> {

                suspendCatching { videoPrefs.renameKeyEffects(rec.oldKey, rec.newKey) }
                    .onFailure { log.warn("MutationOps", "recovered rename effects failed", it) }
                pendingRenames.clear()
            }
            else -> {

                pendingRenames.clear()
            }
        }
    }

    /**
     * Finishes a crashed rename against [newUri]. Returns true when the rekey
     * committed (or its recoverable subtitle effects merely warned) and the journal
     * was cleared; false when the transaction failed and the journal was kept for
     * the next recovery. This function is the ONLY journal clearer on recovery
     * paths, so a failed rekey can no longer be followed by a record wipe.
     */
    private suspend fun completeRekey(
        oldRow: MediaEntity,
        newUri: String,
        finalName: String
    ): Boolean {
        val updated = oldRow.copy(
            key = newUri,
            uri = newUri,
            displayName = finalName,
            sortKey = Normalize.naturalKey(finalName),
            searchKey = Normalize.searchKey(finalName),
            // A completed rename targets a file that scan has seen as live.
            available = true,
            missingAt = 0L
        )
        try {
            videoPrefs.ensureReady()
            // D-23/D-5 (two-phase): same parking as renameInner — the remap applies
            // only if the rekey transaction commits.
            val runTx: suspend () -> Unit = {
                tx.withTransaction {
                    mediaDao.delete(oldRow.key)
                    mediaDao.upsert(updated)
                    playbackStateDao.rekey(oldRow.key, updated.key)
                    videoPrefs.renameKey(oldRow.key, updated.key)
                }
            }
            if (videoPrefsPersistence != null) {
                videoPrefsPersistence.withMediaKeyRenames(listOf(oldRow.key to updated.key)) { runTx() }
            } else {
                runTx()
            }
            suspendCatching { videoPrefs.renameKeyEffects(oldRow.key, updated.key) }
                .onFailure { log.warn("MutationOps", "recovered rename: subtitle effects failed", it) }
            pendingRenames.clear()
            return true
        } catch (e: Exception) {
            if (e is CancellationException) throw e

            // Keep the journal; a later recovery retries the completion.
            log.warn("MutationOps", "recovered rename completion failed; will retry", e)
            return false
        }
    }

    suspend fun resolveDuration(key: String, durationMs: Long) {
        if (durationMs <= 0) return
        val entity = mediaDao.byKey(key) ?: return
        if (entity.durationMs > 0) return
        mediaDao.updateDurationIfUnknown(
            key, durationMs,
            app.player.data.source.MediaStoreScanner.dupKey(entity.sizeBytes, durationMs)
        )
    }

    private fun notifyKeysRemoved(keys: Iterable<String>) {
        for (key in keys) {
            suspendCatching { onMediaKeyRemoved(key) }
                .onFailure { log.warn("MutationOps", "durable subtitle cleanup failed for $key", it) }
        }
    }
}
