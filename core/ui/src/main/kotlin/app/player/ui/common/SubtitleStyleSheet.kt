package app.player.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.player.core.ui.R
import app.player.core.model.SubtitleStyle
import app.player.ui.common.PlayerSheet

@Composable
fun SubtitleStyleSheet(
    style: SubtitleStyle,
    onSave: (SubtitleStyle) -> Unit,
    onDismiss: () -> Unit
) {
    var local by remember { mutableStateOf(style) }

    PlayerSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.subtitle_style),
        scrollable = false
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState())
        ) {

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_size),
                value = local.sizeFraction,
                range = 0.03f..0.12f
            ) { local = local.copy(sizeFraction = it) }

            Text(stringResource(R.string.subtitle_color))
            ColorSwatches(
                colors = listOf(
                    Color.White, Color(0xFFFFFF00), Color(0xFF00E676),
                    Color(0xFF00FFFF), Color(0xFFFF9800)
                ),
                selected = local.textColor
            ) { local = local.copy(textColor = it.toArgb()) }

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_outline_size),
                value = local.outlineFraction,
                range = 0f..0.03f
            ) { local = local.copy(outlineFraction = it) }

            Text(stringResource(R.string.subtitle_outline_color))
            ColorSwatches(
                colors = listOf(
                    Color(0xFF000000), Color(0xFFFFFFFF), Color(0xFFFF1744),
                    Color(0xFF2979FF), Color(0xFF00E676)
                ),
                selected = local.outlineColor
            ) { local = local.copy(outlineColor = it.toArgb()) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = local.ignoreEmbedded,
                        role = Role.Switch,
                        onValueChange = { local = local.copy(ignoreEmbedded = it) }
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.subtitle_ignore_embedded),
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = local.ignoreEmbedded,
                    onCheckedChange = null
                )
            }

            TextButton(onClick = { if (local != style) onSave(local); onDismiss() }) {
                Text(stringResource(R.string.save), fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
internal fun LabeledFractionSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)

        val sliderState = rememberSliderState(
            value = value.coerceIn(range.start, range.endInclusive),
            trackRange = range
        )

        // Observe external value updates directly (e.g. when the parent style object
        // changes); reading it inside snapshotFlow would miss those updates.
        LaunchedEffect(value) {
            val clamped = value.coerceIn(range.start, range.endInclusive)
            if (!sliderState.isDragging && sliderState.value != clamped) {
                sliderState.value = clamped
            }
        }
        Slider(
            state = sliderState,

            onValueChange = {
                sliderState.value = it.coerceIn(range.start, range.endInclusive)
                onChange(it.coerceIn(range.start, range.endInclusive))
            },
            thumb = {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(Color(0xB3FFFFFF), CircleShape)
                        .border(1.dp, Color(0x66FFFFFF), CircleShape)
                )
            },
            track = { state ->

                Box(
                    Modifier
                        .padding(horizontal = 5.dp)
                        .fillMaxWidth()
                        .height(3.dp)
                ) {

                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .background(Color(0x33888888))
                    )
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(
                                if (range.endInclusive > range.start) {
                                    ((state.value - range.start) /
                                            (range.endInclusive - range.start))
                                        .coerceIn(0f, 1f)
                                } else 0f
                            )
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f))
                    )
                }
            },

            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .semantics { contentDescription = label }
        )
    }
}

@Composable
internal fun ColorSwatches(
    colors: List<Color>,
    selected: Int,
    onPick: (Color) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        colors.forEachIndexed { index, color ->
            val isSelected = color.toArgb() == selected
            val swatchLabel = stringResource(R.string.color_swatch, index + 1)

            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable { onPick(color) }

                    .semantics {
                        role = Role.RadioButton

                        this.selected = isSelected
                        contentDescription = swatchLabel
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(
                            if (color == Color.Transparent) Color(0xFF303030) else color,
                            CircleShape
                        )
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        )
                )
            }
        }
    }
}
