package app.player.feature.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
    // Wider card: four fine/coarse step buttons do not fit the 240.dp narrow
    // variant; compact contentPadding keeps the row comfortable inside it.
    FloatingVideoCard(onDismiss = onDismiss, narrow = false) {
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

            // M13: fine 0.1 s steps for lip-sync tuning, coarse 0.5 s steps for
            // larger offsets, clamped to +/-30 s for badly offset files.
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { onSet(currentUs - 500_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text(stringResource(R.string.subtitle_delay_minus), maxLines = 1)
                }
                TextButton(
                    onClick = { onSet(0L) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text(stringResource(R.string.subtitle_delay_reset), maxLines = 1)
                }
                TextButton(
                    onClick = { onSet(currentUs + 500_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text(stringResource(R.string.subtitle_delay_plus), maxLines = 1)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { onSet(currentUs - 100_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text(stringResource(R.string.subtitle_delay_minus_fine), maxLines = 1)
                }
                TextButton(
                    onClick = { onSet(currentUs - 5_000_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("-5 s", maxLines = 1)
                }
                TextButton(
                    onClick = { onSet(currentUs + 5_000_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("+5 s", maxLines = 1)
                }
                TextButton(
                    onClick = { onSet(currentUs + 100_000) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text(stringResource(R.string.subtitle_delay_plus_fine), maxLines = 1)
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
