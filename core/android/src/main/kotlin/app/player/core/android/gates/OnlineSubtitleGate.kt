package app.player.core.android.gates

import android.net.Uri
import app.player.core.model.DownloadedSubtitle
import app.player.core.model.PlayerMediaSnapshot
import app.player.core.model.SearchResponse
import app.player.core.model.SubtitleError
import app.player.core.model.UiMedia
import app.player.core.model.VideoMetadata
import app.player.core.android.SaveResult

interface OnlineSubtitleGate {

    suspend fun collectMetadata(
        uri: Uri, fallbackName: String, entity: UiMedia?,
        includeHash: Boolean = true
    ): VideoMetadata?

    suspend fun searchSubtitles(
        filename: String, query: String, meta: VideoMetadata?, refresh: Boolean,
        langs: List<String>
    ): SearchResponse

    suspend fun downloadSubtitle(id: String): DownloadedSubtitle

    suspend fun findLibraryEntity(key: String): UiMedia?

    suspend fun saveSubtitle(
        videoUri: Uri, videoName: String, entity: UiMedia?,
        format: String, bytes: ByteArray, allowPrompt: Boolean
    ): SaveResult

    suspend fun rememberTree(tree: Uri)

    suspend fun sendFingerprintEnabled(): Boolean

    suspend fun preferredSubLanguage(): String

    suspend fun subServerUrl(): String

    fun errorOf(e: Throwable): SubtitleError?
}

fun interface PlayerMediaSnapshotProvider {

    fun snapshot(): PlayerMediaSnapshot?
}
