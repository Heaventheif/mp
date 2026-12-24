package app.player.feature.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.player.playback.client.MediaTrackTypes
import app.player.playback.client.friendlyFormatName
import app.player.ui.theme.*
import app.player.feature.player_video.R
import app.player.core.model.SubtitleStyle
import app.player.ui.common.AppIcons
import app.player.ui.common.PlayerDialog
import app.player.ui.common.formatDuration
import app.player.playback.client.PlayerConnection
import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.IconButton
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.player.ui.theme.IconSize

private val FloatingCardBg = OverlayPanelTranslucent

@Composable
internal fun FloatingVideoCard(
    onDismiss: () -> Unit,
    narrow: Boolean = false,
    content: @Composable () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {

        Box(
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(horizontal = 40.dp, vertical = 24.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                Modifier

                    .widthIn(max = if (narrow) 240.dp else 300.dp)

                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .background(FloatingCardBg, RoundedCornerShape(20.dp))
                    .border(0.5.dp, OverlayHairline, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun FloatingCardTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
    )
}

@Composable
fun VideoInfoDialog(conn: PlayerConnection, onDismiss: () -> Unit) {
    val videoSize by conn.videoSize.collectAsStateWithLifecycle()
    val tracks by conn.currentTracks.collectAsStateWithLifecycle()

    val durationMs by conn.durationMs.collectAsStateWithLifecycle()

    var videoCodec: String? = null
    var audioCodec: String? = null
    tracks?.forEach { group ->
        for (track in group.tracks) {
            if (track.selected) {
                when (group.type) {
                    MediaTrackTypes.VIDEO ->
                        videoCodec = videoCodec ?: friendlyFormatName(
                            track.sampleMimeType ?: "", track.codecs
                        )
                    MediaTrackTypes.AUDIO ->
                        audioCodec = audioCodec ?: friendlyFormatName(
                            track.sampleMimeType ?: "", track.codecs
                        )
                }
            }
        }
    }

    PlayerDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.action_info),
        confirmLabel = stringResource(R.string.ok),
        onConfirm = onDismiss
    ) {
        val size = videoSize
        Text(
            stringResource(R.string.info_resolution) + ": " +
                    if (size != null && size.width > 0)
                        "${size.width}×${size.height}" else stringResource(R.string.unknown)
        )
        Text(
            stringResource(R.string.info_codec) + ": " +
                    (videoCodec ?: stringResource(R.string.unknown))
        )
        Text(
            stringResource(R.string.audio) + ": " +
                    (audioCodec ?: stringResource(R.string.unknown))
        )
        Text(stringResource(R.string.info_duration) + ": " + formatDuration(durationMs))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoSurface(
    conn: PlayerConnection,
    aspectMode: Int,
    inPip: Boolean
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )

                subtitleView?.visibility = android.view.View.GONE
                conn.bridge.attachSurface(this)
            }
        },
        onRelease = { playerView ->
            conn.bridge.detachSurface(playerView)
        },
        update = { playerView ->
            playerView.resizeMode = when {
                inPip -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                aspectMode == 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                aspectMode == 2 || aspectMode == 3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        },
        modifier = if (aspectMode == 3 && !inPip) {

            Modifier.aspectRatio(4f / 3f)
        } else {
            Modifier.fillMaxSize()
        }
    )
}

@Composable
internal fun SubtitleBottomTracker(
    subBottom: State<Float?>,
    boxSize: IntSize,
    style: SubtitleStyle,
    videoSize: app.player.playback.client.PlayerVideoSize?,
    aspectMode: Int,
    inPip: Boolean,
    out: MutableFloatState
) {
    val eff = subBottom.value ?: defaultSubtitleBottom(
        boxSize, style.bottomMarginFraction, videoSize, aspectMode, inPip
    )
    SideEffect { out.floatValue = eff }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun SubtitleOverlayLayer(
    context: Context,
    videoSize: app.player.playback.client.PlayerVideoSize?,
    boxSize: IntSize,
    subtitleStyle: SubtitleStyle,
    bottomState: State<Float>,
    inPip: Boolean,
    subtitleViewRef: androidx.compose.runtime.MutableState<OutlineSubtitleView?>
) {
    val effectiveBottom = bottomState.value
    val ratio = videoSize?.aspectRatio ?: (16f / 9f)
    val refH = if (boxSize.height > 0 && boxSize.width > 0)
        minOf(boxSize.height.toFloat(), boxSize.width / ratio) else 1f
    val pipBoost = if (inPip) 1.7f else 1f
    val minTextPx = if (inPip) 11f * (context.resources.displayMetrics.density * context.resources.configuration.fontScale) else 0f
    val textFraction =
        if (boxSize.height > 0) subtitleStyle.sizeFraction * refH / boxSize.height * pipBoost
        else subtitleStyle.sizeFraction
    val subBottomNow = if (inPip) minOf(effectiveBottom, 0.08f) else effectiveBottom
    AndroidView(
        factory = { ctx ->
            OutlineSubtitleView(ctx).also { subtitleViewRef.value = it }
        },
        onRelease = { subtitleViewRef.value = null },
        update = { sv ->
            sv.textSizePx = maxOf(textFraction * boxSize.height, minTextPx)
            sv.textColor = subtitleStyle.textColor
            sv.outlineColor = subtitleStyle.outlineColor
            sv.outlineWidthPx =
                subtitleStyle.outlineFraction * boxSize.height
            sv.bottomPaddingFraction = subBottomNow
            sv.backgroundOpacity = subtitleStyle.backgroundOpacity

            sv.ignoreEmbeddedStyling = subtitleStyle.ignoreEmbedded
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
internal fun VideoLockLayer(
    onUnlock: () -> Unit,
    modifier: Modifier
) {
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitPointerEvent()
                }
            }
    )
    IconButton(
        onClick = onUnlock,
        modifier = modifier
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                )
            )
            .padding(12.dp)
    ) {
        Icon(
            AppIcons.LockOpen,
            contentDescription = stringResource(R.string.unlock),
            tint = Color.White,
            modifier = Modifier.size(IconSize.standard)
        )
    }
}
