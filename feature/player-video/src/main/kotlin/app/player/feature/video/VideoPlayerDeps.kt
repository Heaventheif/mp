package app.player.feature.video

import androidx.lifecycle.ViewModelProvider

class VideoPlayerDeps(

    val viewModelFactory: ViewModelProvider.Factory,

    val videoSession: VideoSessionState,

    val floating: app.player.feature.video.floating.FloatingVideoState,

    val onlineSubtitleFeature: OnlineSubtitleFeature
)
