package app.player.data.online

import app.player.core.android.SaveResult
import app.player.core.android.gates.OnlineSubtitleGate
import app.player.core.android.gates.PlayerMediaSnapshotProvider
import app.player.core.model.UiMedia
import app.player.core.model.VideoMetadata
import app.player.domain.MediaLibraryRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.flow.first

class OnlineSubtitleDepsFactory(
    private val videoMetadata: VideoMetadataCollector,
    private val subtitleApi: SubtitleApi,
    private val subtitleSaver: SubtitleSaver,
    private val library: MediaLibraryRepository,
    private val subServer: OnlineSubServerRepository,
    private val subtitleSettings: SubtitleSettingsRepository
) {

    fun create(playerSnapshot: PlayerMediaSnapshotProvider): OnlineSubtitleGate {
        val errors = SubtitleApiException.ErrorMapper
        return object : OnlineSubtitleGate {

            override suspend fun collectMetadata(
                uri: android.net.Uri, fallbackName: String, entity: UiMedia?,
                includeHash: Boolean
            ): VideoMetadata? = videoMetadata.collect(
                uri = uri, fallbackName = fallbackName,
                entity = entity,
                snapshot = playerSnapshot.snapshot(),
                includeHash = includeHash
            )

            override suspend fun searchSubtitles(
                filename: String, query: String,
                meta: VideoMetadata?, refresh: Boolean,
                langs: List<String>
            ) = subtitleApi.search(
                filename = filename, query = query, meta = meta,
                refresh = refresh, langs = langs
            )

            override suspend fun downloadSubtitle(id: String) = subtitleApi.download(id)

            override suspend fun findLibraryEntity(key: String) = library.byKey(key)

            override suspend fun saveSubtitle(
                videoUri: android.net.Uri, videoName: String, entity: UiMedia?,
                format: String, bytes: ByteArray, allowPrompt: Boolean
            ): SaveResult = subtitleSaver.save(
                videoUri, videoName, entity, format, bytes, allowPrompt
            )

            override suspend fun rememberTree(tree: android.net.Uri) =
                subtitleSaver.rememberTree(tree)

            override suspend fun sendFingerprintEnabled(): Boolean =
                subServer.sendSubFingerprint.first()

            override suspend fun preferredSubLanguage(): String =
                subtitleSettings.preferredSubLanguage.first()

            override suspend fun subServerUrl(): String =
                subServer.subServerNow().first

            override fun errorOf(e: Throwable) = errors.errorOf(e)
        }
    }
}
