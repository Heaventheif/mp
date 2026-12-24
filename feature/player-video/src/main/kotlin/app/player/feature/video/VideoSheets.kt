package app.player.feature.video

import app.player.core.model.SubtitleStyle
import app.player.ui.common.SubtitleStyleSheet

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.player.feature.player_video.R
import app.player.playback.client.PlayerConnection
import app.player.ui.common.SpeedSheet

class VideoSheetsState {
    var subs by mutableStateOf(false)
    var audio by mutableStateOf(false)
    var online by mutableStateOf(false)
    var delay by mutableStateOf(false)
    var style by mutableStateOf(false)
    var speed by mutableStateOf(false)
    var aspect by mutableStateOf(false)
    var rotate by mutableStateOf(false)
    var info by mutableStateOf(false)

    companion object {

        val Saver: androidx.compose.runtime.saveable.Saver<VideoSheetsState, BooleanArray> =
            androidx.compose.runtime.saveable.Saver(
                save = { s ->
                    booleanArrayOf(
                        s.subs, s.audio, s.online, s.delay, s.style,
                        s.speed, s.aspect, s.rotate, s.info
                    )
                },
                restore = { a ->
                    VideoSheetsState().apply {
                        subs = a[0]; audio = a[1]; online = a[2]; delay = a[3]; style = a[4]
                        speed = a[5]; aspect = a[6]; rotate = a[7]; info = a[8]
                    }
                }
            )
    }
}

@Composable
internal fun rememberVideoSheetsState(): VideoSheetsState =
    rememberSaveable(saver = VideoSheetsState.Saver) { VideoSheetsState() }

@Composable
internal fun VideoSheetsHost(
    state: VideoSheetsState,
    conn: PlayerConnection,
    title: String?,
    speed: Float,
    durationMs: Long,
    subtitleStyle: SubtitleStyle,
    delayUs: Long,
    aspectMode: Int,
    rotateMode: Int,
    onApplyDelay: (Long) -> Unit,
    onSetAspect: (Int) -> Unit,
    onSetRotate: (Int) -> Unit,
    onSetSubBottom: (Float) -> Unit,
    onSetDefaultSpeed: (Float) -> Unit,

    onSubAttached: () -> Unit = {},

    onlineSessionFor: (videoKey: String, videoName: String) -> OnlineSubtitleController,
    releaseOnlineSession: (String) -> Unit,
    clearOnlineSessions: () -> Unit,

    onSetGlobalStyle: (SubtitleStyle) -> Unit = {},
    onSubEnabledChanged: (Boolean) -> Unit = {},
    onSubTrackPicked: (String) -> Unit = {},

    onSaveStyleForVideo: ((SubtitleStyle) -> Unit)? = null,

    onMessage: (Int) -> Unit = {}
) {
    if (state.subs) {
        SubtitleTrackSheet(
            conn = conn,
            onOnline = { state.online = true },
            onDelay = { state.delay = true; state.subs = false },
            onStyle = {
                state.subs = false
                state.style = true
            },
            onDismiss = { state.subs = false },
            onEnabledChanged = onSubEnabledChanged,
            onEmbeddedPicked = onSubTrackPicked,
            onSubAttached = onSubAttached,
            onMessage = onMessage
        )
    }

    if (state.audio) {
        AudioTrackSheet(conn = conn, onDismiss = { state.audio = false })
    }
    if (state.online) {

        val currentKey by conn.currentKey.collectAsStateWithLifecycle()
        val key = currentKey
        if (key != null) {
            OnlineSubtitleSheet(
                conn = conn,
                controller = onlineSessionFor(key, title ?: ""),
                releaseSession = releaseOnlineSession,
                videoKey = key,
                delayUs = delayUs,
                onSetDelay = { newUs -> onApplyDelay(newUs) },
                onSubAttached = onSubAttached,
                onMessage = onMessage,
                onDismiss = { state.online = false }
            )
        } else {

            LaunchedEffect(Unit) {
                clearOnlineSessions()
                state.online = false
            }
        }
    }
    if (state.delay) {
        SubtitleDelaySheet(
            currentUs = delayUs,
            onSet = { newUs -> onApplyDelay(newUs) },
            onDismiss = { state.delay = false }
        )
    }
    if (state.style) {
        SubtitleStyleSheet(
            style = subtitleStyle,
            videoPlayer = true,
            onSave = { style ->

                // Per-video bottom margin: routed when the new sheet slider changes it.
                if (style.bottomMarginFraction != subtitleStyle.bottomMarginFraction) {
                    onSetSubBottom(style.bottomMarginFraction)
                }
                val perVideo = onSaveStyleForVideo
                if (perVideo != null) perVideo(style)
                else onSetGlobalStyle(style)
            },
            onDismiss = { state.style = false }
        )
    }
    if (state.speed) {
        SpeedSheet(
            current = speed,
            durationMs = durationMs,
            onSpeed = { conn.setSpeed(it) },
            onSetDefault = { value -> onSetDefaultSpeed(value) },
            onDismiss = { state.speed = false }
        )
    }
    if (state.aspect) {
        VideoOptionSheet(
            title = stringResource(R.string.aspect),
            options = listOf(
                Triple(0, stringResource(R.string.aspect_fit), aspectMode == 0),
                Triple(1, stringResource(R.string.aspect_fill), aspectMode == 1),
                Triple(2, stringResource(R.string.aspect_stretch), aspectMode == 2),
                Triple(3, stringResource(R.string.aspect_43), aspectMode == 3)
            ),
            onPick = { onSetAspect(it) },
            onDismiss = { state.aspect = false }
        )
    }
    if (state.rotate) {
        VideoOptionSheet(
            title = stringResource(R.string.rotate),
            options = listOf(
                Triple(0, stringResource(R.string.rotate_auto), rotateMode == 0),
                Triple(1, stringResource(R.string.rotate_portrait), rotateMode == 1),
                Triple(2, stringResource(R.string.rotate_landscape), rotateMode == 2)
            ),
            onPick = { onSetRotate(it) },
            onDismiss = { state.rotate = false }
        )
    }
    if (state.info) {
        VideoInfoDialog(conn = conn, onDismiss = { state.info = false })
    }
}
