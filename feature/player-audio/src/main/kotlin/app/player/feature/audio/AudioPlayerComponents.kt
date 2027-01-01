package app.player.feature.audio

import app.player.core.model.Pitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.player.feature.player_audio.R
import app.player.ui.theme.IconSize
import app.player.ui.common.AppIcons
import app.player.ui.common.MediaProgressBar
import app.player.ui.common.PlayerSheet
import app.player.ui.common.formatDuration
import app.player.playback.client.PlayerConnection

@Composable
internal fun AudioTimeline(
    conn: PlayerConnection,
    durationMs: Long,
    onSeek: (Long) -> Unit
) {
    val position by conn.positionMs.collectAsStateWithLifecycle()
    val currentKey by conn.currentKey.collectAsStateWithLifecycle()
    var previewMs by remember { mutableLongStateOf(-1L) }
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(
                formatDuration(if (previewMs >= 0) previewMs else position),
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDuration(durationMs),
                style = MaterialTheme.typography.bodySmall
            )
        }

        MediaProgressBar(
            positionMs = position,
            durationMs = durationMs,
            onSeek = onSeek,
            onPreview = { previewMs = it },
            resetKey = currentKey,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun AudioOptionsSheet(
    pitch: Float,
    onPitch: (Float) -> Unit,
    onEqualizer: () -> Unit,
    onDismiss: () -> Unit
) {
    PlayerSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.audio_options),
        scrollable = false
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState())
        ) {

            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                val pitchLabel = stringResource(R.string.pitch)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        AppIcons.Equalizer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(IconSize.small)
                    )
                    Text(
                        pitchLabel,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    )
                    Text(
                        stringResource(
                            R.string.value_multiplier,
                            String.format(java.util.Locale.US, "%.2f", pitch)
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = Pitch.toFraction(pitch),
                    steps = Pitch.SLIDER_STEPS,
                    onValueChange = { f -> onPitch(Pitch.fromFraction(f)) },

                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = pitchLabel }
                )
                TextButton(onClick = { onPitch(1f) }) {
                    Text(stringResource(R.string.speed_reset))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onEqualizer() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    AppIcons.Equalizer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(IconSize.small)
                )
                Text(
                    stringResource(R.string.eq_title),
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                )
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}
