package app.player.feature.video

import android.content.ComponentName
import android.content.Context
import androidx.lifecycle.ViewModelProvider

class VideoPlayerDeps(

    val viewModelFactory: ViewModelProvider.Factory,

    val pip: PipStateHolder,

    val floating: app.player.feature.video.floating.FloatingVideoState,

    val pipReceiverComponent: (Context) -> ComponentName,

    val onlineSubtitleFeature: OnlineSubtitleFeature
)
