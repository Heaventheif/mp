package app.player.data.repo

import app.player.core.model.MediaType
import app.player.core.model.SortField

import android.content.Context
import android.net.Uri
import app.player.core.model.FolderCount
import app.player.core.model.LibraryFeedItem
import app.player.core.model.UiMedia
import app.player.core.database.DbTransactionRunner
import app.player.core.database.MediaDao
import app.player.core.database.MediaEntity
import app.player.core.database.PlaybackStateDao
import app.player.core.database.VideoPrefsDao
import app.player.data.source.VolumeKeys
import app.player.domain.MediaFileGateway
import app.player.domain.MediaLibraryRepository
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.suspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File

class LibraryRepo(
    context: Context,
    mediaDao: MediaDao,
    playbackStateDao: PlaybackStateDao,
    videoPrefsDao: VideoPrefsDao,
    tx: DbTransactionRunner,
    videoPrefs: VideoPreferencesRepository,
    videoPrefsPersistence: VideoPrefsPersistence? = null,
    storage: StorageSettingsRepository,
    subtitles: SubtitleSettingsRepository,
    private val scanScope: CoroutineScope,
    private val log: AppLogger = NoopAppLogger,
    onMediaKeyRemoved: (String) -> Unit = {},
    renamer: FileRenamer = MediaFileRenamer(context),
    sources: ScanSources = DefaultScanSources(
        context, mediaDao, tx, storage, log
    )
) : MediaLibraryRepository, MediaFileGateway,
    app.player.core.android.gates.ExternalPlayQueueGate {
    private val queries = QueryRepository(mediaDao, context.contentResolver)
    // One lock serializes scan writes with rename/delete mutations. This prevents
    // a stale scan snapshot from recreating or overwriting a concurrently changed row.
    private val scanMutationMutex = Mutex()
    private val mutations = MutationOperations(
        mediaDao, playbackStateDao, videoPrefsDao, videoPrefs, videoPrefsPersistence, tx, renamer,
        storage, subtitles, context.contentResolver,

        PendingRenameStore(File(context.filesDir, "pending_rename.properties")),
        log,
        coordinationMutex = scanMutationMutex,
        onMediaKeyRemoved = onMediaKeyRemoved
    )
    private val scans = ScanCoordinator(
        mediaDao, playbackStateDao, storage, videoPrefs, videoPrefsPersistence, sources, tx,
        scanScope = scanScope, log = log,
        coordinationMutex = scanMutationMutex
    )

    override val scanning: StateFlow<Boolean> get() = scans.scanning

    override val lastScanErrors: StateFlow<List<String>> get() = scans.lastScanErrors

    override fun foldersFlow(type: MediaType, showCopies: Boolean): Flow<List<FolderCount>> =
        queries.foldersFlow(type.code, showCopies)

    override fun allFilesCountFlow(type: MediaType, showCopies: Boolean): Flow<Int> =
        queries.allFilesCountFlow(type.code, showCopies)

    override fun libraryFlow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String?,
        volume: String?
    ): Flow<List<UiMedia>> =
        queries.libraryFlow(type.code, sort, asc, query, folder, volume)
            .map { l -> l.map { it.toUiMedia() } }

    override fun libraryFeedFlow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String?,
        volume: String?,
        showCopies: Boolean
    ): Flow<List<LibraryFeedItem>> =
        queries.libraryFlow(type.code, sort, asc, query, folder, volume)
            .map { l -> collapseCopies(l, showCopies).map { (e, n) -> LibraryFeedItem(e.toUiMedia(), n) } }

    override suspend fun libraryNow(
        type: MediaType,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String?,
        volume: String?,
        collapseCopies: Boolean
    ): List<UiMedia> {
        val entities = queries.libraryNow(type.code, sort, asc, query, folder, volume)
        // H6: queues built from libraryNow must match the collapsed UI feed.
        val collapsed = if (collapseCopies) collapseCopies(entities, showCopies = false).map { it.first }
        else entities
        return collapsed.map { it.toUiMedia() }
    }

    override suspend fun byKey(key: String): UiMedia? = queries.byKey(key)?.toUiMedia()

    suspend fun entityByKey(key: String): MediaEntity? = queries.byKey(key)

    override suspend fun byKeys(keys: List<String>): List<UiMedia> =
        queries.byKeys(keys).filter { it.available }.map { it.toUiMedia() }

    override suspend fun folderQueue(
        type: MediaType,
        uri: Uri,
        displayName: String
    ): app.player.core.android.gates.FolderQueue? =
        queries.folderQueue(type.code, uri, displayName)
            ?.let { q ->
                app.player.core.android.gates.FolderQueue(
                    q.items.map { it.toUiMedia() }, q.index, q.folder, q.volume
                )
            }

    override fun isPrimaryVolume(volume: String): Boolean =
        VolumeKeys.isLegacyMergedVolume(volume) || volume == VolumeKeys.primaryVolume()

    override suspend fun copyCounts(keys: List<String>): Map<String, Int> =
        queries.copyCounts(keys)

    override suspend fun dupGroup(key: String): List<UiMedia> =
        queries.byKey(key)?.let { e -> queries.dupGroup(e).map { it.toUiMedia() } } ?: emptyList()

    override suspend fun deleteMediaAndPlaybackState(key: String) =
        mutations.deleteMediaAndPlaybackState(key)

    override suspend fun removeManyFromDb(keys: List<String>) = mutations.removeManyFromDb(keys)

    override suspend fun removeSafTree(tree: String) = mutations.removeSafTree(tree)

    suspend fun rename(entity: MediaEntity, newName: String): Result<MediaEntity> =
        mutations.rename(entity, newName)

    suspend fun renameByKey(key: String, newName: String): Result<MediaEntity> =
        queries.byKey(key)?.let { e -> mutations.rename(e, newName) }
            ?: Result.failure(IllegalArgumentException("media row not found: $key"))

    suspend fun resolveDuration(key: String, durationMs: Long) =
        mutations.resolveDuration(key, durationMs)

    fun refreshIfStale(minIntervalMs: Long = 60_000) {
        scanScope.launch {
            suspendCatching { mutations.recoverPendingRename() }
                .onFailure { log.warn("LibraryRepo", "pending rename recovery failed", it) }
            scans.refreshIfStale(minIntervalMs)
        }
    }

    override suspend fun refresh() {
        suspendCatching { mutations.recoverPendingRename() }
            .onFailure { log.warn("LibraryRepo", "pending rename recovery failed", it) }
        scans.refresh()
    }
}

class SameRenameName : Exception()

class InvalidRenameName : Exception()

/** M14: renaming cannot switch the container extension without remuxing. */
class ExtensionChangeRename : Exception()

class RenameFailedException : Exception()

internal fun collapseCopies(
    l: List<MediaEntity>,
    showCopies: Boolean
): List<Pair<MediaEntity, Int>> =
    if (showCopies) l.map { it to 1 }
    else l.groupBy { it.contentHash?.takeIf { h -> h.isNotEmpty() } ?: it.key }
        .map { g -> g.value.first() to g.value.size }

fun MediaEntity.toUiMedia(): UiMedia = UiMedia(
    key = key,
    type = MediaType.fromCode(type),
    uri = uri,
    displayName = displayName,
    artist = artist,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    dateModifiedSec = dateModifiedSec,
    mime = mime,
    volume = volume,
    source = app.player.core.model.MediaSource.fromCode(source),
    folderPath = folderPath
)
