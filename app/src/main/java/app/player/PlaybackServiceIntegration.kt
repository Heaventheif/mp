package app.player

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.SessionToken
import app.player.service.PlaybackService

fun playbackSessionToken(context: Context): SessionToken =
    SessionToken(context, ComponentName(context, PlaybackService::class.java))

fun pipReceiverComponent(context: Context): ComponentName =
    ComponentName(context, app.player.service.PipActionReceiver::class.java)
