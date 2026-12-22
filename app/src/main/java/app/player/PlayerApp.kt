package app.player

import android.app.Application
import android.content.Context

class PlayerApp : Application(), app.player.playback.engine.PlaybackServiceHost {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()

        container = AppContainer(this)
    }

    override val playbackServiceDeps get() = container.playbackServiceDeps

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        container.trimThumbMemory(level)
    }
}

fun Context.findContainer(): AppContainer =
    (applicationContext as PlayerApp).container
