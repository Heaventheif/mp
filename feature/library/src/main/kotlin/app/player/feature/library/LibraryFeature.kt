package app.player.feature.library

import app.player.domain.MediaLibraryRepository
import app.player.domain.PlaybackHistoryRepository
import app.player.domain.StorageSettingsRepository
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.core.android.gates.ThumbGate
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope

class LibraryFeature(
    val libraryRepo: MediaLibraryRepository,

    val delete: DeleteMediaUseCase,
    private val playbackStateRepo: PlaybackHistoryRepository,
    private val settings: StorageSettingsRepository,
    private val appScope: CoroutineScope,
    val thumbs: ThumbGate
) {

    fun viewModelFactory(conn: PlayerConnection) = LibraryViewModel.factory(
        libraryRepo, playbackStateRepo, settings, appScope, conn, thumbs
    )
}
