package app.player.feature.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.player.feature.player_video.R
import app.player.ui.common.AppIcons
import app.player.ui.common.PlayerSheet
import app.player.ui.common.SheetActionRow
import java.util.Locale

@Composable
fun SubtitleDelaySheet(
    currentUs: Long,
    onSet: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    FloatingVideoCard(onDismiss = onDismiss, narrow = true) {
        Column {
            Text(

                stringResource(R.string.subtitle_delay) + ": " +
                        stringResource(
                            R.string.delay_seconds,
                            String.format(Locale.US, "%+.1f", currentUs / 1_000_000.0)
                        ),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { onSet(currentUs - 500_000) }) {
                    Text(stringResource(R.string.subtitle_delay_minus), maxLines = 1)
                }
                TextButton(onClick = { onSet(0L) }) {
                    Text(stringResource(R.string.subtitle_delay_reset), maxLines = 1)
                }
                TextButton(onClick = { onSet(currentUs + 500_000) }) {
                    Text(stringResource(R.string.subtitle_delay_plus), maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun VideoOptionSheet(
    title: String,
    options: List<Triple<Int, String, Boolean>>,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerSheet(onDismiss = onDismiss, title = title) {
        options.forEach { (id, label, selected) ->
            SheetActionRow(
                icon = if (selected) AppIcons.Check else null,
                label = label,
                onClick = {
                    onPick(id)
                    onDismiss()
                },
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
