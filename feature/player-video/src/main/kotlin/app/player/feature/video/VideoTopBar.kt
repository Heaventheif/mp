package app.player.feature.video

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.player.feature.player_video.R
import app.player.ui.common.AppIcons
import app.player.ui.common.AutoMirroredBackIcon
import app.player.ui.theme.IconSize
import app.player.ui.theme.MinTouchTarget
import app.player.ui.theme.OverlayPanel
import app.player.ui.theme.OverlayScrim

@Composable
internal fun VideoTopBar(
    title: String?,
    showMenu: Boolean,
    onShowMenu: (Boolean) -> Unit,
    speedValue: Float,
    videoBackgroundAudio: Boolean,
    onBack: () -> Unit,
    onToggleVideoBackgroundAudio: () -> Unit,
    onEnterPip: () -> Unit,
    onLock: () -> Unit,
    onOpenSheet: (VideoSheetsState.() -> Unit) -> Unit
) {
    // The player chrome is always LTR (back on the left, menu on the right), whatever the
    // app language. Menu entries keep the app's own direction so Arabic labels still read RTL.
    val appDirection = LocalLayoutDirection.current
    val context = LocalContext.current
    val pipSupported = remember(context) {
        context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(OverlayScrim, Color.Transparent)
                    )
                )
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )
                )
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            IconButton(
                onClick = onBack,
                modifier = Modifier.size(MinTouchTarget)
            ) {
                AutoMirroredBackIcon(
                    stringResource(R.string.back),
                    modifier = Modifier.size(IconSize.standard),
                    tint = Color.White
                )
            }
            Text(
                text = title ?: "",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 2.dp)
            )

            androidx.compose.foundation.layout.Box {
                IconButton(
                    onClick = { onShowMenu(true) },
                    modifier = Modifier.size(MinTouchTarget)
                ) {
                    Icon(
                        AppIcons.MoreVert,
                        stringResource(R.string.more),
                        tint = Color.White,
                        modifier = Modifier.size(IconSize.standard)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { onShowMenu(false) },
                    containerColor = OverlayPanel
                ) {
                  CompositionLocalProvider(LocalLayoutDirection provides appDirection) {
                    MenuEntry(
                        AppIcons.Subtitles,
                        stringResource(R.string.subtitle)
                    ) { onShowMenu(false); onOpenSheet { subs = true } }

                    MenuEntry(
                        AppIcons.Music,
                        stringResource(R.string.audio_track)
                    ) { onShowMenu(false); onOpenSheet { audio = true } }

                    MenuEntry(
                        AppIcons.Run,
                        stringResource(R.string.speed),
                        trailing = stringResource(
                            R.string.value_multiplier,
                            String.format(java.util.Locale.US, "%.2f", speedValue)
                        )
                    ) { onShowMenu(false); onOpenSheet { speed = true } }
                    MenuEntry(
                        AppIcons.Fullscreen,
                        stringResource(R.string.aspect)
                    ) { onShowMenu(false); onOpenSheet { aspect = true } }

                    if (androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp < 600) {
                        MenuEntry(
                            AppIcons.ScreenRotation,
                            stringResource(R.string.rotate)
                        ) { onShowMenu(false); onOpenSheet { rotate = true } }
                    }
                    if (pipSupported) {
                        MenuEntry(
                            AppIcons.Pip,
                            stringResource(R.string.pip)
                        ) { onShowMenu(false); onEnterPip() }
                    }

                    MenuEntry(
                        AppIcons.Headphones,
                        stringResource(R.string.drawer_video_audio),
                        checked = videoBackgroundAudio
                    ) {
                        onShowMenu(false)
                        onToggleVideoBackgroundAudio()
                    }
                    MenuEntry(
                        AppIcons.Lock,
                        stringResource(R.string.lock)
                    ) { onShowMenu(false); onLock() }
                    MenuEntry(
                        AppIcons.Info,
                        stringResource(R.string.action_info)
                    ) { onShowMenu(false); onOpenSheet { info = true } }
                  }
                }
            }
        }
    }
}
