package app.player

import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import android.content.Context
import app.player.core.database.AppDatabase
import app.player.core.database.RoomTransactionRunner
import app.player.core.log.AppLogger
import app.player.data.actions.AndroidMediaActions
import app.player.data.external.ExternalPlayResolver
import app.player.data.online.OnlineSubtitleDepsFactory
import app.player.data.online.SubtitleApi
import app.player.data.online.SubtitleSaver
import app.player.data.online.VideoMetadataCollector
import app.player.data.prefs.AudioFxStore
import app.player.data.prefs.DiskCacheManager
import app.player.data.prefs.LibraryPrefsStore
import app.player.data.prefs.OnlineSubServerStore
import app.player.data.prefs.PlaybackPrefsStore
import app.player.data.prefs.ShellPrefsStore
import app.player.data.prefs.SubtitlePrefsStore
import app.player.data.prefs.VideoPrefsStoreFactory
import app.player.data.prefs.persistence.RoomVideoPrefsRowStore
import app.player.data.prefs.persistence.VideoPrefsPersistenceCoordinator
import app.player.data.repo.AndroidAutoSubtitleFinder
import app.player.data.repo.DeferredScanScheduler
import app.player.data.repo.LibraryRepo
import app.player.data.repo.PlaybackStateRepo
import app.player.data.source.DurableSubtitleStore
import app.player.data.source.SubtitleFinder
import app.player.data.source.SubtitleGrantJanitor
import app.player.data.source.SubtitleImporter
import app.player.data.source.ThumbLoader
import app.player.domain.AutoSubtitleFinder
import app.player.core.suspendCatching
import app.player.playback.engine.transcode.TranscodeRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

internal class DataGraph(
    internal val appContext: Context,
    internal val appLogger: AppLogger,
    internal val appScope: CoroutineScope,
    ioWriteScope: CoroutineScope,
    scanScope: CoroutineScope
) {

    internal val database: AppDatabase by lazy { AppDatabase.get(appContext) }

    internal val shellPrefs by lazy { ShellPrefsStore(appContext) }
    internal val libraryPrefs by lazy { LibraryPrefsStore(appContext) }
    internal val playbackPrefs by lazy { PlaybackPrefsStore(appContext) }
    internal val subtitlePrefs by lazy { SubtitlePrefsStore(appContext) }
    // U4: cache usage/clear for the Settings screen. The lambdas keep this
    // module-boundary clean: DiskCacheManager (in :data:prefs) must not depend
    // on :media:player for transcode protection or the thumb cache hook.
    internal val cacheManager by lazy {
        DiskCacheManager(
            appContext,
            isFileProtected = { f -> transcodeRepository.isProtectedOutput(f) },
            onThumbCacheCleared = { thumbLoader.invalidateDiskStats() }
        )
    }
    internal val subServerStore by lazy { OnlineSubServerStore(appContext, appLogger) }
    internal val audioFxStore by lazy { AudioFxStore(appContext, ioWriteScope) }

    internal val durableSubs by lazy {
        DurableSubtitleStore(
            cacheDir = appContext.cacheDir,
            durableDir = File(appContext.filesDir, "video_subs"),
            openBytes = { uriString ->
                suspendCatching {
                    appContext.contentResolver
                        .openInputStream(android.net.Uri.parse(uriString))
                        ?.use { SubtitleImporter.readBoundedOrNull(it) }
                }.getOrNull()
            },
            resolveDisplayName = { uriString ->
                suspendCatching {
                    SubtitleImporter.displayName(
                        appContext, android.net.Uri.parse(uriString)
                    )
                }.getOrNull()
            },
            log = appLogger
        )
    }

    internal val videoPrefs by lazy {
        VideoPrefsStoreFactory(appContext, appLogger).create(
            dao = database.videoPrefsDao(),
            tx = RoomTransactionRunner(database),
            keyRemoved = durableSubs::onKeyRemoved,
            keyRenamed = durableSubs::onKeyRenamed,

            remapExtSubUri = { oldKey, newKey, uri ->
                app.player.data.source.DurableSubtitleStore.remappedExtSubUri(oldKey, newKey, uri)
            }
        )
    }

    // D-23 (approved): app-scoped coordinator, the ONLY full-row writer for video_prefs
    // user updates; owned by appScope so it outlives every screen/ViewModel (RISK-6).
    internal val videoPrefsCoordinator by lazy {
        VideoPrefsPersistenceCoordinator(
            scope = appScope,
            store = RoomVideoPrefsRowStore(videoPrefs),
            log = appLogger
        )
    }

    /** Older versions saved the video default speed on songs; clear it once. */
    internal fun resetLeakedAudioSpeeds() {
        appScope.launch(Dispatchers.IO) {
            app.player.core.suspendCatching {
                playbackPrefs.resetAudioSpeedsOnce { database.playbackStateDao().resetAudioSpeeds() }
            }
        }
    }

    internal val playbackStateRepo by lazy {
        PlaybackStateRepo(database.playbackStateDao(), database.mediaDao())
    }
    internal val libraryRepo by lazy {
        LibraryRepo(
            appContext, database.mediaDao(), database.playbackStateDao(),
            database.videoPrefsDao(),
            RoomTransactionRunner(database),
            videoPrefs, videoPrefsCoordinator, libraryPrefs, subtitlePrefs,
            scanScope, appLogger,
            onMediaKeyRemoved = durableSubs::onKeyRemoved
        )
    }

    internal val deferredScanScheduler by lazy {
        DeferredScanScheduler(
            appScope,
            refreshIfStale = { minIntervalMs -> libraryRepo.refreshIfStale(minIntervalMs) },

            idleMaintenance = {
                suspendCatching {
                    SubtitleGrantJanitor.prune(
                        appContext,
                        libraryPrefs.safTreesNow(),
                        subtitlePrefs.subTreesNow()
                    )
                }
                suspendCatching { subtitleSaver.cleanCache() }
            }
        )
    }

    internal val mediaActions by lazy { AndroidMediaActions(appContext, libraryRepo) }

    internal val thumbLoader by lazy { ThumbLoader(appContext) }
    internal val subtitleFinder by lazy {
        SubtitleFinder(appContext) {
            subtitlePrefs.preferredSubLanguage.first()
        }
    }
    internal val subtitleApi by lazy { SubtitleApi(subServerStore) }

    internal val autoSubtitleFinder: AutoSubtitleFinder by lazy {
        AndroidAutoSubtitleFinder(libraryRepo, subtitleFinder)
    }

    internal val videoMetadata by lazy { VideoMetadataCollector(appContext) }
    internal val subtitleSaver by lazy {
        SubtitleSaver(appContext, subtitlePrefs, libraryPrefs, appLogger)
    }

    internal val externalPlayResolver: ExternalPlayResolver by lazy { ExternalPlayResolver(appContext) }

    internal val onlineSubtitleDepsFactory by lazy {
        OnlineSubtitleDepsFactory(
            videoMetadata = videoMetadata,
            subtitleApi = subtitleApi,
            subtitleSaver = subtitleSaver,
            library = libraryRepo,
            subServer = subServerStore,
            subtitleSettings = subtitlePrefs
        )
    }

    internal val transcodeRepository by lazy {
        TranscodeRepository(appScope, appLogger) { appContext.cacheDir }
    }

    internal suspend fun initialVideoDelays(keys: List<String>): Map<String, Long> {
        if (keys.isEmpty()) return emptyMap()
        val distinct = keys.distinct()
        val overrides = suspendCatching { videoPrefs.subDelayOverrides(distinct) }.getOrElse { e ->
            appLogger.warn("DataGraph", "video subtitle delay lookup failed", e)
            emptyMap()
        }
        val global = suspendCatching { subtitlePrefs.globalSubDelayUs.first() }.getOrElse { e ->
            appLogger.warn("DataGraph", "global subtitle delay lookup failed", e)
            0L
        }
        return distinct.associateWith { overrides[it] ?: global }
    }
}
