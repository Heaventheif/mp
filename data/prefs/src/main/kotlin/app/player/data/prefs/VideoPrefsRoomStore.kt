package app.player.data.prefs

import app.player.core.model.VideoPrefs
import app.player.core.suspendCatching
import app.player.core.database.DbTransactionRunner
import app.player.core.database.VideoPrefsDao
import app.player.core.database.VideoPrefsEntity
import app.player.domain.VideoPreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun VideoPrefsEntity.toModel(): VideoPrefs = VideoPrefs(
    delayUs = delayUs,
    subBottom = subBottom,
    rotate = rotate,
    aspect = aspect,
    brightness = brightness,
    subEnabled = subEnabled,
    subDelayUs = subDelayUs,
    subSize = subSize,
    subColor = subColor,
    extSubUri = extSubUri,
    subTrack = subTrack,
    modifiedAt = modifiedAt
)

internal fun VideoPrefs.toEntity(mediaKey: String, nowMs: () -> Long): VideoPrefsEntity =
    VideoPrefsEntity(
        mediaKey = mediaKey,
        delayUs = delayUs,
        subBottom = subBottom,
        rotate = rotate,
        aspect = aspect,
        brightness = brightness,
        subEnabled = subEnabled,
        subDelayUs = subDelayUs,
        subSize = subSize,
        subColor = subColor,
        extSubUri = extSubUri,
        subTrack = subTrack,
        modifiedAt = if (modifiedAt > 0) modifiedAt else nowMs()
    )

class VideoPrefsRoomStore(
    private val dao: VideoPrefsDao,
    private val tx: DbTransactionRunner,
    private val legacyImport: suspend () -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val keyRemoved: (String) -> Unit = {},

    private val keyRenamed: (String, String) -> Boolean = { _, _ -> false },

    private val remapExtSubUri: (String, String, String?) -> String? = { _, _, uri -> uri },

    private val importFailed: (Int, Throwable) -> Unit = { _, _ -> }
) : VideoPreferencesRepository {

    private val importMutex = Mutex()

    enum class LegacyImportStatus { PENDING, DONE, FAILED }

    @Volatile
    private var imported = false
    @Volatile
    private var gaveUp = false
    private var importAttempts = 0

    private val _legacyImportStatus = MutableStateFlow(LegacyImportStatus.PENDING)
    val legacyImportStatus: StateFlow<LegacyImportStatus> = _legacyImportStatus.asStateFlow()

    private val failureNotice = MutableStateFlow(false)
    override val legacyImportFailed: StateFlow<Boolean> = failureNotice.asStateFlow()

    override fun acknowledgeLegacyImportFailure() {
        failureNotice.value = false
    }

    private suspend fun ensureImported() {
        if (imported || gaveUp) return
        importMutex.withLock {
            if (imported || gaveUp) return
            val result = suspendCatching { legacyImport() }
            if (result.isSuccess) {
                imported = true
                _legacyImportStatus.value = LegacyImportStatus.DONE
                failureNotice.value = false
            } else {
                importAttempts++
                result.exceptionOrNull()?.let { importFailed(importAttempts, it) }
                _legacyImportStatus.value = LegacyImportStatus.FAILED
                if (importAttempts >= MAX_IMPORT_ATTEMPTS) {
                    gaveUp = true
                    failureNotice.value = true
                }
            }
        }
    }

    override suspend fun get(mediaKey: String): VideoPrefs {
        ensureImported()
        return dao.byKey(mediaKey)?.toModel() ?: VideoPrefs()
    }

    suspend fun subDelayOverrides(keys: List<String>): Map<String, Long> {
        if (keys.isEmpty()) return emptyMap()
        ensureImported()
        val result = HashMap<String, Long>()
        keys.distinct().chunked(KEY_QUERY_CHUNK).forEach { chunk ->
            dao.byKeys(chunk).forEach { row ->
                row.subDelayUs?.let { result[row.mediaKey] = it }
            }
        }
        return result
    }

    override suspend fun save(mediaKey: String, p: VideoPrefs) {
        ensureImported()
        dao.upsert(p.toEntity(mediaKey, nowMs))
    }

    override suspend fun ensureReady() {
        ensureImported()
    }

    override suspend fun renameKey(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        ensureImported()
        dao.rekey(oldKey, newKey)
    }

    override suspend fun renameKeyEffects(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        val moved = suspendCatching { keyRenamed(oldKey, newKey) }.getOrDefault(false)
        if (!moved) return
        val row = dao.byKey(newKey) ?: return
        val remapped = remapExtSubUri(oldKey, newKey, row.extSubUri)
        if (remapped != null && remapped != row.extSubUri) {

            val expected = row.extSubUri ?: return
            suspendCatching { dao.updateExtSubUriIf(newKey, expected, remapped) }
        }
    }

    override suspend fun cleanupOrphans() {
        ensureImported()
        val cutoff = nowMs() - 60 * 60 * 1000L
        val removed = mutableListOf<String>()

        tx.withTransaction {
            val stale = dao.staleOrphanKeys(cutoff)
            if (stale.isEmpty()) return@withTransaction
            stale.chunked(DELETE_CHUNK).forEach { chunk ->
                dao.deleteKeysIfStillStale(chunk, cutoff)

                val remaining = dao.existingKeys(chunk).toSet()
                removed += chunk.filter { it !in remaining }
            }
        }
        removed.forEach { k -> suspendCatching { keyRemoved(k) } }
    }

    companion object {

        const val MAX_IMPORT_ATTEMPTS = 3

        private const val DELETE_CHUNK = 500
        private const val KEY_QUERY_CHUNK = 500
    }
}
