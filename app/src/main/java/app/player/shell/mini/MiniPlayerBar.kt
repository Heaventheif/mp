package app.player.shell.mini

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.player.ui.theme.IconSize
import app.player.R
import app.player.ui.common.AppIcons
import app.player.playback.client.PlayerConnection

@Composable
fun MiniPlayerBar(conn: PlayerConnection, onClick: () -> Unit) {
    val title by conn.title.collectAsStateWithLifecycle()
    val artist by conn.artist.collectAsStateWithLifecycle()
    val isPlaying by conn.isPlaying.collectAsStateWithLifecycle()
    val mediaType by conn.mediaType.collectAsStateWithLifecycle()

    // The bar is laid out LTR for stable transport controls; metadata keeps the app direction.
    val contentDirection = LocalLayoutDirection.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(
                modifier = Modifier
                    .clickable(onClick = onClick)
                    .navigationBarsPadding()
            ) {

                MiniProgress(conn = conn)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TypeBadge(if (mediaType == 1) AppIcons.Video else AppIcons.Music)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        CompositionLocalProvider(
                            LocalLayoutDirection provides contentDirection
                        ) {
                            Text(
                                text = title ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!artist.isNullOrBlank()) {
                                Text(
                                    text = artist ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    IconButton(onClick = { conn.togglePlayPause() }) {
                        Icon(
                            imageVector = if (isPlaying) AppIcons.Pause else AppIcons.Play,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.pause else R.string.play
                            ),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = { conn.next() }) {
                        Icon(
                            imageVector = AppIcons.Next,
                            contentDescription = stringResource(R.string.next),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniProgress(conn: PlayerConnection) {
    val position by conn.positionMs.collectAsStateWithLifecycle()
    val duration by conn.durationMs.collectAsStateWithLifecycle()
    LinearProgressIndicator(
        progress = {
            if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.outline
    )
}

@Composable
private fun TypeBadge(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(IconSize.small)
        )
    }
}
