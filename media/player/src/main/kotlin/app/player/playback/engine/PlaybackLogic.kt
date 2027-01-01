package app.player.playback.engine

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import kotlin.math.abs

fun computeSavedPosition(positionMs: Long, durationMs: Long): Long? = when {
    durationMs > 0 && positionMs >= durationMs * 95 / 100 -> 0L
    positionMs < 5_000 -> null
    else -> positionMs
}

// M19: audio keeps variable speed too; only the pitch stays 1x for video
// (the pitch processor only handles audio sessions).
fun paramsFor(isVideo: Boolean, speed: Float, audioPitch: Float): PlaybackParameters =
    PlaybackParameters(speed, if (isVideo) 1f else audioPitch)

fun transitionPlaybackParameters(
    isVideo: Boolean,
    currentSpeed: Float,
    currentPitch: Float,
    storedPitch: Float
): PlaybackParameters? {
    val target = paramsFor(isVideo, currentSpeed, storedPitch)
    if (abs(currentSpeed - target.speed) <= 0.001f && abs(currentPitch - target.pitch) <= 0.001f) return null
    return target
}

// ENDED is settled too: a reload in the last seconds of an item must not keep the
// resume tracker in its reloading state until the 5 s timeout.
fun isReloadSettled(playbackState: Int): Boolean =
    playbackState == Player.STATE_READY || playbackState == Player.STATE_IDLE ||
        playbackState == Player.STATE_ENDED

/**
 * The voiceFallback state reported to clients by AudioFx.equalizerInfo().
 * The pitch processor only learns its fallback reason at onConfigure; without
 * the native library the Sonic fallback is certain and must be reported
 * immediately, including before the first configure.
 */
fun resolvedVoiceFallback(processorFallback: String?, nativeAvailable: Boolean): String? =
    processorFallback ?: if (!nativeAvailable) "native" else null

/**
 * Speed applied on a media item transition: an explicit per-item request wins,
 * then a speed declared on the item itself, otherwise the active queue speed is
 * retained (saved per-item speeds are restored only when a new queue is started
 * through playItems/playSingle - established product behavior).
 */
fun resolveItemTransitionSpeed(
    requestedForItem: Float?,
    declaredSpeed: Float?,
    currentSpeed: Float,
    minSpeed: Float = 0.25f,
    maxSpeed: Float = 3f
): Float = requestedForItem
    ?: declaredSpeed?.takeIf { it in minSpeed..maxSpeed }
    ?: currentSpeed
