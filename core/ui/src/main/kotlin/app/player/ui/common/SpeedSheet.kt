package app.player.ui.common

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.player.core.ui.R
import app.player.ui.common.PlayerSheet
import app.player.ui.common.formatDuration
import app.player.ui.common.parseSpeedInput

@Composable
fun SpeedSheet(
    current: Float,
    durationMs: Long = 0L,
    onSpeed: (Float) -> Unit,
    onSetDefault: ((Float) -> Unit)?,
    onDismiss: () -> Unit
) {
    var customText by remember { mutableStateOf("") }

    PlayerSheet(
        onDismiss = onDismiss,
        title = stringResource(
            R.string.speed_sheet_title,
            String.format(java.util.Locale.US, "%.2f", current)
        )
    ) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f
                ).forEach { speed ->
                    FilterChip(
                        selected = kotlin.math.abs(current - speed) < 0.01f,
                        onClick = { onSpeed(speed) },
                        label = {
                            Text(
                                stringResource(
                                    R.string.value_multiplier,
                                    String.format(java.util.Locale.US, "%.2f", speed)
                                )
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.size(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    label = { Text(stringResource(R.string.speed_custom)) },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
                    ),
                    modifier = Modifier.weight(1f).widthIn(min = 140.dp)
                )
                Spacer(Modifier.size(12.dp))
                TextButton(
                    onClick = {

                        parseSpeedInput(customText)?.let { onSpeed(it.coerceIn(0.25f, 3f)) }
                    },
                    enabled = parseSpeedInput(customText) != null
                ) { Text(stringResource(R.string.ok), fontWeight = FontWeight.SemiBold) }
            }

            Spacer(Modifier.size(4.dp))
            TextButton(onClick = { onSpeed(1f) }) { Text(stringResource(R.string.speed_reset)) }
            if (onSetDefault != null) {
                TextButton(onClick = { onSetDefault(current) }) {
                    Text(stringResource(R.string.settings_default_speed))
                }
            }
            if (durationMs > 0) {
                Text(
                    stringResource(R.string.info_duration) + ": " + formatDuration(durationMs),
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}
