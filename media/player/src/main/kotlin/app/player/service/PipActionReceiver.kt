package app.player.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.player.playback.client.PipActions
import android.content.ComponentName
import androidx.media3.session.SessionToken
import app.player.playback.client.SessionContract
import app.player.playback.client.OneShotSessionCommand

class PipActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            PipActions.ACTION_PIP_TOGGLE -> SessionContract.ACTION_TOGGLE_PLAY_PAUSE
            PipActions.ACTION_PIP_NEXT -> SessionContract.ACTION_SEEK_TO_NEXT
            else -> return
        }
        val pending = goAsync()

        val tokenFactory: (android.content.Context) -> SessionToken = { ctx ->
            SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        }
        val log = (context.applicationContext as? app.player.playback.engine.PlaybackServiceHost)
            ?.playbackServiceDeps?.appLogger
            ?: app.player.core.android.AndroidAppLogger()
        OneShotSessionCommand.send(context, tokenFactory, action, log = log) { pending.finish() }
    }
}
