package app.player.feature.video

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import android.content.res.Configuration
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import app.player.feature.player_video.R
import app.player.ui.common.AppIcons
import app.player.ui.common.MediaProgressBar
import app.player.ui.common.formatDuration
import app.player.ui.common.formatMultiplierValue
import app.player.playback.client.PlayerConnection
import app.player.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoControlsBar(
    conn: PlayerConnection,
    // A1-D1: raised while the seek bar is being scrubbed, so the hosting screen
    // keeps the controls visible; A1-D3: media key resets any in-progress drag.
    onSeekDraggingChange: (Boolean) -> Unit
) {
    val isPlaying by conn.isPlaying.collectAsStateWithLifecycle()
    val position by conn.positionMs.collectAsStateWithLifecycle()
    val duration by conn.durationMs.collectAsStateWithLifecycle()
    val mediaKey by conn.currentKey.collectAsStateWithLifecycle()

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val navBarHeight = maxOf(
        WindowInsets.systemBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding(),
        if (landscape) 0.dp else 24.dp
    )
    val lift = if (landscape) 4.dp else 20.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, OverlayScrim)
                )
            )

            .windowInsetsPadding(
                WindowInsets.systemBarsIgnoringVisibility
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Horizontal)
            )
            .padding(bottom = navBarHeight + lift)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        var previewMs by remember { mutableLongStateOf(-1L) }

        Row(Modifier.fillMaxWidth()) {
            Text(
                formatDuration(if (previewMs >= 0) previewMs else position),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDuration(duration),
                color = OverlayTextMuted,
                style = MaterialTheme.typography.labelMedium
            )
        }

        MediaProgressBar(
            positionMs = position,
            durationMs = duration,
            onSeek = { conn.seekTo(it) },
            onPreview = { previewMs = it },
            resetKey = mediaKey,
            onDragActiveChange = onSeekDraggingChange,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = OverlayTrackInactive,
            thumbColor = MaterialTheme.colorScheme.primary,

            thumbRadius = 8.dp,
            stroke = 4.dp,

            stateDescriptionText = if (duration > 0) stringResource(
                R.string.progress_state_fmt,
                formatDuration(if (previewMs >= 0) previewMs else position),
                formatDuration(duration)
            ) else null,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { conn.previous() },
                modifier = Modifier.size(MinTouchTarget)
            ) {
                Icon(
                    AppIcons.Previous,
                    stringResource(R.string.previous),
                    tint = Color.White,
                    modifier = Modifier.size(IconSize.standard)
                )
            }
            FilledIconButton(
                onClick = { conn.togglePlayPause() },
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(50),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(
                    if (isPlaying) AppIcons.Pause else AppIcons.Play,
                    stringResource(if (isPlaying) R.string.pause else R.string.play),
                    modifier = Modifier.size(IconSize.standard)
                )
            }
            IconButton(
                onClick = { conn.next() },
                modifier = Modifier.size(MinTouchTarget)
            ) {
                Icon(
                    AppIcons.Next,
                    stringResource(R.string.next),
                    tint = Color.White,
                    modifier = Modifier.size(IconSize.standard)
                )
            }
        }
    }
}

@Composable
internal fun MenuEntry(
    icon: ImageVector,
    label: String,
    trailing: String? = null,
    checked: Boolean = false,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(label, color = Color.White) },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                tint = OverlayIconMuted,
                modifier = Modifier.size(IconSize.small)
            )
        },
        trailingIcon = when {
            checked -> {
                {

                    Icon(
                        AppIcons.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            trailing != null -> {
                {
                    Text(
                        trailing,
                        color = OverlayTextMuted,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            else -> null
        },
        onClick = onClick
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hitSubtitle(
    sv: OutlineSubtitleView?,
    y: Float,
    bottomFraction: Float,
    hasCues: Boolean,
    boxTopInWindow: Float,
    density: androidx.compose.ui.unit.Density
): Boolean {
    if (sv == null || sv.height <= 0) return false
    val loc = IntArray(2)
    sv.getLocationInWindow(loc)
    val h = sv.height.toFloat()
    val svTopInLocal = loc[1] - boxTopInWindow
    val padLoose = with(density) { 40.dp.toPx() }
    val padTight = with(density) { 24.dp.toPx() }
    if (hasCues) {
        // M7: measure the actual rendered block bounds instead of a hardcoded
        // 12% strip, so multi-line/large-font cues get a correctly sized target.
        val measuredTop = sv.textTopPx
        val measuredBottom = sv.textBottomPx
        if (measuredBottom > measuredTop) {
            val textTop = svTopInLocal + measuredTop
            val textBottom = svTopInLocal + measuredBottom
            return y in (textTop - padTight)..(textBottom + padLoose)
        }
    }
    // Fallback: the resting subtitle band (also usable during silent gaps,
    // M7: users could not drag the subtitle position while no cue is shown).
    val textBottom = svTopInLocal + h * (1f - bottomFraction)
    val textTop = textBottom - h * 0.12f
    return y in (textTop - padTight)..(textBottom + padLoose)
}

@Composable
internal fun BoxScope.GestureHints(
    holdMode: androidx.compose.runtime.State<Int>,
    gestureMode: androidx.compose.runtime.State<Int>,
    gestureValue: androidx.compose.runtime.State<Float>,
    holdSpeed: androidx.compose.runtime.State<Float>,
    positionMs: androidx.compose.runtime.State<Long>,
    durationMs: androidx.compose.runtime.State<Long>
) {
    if (gestureMode.value == 2) {
        CenterGestureHint(AppIcons.Brightness, "${(gestureValue.value * 100).toInt()}%")
    }
    if (gestureMode.value == 3) {
        CenterGestureHint(
            if (gestureValue.value <= 0f) AppIcons.VolumeOff else AppIcons.VolumeUp,
            "${(gestureValue.value * 100).toInt()}%"
        )
    }
    if (gestureMode.value == 6) {
        // U2: swipe-to-seek delta with the projected target timestamp.
        val deltaSec = gestureValue.value
        val sign = if (deltaSec >= 0) "+" else "−"
        // Same anchor as the commit in VideoGestures: captured when the swipe starts
        // (keyed on the mode so a later swipe does not reuse an old position).
        val anchorMs = androidx.compose.runtime.remember(gestureMode.value) { positionMs.value }
        val target = (anchorMs + deltaSec * 1000f).toLong()
            .coerceIn(0L, if (durationMs.value > 0) durationMs.value else Long.MAX_VALUE)
        CenterGestureHint(
            if (deltaSec >= 0) AppIcons.Next else AppIcons.Previous,
            "$sign${abs(deltaSec).toInt()} s · ${formatDuration(target)}"
        )
    }
    if (holdMode.value != 0) {
        val x = holdSpeed.value
        if (holdMode.value < 0) {
            // M2: rewind holds show the live position instead of a speed that is
            // never applied while paused.
            CenterGestureHint(AppIcons.Previous, formatDuration(positionMs.value))
        } else {
            CenterGestureHint(
                AppIcons.Next,
                stringResource(
                    R.string.value_multiplier_suffix,
                    formatMultiplierValue(x)
                )
            )
        }
    }
}

@Composable
private fun BoxScope.CenterGestureHint(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier
            .align(Alignment.Center)
            .background(OverlayChip, RoundedCornerShape(24.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(IconSize.large))
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyLarge)
    }
}
