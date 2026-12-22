package app.player.domain

import app.player.core.model.SubtitleError
import app.player.core.model.VideoPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow

interface VideoPreferencesRepository {

    suspend fun get(mediaKey: String): VideoPrefs

    suspend fun save(mediaKey: String, p: VideoPrefs)

    // Runs any lazy legacy import now, so renameKey stays DB-only inside a Room transaction.
    suspend fun ensureReady() {}

    suspend fun renameKey(oldKey: String, newKey: String)

    suspend fun renameKeyEffects(oldKey: String, newKey: String)

    suspend fun cleanupOrphans()

    val legacyImportFailed: Flow<Boolean>

    fun acknowledgeLegacyImportFailure()
}

interface AutoSubtitleFinder {

    suspend fun findFor(mediaKey: String, displayName: String?): AutoSubtitleMatch?
}

/**
 * D-23 (approved): app-scoped coordinator that is the ONLY full-row writer for
 * `video_prefs` user updates. Producers (video screen autosave, durable external
 * subtitle results) hand their updates to an instance of this interface instead of
 * writing rows themselves, so persistence no longer depends on any screen or
 * ViewModel lifetime (RISK-6).
 */
interface VideoPrefsPersistence {

    /**
     * Offers a debounced full-row snapshot captured from UI state. Returns false
     * when the coordinator is stopped and refuses the write.
     */
    fun offerSnapshot(key: String, prefs: VideoPrefs): Boolean

    /** Newest pending (captured but not yet written) snapshot for [key], or null. */
    fun pendingSnapshotFor(key: String): VideoPrefs?

    /**
     * Durable external-subtitle choice for [key] (or `null` to clear it). Applied to
     * FRESH row state at write time, so unrelated fields are always preserved and a
     * stale snapshot captured earlier can never overwrite it.
     */
    suspend fun applyDurableExtSubUri(key: String, uri: String?)

    /**
     * Media key renamed [oldKey] -> [newKey]: drains pending/in-flight work for
     * [oldKey], remaps it to [newKey], and redirects any late [oldKey] offers.
     * Must complete BEFORE the row rekey is committed to storage.
     */
    suspend fun onMediaKeyRenamed(oldKey: String, newKey: String)

    /**
     * Runs [commit] while the involved keys are guarded for an in-flight rename.
     * The in-memory rename mapping and slot merge are applied ONLY if [commit]
     * succeeds (CommitRename); on failure or cancellation (RollbackRename) no
     * rename mapping is recorded and old-key slots stay separate, so a failed
     * storage transaction can no longer poison the rename map and silently
     * redirect later old-key writes to a key that was never renamed.
     *
     * Throws [kotlinx.coroutines.CancellationException] and does not run [commit]
     * when the coordinator stops before the rename guard is prepared.
     *
     * Deliberately ABSTRACT: there is no default implementation, because the
     * legacy prepare-then-commit behavior (apply the mapping, then run
     * [commit]) violates the rollback guarantee documented above whenever
     * [commit] fails. Every implementation must provide a real two-phase
     * Commit/Rollback (see [VideoPrefsPersistenceCoordinator]) or explicitly
     * document why its context tolerates the weaker guarantee.
     */
    suspend fun <R> withMediaKeyRenames(
        pairs: List<Pair<String, String>>,
        commit: suspend () -> R
    ): R

    /** Drains every pending write; returns when the coordinator queue is idle. */
    suspend fun flushNow()

    /** (key, persisted row) pairs for UI baseline updates. */
    val persisted: SharedFlow<Pair<String, VideoPrefs>>
}

data class AutoSubtitleMatch(
    val uri: String,
    val label: String
)

interface SubtitleErrorMapper {

    fun errorOf(e: Throwable): SubtitleError?
}
