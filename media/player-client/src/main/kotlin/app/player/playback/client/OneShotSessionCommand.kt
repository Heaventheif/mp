package app.player.playback.client

import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import app.player.core.log.AppLogger
import app.player.playback.client.DirectExecutor
import app.player.core.suspendCatching

object OneShotSessionCommand {

    private const val TAG = "OneShotSessionCmd"

    fun send(
        context: Context,

        tokenFactory: (Context) -> SessionToken,
        action: String,
        extras: Bundle = Bundle.EMPTY,
        log: AppLogger = app.player.core.log.NoopAppLogger,
        onDone: () -> Unit = {}
    ) {
        val appContext = context.applicationContext
        val token = tokenFactory(appContext)
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            val controller = try {
                future.get()
            } catch (t: Throwable) {
                log.warn(TAG, "controller build failed for $action", t)
                onDone()
                return@addListener
            }
            val sent = suspendCatching {
                controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), extras)
            }.getOrNull()
            if (sent == null) {
                suspendCatching { controller.release() }
                onDone()
            } else {
                sent.addListener({
                    suspendCatching { controller.release() }
                    onDone()
                }, DirectExecutor)
            }
        }, DirectExecutor)
    }
}
