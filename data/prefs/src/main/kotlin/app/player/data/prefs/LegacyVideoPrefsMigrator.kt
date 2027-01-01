package app.player.data.prefs

import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.suspendCatching

data class LegacyImportResult(
    val imported: Int = 0,
    val alreadyPresent: Int = 0,
    val malformedKeys: List<String> = emptyList(),
    val failedKeys: List<String> = emptyList(),
    val snapshotFailed: Boolean = false,
    val legacyRemoved: Boolean = false
) {
    val complete: Boolean
        get() = !snapshotFailed && malformedKeys.isEmpty() && failedKeys.isEmpty()
}

class LegacyVideoPrefsMigrator(
    private val dao: app.player.core.database.VideoPrefsDao,
    private val snapshot: suspend () -> Map<String, String>,
    private val removeLegacy: suspend () -> Boolean,
    private val log: AppLogger = NoopAppLogger
) {

    suspend fun importOnce(): LegacyImportResult {
        val entries = try {
            snapshot()
        } catch (e: Exception) {
            log.warn("VideoPrefsMigrator", "legacy snapshot failed; file kept", e)
            return LegacyImportResult(snapshotFailed = true)
        }
        if (entries.isEmpty()) {
            return LegacyImportResult(legacyRemoved = removeLegacyFile())
        }
        var imported = 0
        var present = 0
        val malformed = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((mediaKey, raw) in entries) {
            val prefs = VideoPrefsCodec.decodeStrict(raw)
            if (prefs == null) {
                malformed += mediaKey
                log.warn(
                    "VideoPrefsMigrator",
                    "malformed legacy record kept (not imported): $mediaKey"
                )
                continue
            }
            val row = app.player.core.database.VideoPrefsEntity(
                mediaKey = mediaKey,
                delayUs = prefs.delayUs,
                subBottom = prefs.subBottom,
                rotate = prefs.rotate,
                aspect = prefs.aspect,
                brightness = prefs.brightness,
                subEnabled = prefs.subEnabled,
                subDelayUs = prefs.subDelayUs,
                subSize = prefs.subSize,
                subColor = prefs.subColor,
                extSubUri = prefs.extSubUri,
                subTrack = prefs.subTrack,
                modifiedAt = prefs.modifiedAt
            )
            try {
                if (dao.insertIfAbsent(row) != -1L) imported++ else present++
            } catch (e: kotlinx.coroutines.CancellationException) {
                // A cancelled import is not a failed row; stop here and let the
                // next launch retry instead of reporting every key as failed.
                throw e
            } catch (e: Exception) {
                failed += mediaKey
                log.warn("VideoPrefsMigrator", "legacy insert failed for $mediaKey; file kept", e)
            }
        }
        val result = LegacyImportResult(
            imported = imported,
            alreadyPresent = present,
            malformedKeys = malformed,
            failedKeys = failed
        )
        if (!result.complete) {
            log.warn(
                "VideoPrefsMigrator",
                "legacy import incomplete (${malformed.size} malformed, ${failed.size} failed); file kept"
            )
            return result
        }
        log.debug("VideoPrefsMigrator", "legacy import done: $imported imported, $present already present")
        return result.copy(legacyRemoved = removeLegacyFile())
    }

    private suspend fun removeLegacyFile(): Boolean =
        suspendCatching { removeLegacy() }
            .onFailure { log.warn("VideoPrefsMigrator", "legacy file removal failed", it) }
            .getOrElse { false }
            .also { removed ->
                if (!removed) log.warn("VideoPrefsMigrator", "legacy file still exists; removal not confirmed")
            }
}
