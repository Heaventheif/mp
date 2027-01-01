package app.player

import android.app.Application
import android.content.Context

class PlayerApp : Application(), app.player.playback.engine.PlaybackServiceHost,
    app.player.feature.video.floating.FloatingVideoHost {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()

        container = AppContainer(this)
    }

    override val playbackServiceDeps get() = container.playbackServiceDeps

    override val floatingState get() = container.floatingState
    override val floatingSubtitleStyle get() = container.floatingSubtitleStyle
    override val floatingBackgroundAudio get() = container.floatingBackgroundAudio
    override val floatingSeekStepSeconds get() = container.floatingSeekStepSeconds
    override fun acquireFloatingConnection() = container.acquireFloatingConnection()
    override fun releaseFloatingConnection() = container.releaseFloatingConnection()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        container.trimThumbMemory(level)
    }
}

fun Context.findContainer(): AppContainer =
    (applicationContext as PlayerApp).container
