package app.player.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.player.core.model.SubtitleStyle
import app.player.core.ui.R

/** Subtitle style editor. Every change is applied immediately through [onChange]. */
@Composable
fun SubtitleStyleSheet(
    style: SubtitleStyle,
    onChange: (SubtitleStyle) -> Unit,
    onDismiss: () -> Unit
) {
    var local by rememberSaveable(stateSaver = SubtitleStyleSaver) { mutableStateOf(style) }
    fun apply(next: SubtitleStyle) {
        if (next == local) return
        local = next
        onChange(next)
    }

    PlayerSheet(onDismiss = onDismiss, title = stringResource(R.string.subtitle_style)) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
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
            ) { apply(local.copy(textColor = it.toArgb())) }

            PercentStepper(
                label = stringResource(R.string.subtitle_size),
                percent = SubtitleStyle.percentOf(local.sizeFraction, SubtitleStyle.DEFAULT_SIZE)
            ) { up ->
                apply(
                    local.copy(
                        sizeFraction = SubtitleStyle.stepFraction(
                            local.sizeFraction, SubtitleStyle.DEFAULT_SIZE, up,
                            SubtitleStyle.SIZE_STEP, SubtitleStyle.SIZE_PERCENT
                        )
                    )
                )
            }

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
            ) { apply(local.copy(outlineColor = it.toArgb())) }

            PercentStepper(
                label = stringResource(R.string.subtitle_outline_size),
                percent = SubtitleStyle.percentOf(local.outlineFraction, SubtitleStyle.DEFAULT_OUTLINE)
            ) { up ->
                apply(
                    local.copy(
                        outlineFraction = SubtitleStyle.stepFraction(
                            local.outlineFraction, SubtitleStyle.DEFAULT_OUTLINE, up,
                            SubtitleStyle.OUTLINE_STEP, SubtitleStyle.OUTLINE_PERCENT
                        )
                    )
                )
            }

            TextButton(
                onClick = { apply(SubtitleStyle()) },
                enabled = local != SubtitleStyle()
            ) { Text(stringResource(R.string.subtitle_reset)) }
        }
    }
}

@Composable
private fun PercentStepper(label: String, percent: Int, onStep: (up: Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f))
        // Always "- 100% +", also in right-to-left layouts.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StepButton("\u2212", "$label -") { onStep(false) }
                Text(
                    "$percent%",
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(min = 56.dp)
                )
                StepButton("+", "$label +") { onStep(true) }
            }
        }
    }
}

@Composable
private fun StepButton(symbol: String, description: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description }
    ) {
        Text(symbol, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun NamedColorSwatches(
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
                        .size(24.dp)
                        .background(color, CircleShape)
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
    save = { s -> listOf(s.sizeFraction, s.textColor, s.outlineFraction, s.outlineColor) },
    restore = { v ->
        SubtitleStyle(
            sizeFraction = v[0] as Float,
            textColor = v[1] as Int,
            outlineFraction = v[2] as Float,
            outlineColor = v[3] as Int
        )
    }
)
