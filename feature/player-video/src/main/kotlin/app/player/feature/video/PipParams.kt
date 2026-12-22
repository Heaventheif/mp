package app.player.feature.video

import app.player.feature.player_video.R

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.util.Rational
import app.player.playback.client.PipActions

object PipParams {

    fun build(
        context: Context,
        pip: PipStateHolder,
        isPlaying: Boolean,
        receiverComponent: ComponentName
    ): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()

        val aspect = PipStateHolder.clampAspect(pip.aspect)
        app.player.core.suspendCatching {
            builder.setAspectRatio(Rational((aspect * 10000).toInt(), 10000))
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {

            builder.setAutoEnterEnabled(false)

            builder.setSeamlessResizeEnabled(true)
        }

        val toggle = RemoteAction(
            Icon.createWithResource(
                context,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            context.getString(if (isPlaying) R.string.pause else R.string.play),
            context.getString(if (isPlaying) R.string.pause else R.string.play),
            pending(context, PipActions.ACTION_PIP_TOGGLE, 1, receiverComponent)
        )
        val next = RemoteAction(
            Icon.createWithResource(context, android.R.drawable.ic_media_next),
            context.getString(R.string.next),
            context.getString(R.string.next),
            pending(context, PipActions.ACTION_PIP_NEXT, 2, receiverComponent)
        )
        builder.setActions(listOf(toggle, next))
        return builder.build()
    }

    private fun pending(
        context: Context,
        action: String,
        code: Int,
        receiverComponent: ComponentName
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            code,
            Intent().apply {
                this.component = receiverComponent
                this.action = action
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
}
