package app.player.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import app.player.core.ui.R
import app.player.core.model.SubtitleStyle
import app.player.ui.common.PlayerSheet

/**
 * Subtitle style editor.
 *
 * [videoPlayer] = false (Settings): every field is saved as the global default.
 *
 * [videoPlayer] = true (inside the video player): the sheet labels the split
 * explicitly — font size, text color and bottom margin are per-video overrides,
 * while outline, background and embedded-styling options apply to all videos
 * (VideoSheets routes the fields; only size/color/bottom are persisted per video).
 */
@Composable
fun SubtitleStyleSheet(
    style: SubtitleStyle,
    onSave: (SubtitleStyle) -> Unit,
    onDismiss: () -> Unit,
    videoPlayer: Boolean = false
) {
    var local by rememberSaveable(stateSaver = SubtitleStyleSaver) { mutableStateOf(style) }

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

            SubtitleStylePreview(local)

            if (videoPlayer) {
                SectionLabel(stringResource(R.string.subtitle_style_video_section))
            }

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_size),
                value = local.sizeFraction,
                range = 0.03f..0.12f
            ) { local = local.copy(sizeFraction = it) }

            Text(stringResource(R.string.subtitle_color))
            NamedColorSwatches(
                colors = listOf(
                    Color.White to R.string.color_white,
                    Color(0xFFFFFF00) to R.string.color_yellow,
                    Color(0xFF00E676) to R.string.color_green,
                    Color(0xFF00FFFF) to R.string.color_cyan,
                    Color(0xFFFF9800) to R.string.color_orange
                ),
                selected = local.textColor
            ) { local = local.copy(textColor = it.toArgb()) }

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_bottom_margin),
                value = local.bottomMarginFraction,
                // Matches the in-player drag bound (0f..0.95f) so the slider and
                // the gesture agree on the same range instead of pinning at 40%.
                range = 0f..0.95f
            ) { local = local.copy(bottomMarginFraction = it) }

            if (videoPlayer) {
                SectionLabel(stringResource(R.string.subtitle_style_global_section))
            }

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_outline_size),
                value = local.outlineFraction,
                range = 0f..0.03f
            ) { local = local.copy(outlineFraction = it) }

            Text(stringResource(R.string.subtitle_outline_color))
            NamedColorSwatches(
                colors = listOf(
                    Color(0xFF000000) to R.string.color_black,
                    Color(0xFFFFFFFF) to R.string.color_white,
                    Color(0xFFFF1744) to R.string.color_red,
                    Color(0xFF2979FF) to R.string.color_blue,
                    Color(0xFF00E676) to R.string.color_green
                ),
                selected = local.outlineColor
            ) { local = local.copy(outlineColor = it.toArgb()) }

            LabeledFractionSlider(
                label = stringResource(R.string.subtitle_background_opacity),
                value = local.backgroundOpacity,
                range = 0f..1f
            ) { local = local.copy(backgroundOpacity = it) }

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

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { local = SubtitleStyle() }) {
                    Text(stringResource(R.string.reset))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
                TextButton(onClick = { if (local != style) onSave(local); onDismiss() }) {
                    Text(stringResource(R.string.save), fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

/** Section divider used inside the video player to label the per-video/global split. */
@Composable
private fun SectionLabel(text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/** Live preview: dark scene, background box, outlined sample text, bottom margin. */
@Composable
private fun SubtitleStylePreview(style: SubtitleStyle) {
    val density = LocalDensity.current
    val outlineWidthPx = with(density) { (style.outlineFraction * 260f).dp.toPx() }
    val sample = stringResource(R.string.subtitle_preview_text)
    val textColor = Color(style.textColor)
    val outlineColor = Color(style.outlineColor)
    // Scaled to the 140.dp preview card so large sizes do not overflow it.
    val fontSp = (style.sizeFraction * 380f).coerceIn(10f, 34f)

    Column(Modifier.padding(vertical = 6.dp)) {
        Text(
            stringResource(R.string.subtitle_style_preview),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                // Max font sizes otherwise spill out of the preview card.
                .clipToBounds()
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF1B1B2F), Color(0xFF0A0A0A)))
                )
        ) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    // Scales across the full 0..0.95 range (max ~84% of the
                    // 140.dp card) so high margin values still move the preview.
                    .padding(bottom = (style.bottomMarginFraction * 124f).coerceIn(0f, 88f).dp)
                    .background(
                        Color.Black.copy(alpha = style.backgroundOpacity.coerceIn(0f, 1f)),
                        RoundedCornerShape(4.dp)
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                // Outline layer under an identical fill layer.
                Text(
                    text = sample,
                    maxLines = 2,
                    style = TextStyle(
                        color = outlineColor,
                        fontSize = fontSp.sp,
                        drawStyle = Stroke(width = outlineWidthPx)
                    )
                )
                Box(Modifier.matchParentSize()) {
                    Text(
                        text = sample,
                        maxLines = 2,
                        style = TextStyle(
                            color = textColor,
                            fontSize = fontSp.sp
                        )
                    )
                }
            }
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
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            // Numeric readout so the value is visible without dragging.
            Text(
                String.format(Locale.US, "%.1f%%", value.coerceIn(range.start, range.endInclusive) * 100f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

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
                .heightIn(min = 48.dp)
                .semantics { contentDescription = label }
        )
    }
}

@Composable
internal fun NamedColorSwatches(
    colors: List<Pair<Color, Int>>,
    selected: Int,
    onPick: (Color) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        colors.forEach { (color, labelRes) ->
            val swatchLabel = stringResource(labelRes)
            val isSelected = color.toArgb() == selected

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
                        // A white inner hairline keeps the black swatch from
                        // looking like a hollow hole on the dark sheet.
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else Color(0xFF9E9E9E),
                            shape = CircleShape
                        )
                )
            }
        }
    }
}

private val SubtitleStyleSaver: Saver<SubtitleStyle, Any> = listSaver(
    save = { s ->
        listOf(
            s.sizeFraction, s.textColor, s.outlineFraction, s.outlineColor,
            s.bottomMarginFraction, s.ignoreEmbedded, s.backgroundOpacity
        )
    },
    restore = { v ->
        SubtitleStyle(
            sizeFraction = v[0] as Float,
            textColor = v[1] as Int,
            outlineFraction = v[2] as Float,
            outlineColor = v[3] as Int,
            bottomMarginFraction = v[4] as Float,
            ignoreEmbedded = v[5] as Boolean,
            backgroundOpacity = v[6] as Float
        )
    }
)
