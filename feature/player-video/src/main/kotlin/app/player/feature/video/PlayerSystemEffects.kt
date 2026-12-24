package app.player.feature.video

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalView
import app.player.playback.client.PlayerConnection
import app.player.core.suspendCatching
import kotlinx.coroutines.delay

@Composable
internal fun ImmersiveSystemBarsEffect(
    bridge: VideoSystemBridge,
    controlsVisible: Boolean,
    anySheetOpen: Boolean,
    isPlaying: Boolean,
    anySheetOpenState: State<Boolean>,
    lockedState: State<Boolean>,
    onControlsVisibility: (Boolean) -> Unit
) {
    val view = LocalView.current
    DisposableEffect(bridge) {
        bridge.enterImmersiveMode(view)

        val insetsHost = view.parent as? View
        if (insetsHost != null) {
            bridge.observeSystemBarsVisibility(insetsHost) { barsVisible ->
                if (barsVisible) onControlsVisibility(true)
                else if (!anySheetOpenState.value && !lockedState.value) onControlsVisibility(false)
            }
        }
        onDispose {
            if (insetsHost != null) bridge.removeSystemBarsObserver(insetsHost)
            if (!bridge.isChangingConfigurations) {
                bridge.exitImmersiveMode(view)
            }
        }
    }

    LaunchedEffect(bridge, controlsVisible, anySheetOpen, isPlaying) {
        if (controlsVisible) return@LaunchedEffect
        bridge.hideSystemBars(view)
    }
}

@Composable
internal fun KeepScreenOnEffect(view: View, isPlaying: Boolean) {
    DisposableEffect(isPlaying) {
        view.keepScreenOn = isPlaying
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
internal fun ScreenOffPauseEffect(
    context: Context,
    conn: PlayerConnection,
    videoBackgroundAudio: Boolean?
) {

    val backgroundAudioNow by rememberUpdatedState(videoBackgroundAudio)
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {

            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {

                    val isVideo = conn.mediaType.value == 1
                    if (shouldPauseOnScreenOff(isVideo, backgroundAudioNow)) {
                        conn.pause()
                    }
                }
            }
        }
        suspendCatching {
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose { suspendCatching { context.unregisterReceiver(receiver) } }
    }
}

@Composable
internal fun OrientationEffect(bridge: VideoSystemBridge, rotateMode: Int) {
    LaunchedEffect(bridge, rotateMode) {
        bridge.setOrientation(rotateMode)
    }

    DisposableEffect(bridge) {
        onDispose {
            // Do not force orientation/brightness during a rotation-driven recreation:
            // the recreated VideoPlayerScreen re-applies FULL_SENSOR immediately.
            if (!bridge.isChangingConfigurations) {
                bridge.restoreOrientationAfterVideo()
            }
        }
    }
}

internal fun orientationAfterVideo(smallestScreenWidthDp: Int): Int =
    if (smallestScreenWidthDp < 600) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

@Composable
internal fun BrightnessEffect(bridge: VideoSystemBridge, brightnessState: State<Float>) {
    LaunchedEffect(bridge) {
        var lastApply = 0L
        snapshotFlow { brightnessState.value }.collect { value ->
            val now = System.nanoTime() / 1_000_000
            val wait = 50L - (now - lastApply)
            if (wait > 0) delay(wait)
            bridge.applyWindowBrightness(value)
            lastApply = System.nanoTime() / 1_000_000
        }
    }
    DisposableEffect(bridge) {
        onDispose {
            if (!bridge.isChangingConfigurations) {
                bridge.resetWindowBrightness()
            }
        }
    }
}

@Composable
internal fun PipEffects(
    bridge: VideoSystemBridge,
    context: Context,
    aspectMode: Int,
    videoSize: app.player.playback.client.PlayerVideoSize?,
    isPlaying: Boolean,
    pip: PipStateHolder,
    receiverComponent: android.content.ComponentName
) {

    DisposableEffect(Unit) {
        pip.videoActive = true
        onDispose { pip.videoActive = false }
    }

    val videoRatio: Float? = videoSize?.aspectRatio
    val pipAspect = if (aspectMode == 3) 4f / 3f else (videoRatio ?: (16f / 9f))
    LaunchedEffect(pipAspect, isPlaying) {
        pip.aspect = pipAspect
        if (bridge.pipSupported) {
            suspendCatching { bridge.applyPipParams(PipParams.build(context, pip, isPlaying, receiverComponent)) }
        }
    }

    LaunchedEffect(bridge, isPlaying) {
        if (bridge.isInPipMode()) {
            suspendCatching { bridge.applyPipParams(PipParams.build(context, pip, isPlaying, receiverComponent)) }
        }
    }
}

internal fun enterPipMode(
    bridge: VideoSystemBridge,
    context: Context,
    pip: PipStateHolder,
    isPlaying: Boolean,
    receiverComponent: android.content.ComponentName
) {
    suspendCatching {
        bridge.enterPip(PipParams.build(context, pip, isPlaying, receiverComponent))
    }
}
