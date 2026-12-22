package app.player.feature.video

import app.player.core.android.gates.OnlineSubtitleGate
import app.player.core.android.gates.PlayerMediaSnapshotProvider
import kotlinx.coroutines.CoroutineScope

class OnlineSubtitleFeature(

    private val lastSearchCache: LastSearchCache,

    private val depsFactory: (playerSnapshot: PlayerMediaSnapshotProvider) -> OnlineSubtitleGate
) {

    fun newController(
        videoKey: String,
        videoName: String,
        playerSnapshot: PlayerMediaSnapshotProvider,
        scope: CoroutineScope
    ): OnlineSubtitleController =
        OnlineSubtitleController(
            videoKey = videoKey,
            videoName = videoName,
            deps = depsFactory(playerSnapshot),
            lastSearchCache = lastSearchCache,
            scope = scope
        )
}
