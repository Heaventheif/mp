package app.player.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun MediaProgressBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onPreview: (Long) -> Unit = {},
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.outlineVariant,
    thumbColor: Color = MaterialTheme.colorScheme.primary,
    thumbRadius: Dp = 6.dp,
    stroke: Dp = 3.dp,
    touchHeight: Dp = 48.dp,

    stateDescriptionText: String? = null,

    keyStepMs: Long = 10_000L,

    // A1-D3: drag state is reset when this changes (e.g. media item switch), so a
    // drag started on the previous item can never seek into the new item's duration.
    resetKey: Any? = null,

    // A1-D1: host (video controls) needs to know a scrub is in progress so it does
    // not hide the controls (and the bar) mid-drag.
    onDragActiveChange: (Boolean) -> Unit = {}
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val durationState = rememberUpdatedState(durationMs)
    val onSeekState = rememberUpdatedState(onSeek)
    val onPreviewState = rememberUpdatedState(onPreview)

    // A1-D3: reset transient drag state when the item changes, so a drag started
    // on the previous item can never seek into the new item's duration.
    LaunchedEffect(resetKey) {
        if (dragging) {
            dragging = false
            dragFraction = 0f
            onPreviewState.value(-1L)
            onDragActiveChange(false)
        }
    }

    val fraction = if (durationMs > 0) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else 0f
    val display = if (dragging) dragFraction else fraction

    val durationKeyState = rememberUpdatedState(durationMs)
    val positionKeyState = rememberUpdatedState(positionMs)
    val seekKeyState = rememberUpdatedState(onSeek)

    val stateDesc = remember(stateDescriptionText, fraction) {
        stateDescriptionText ?: "${(fraction * 100).toInt()}%"
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(touchHeight)

            .semantics {
                progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(
                    display.coerceIn(0f, 1f), 0f..1f
                )
                stateDescription = stateDesc

                setProgress { target ->
                    val d = durationState.value
                    if (d > 0) {
                        onSeekState.value((target.coerceIn(0f, 1f) * d).toLong())
                        true
                    } else false
                }
            }

            .focusable()
            .onPreviewKeyEvent { event ->
                val d = durationKeyState.value
                if (d <= 0 || keyStepMs <= 0) return@onPreviewKeyEvent false
                if (event.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                when (event.key) {
                    androidx.compose.ui.input.key.Key.DirectionRight -> {
                        seekKeyState.value(
                            (positionKeyState.value + keyStepMs).coerceAtMost(d)
                        )
                        true
                    }
                    androidx.compose.ui.input.key.Key.DirectionLeft -> {
                        seekKeyState.value(
                            (positionKeyState.value - keyStepMs).coerceAtLeast(0L)
                        )
                        true
                    }
                    else -> false
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (durationState.value > 0) {
                            dragging = true
                            dragFraction = (offset.x / size.width).coerceIn(0f, 1f)
                            onPreviewState.value((dragFraction * durationState.value).toLong())
                            onDragActiveChange(true)
                        }
                    },
                    onDragEnd = {
                        if (dragging && durationState.value > 0) {
                            onSeekState.value((dragFraction * durationState.value).toLong())
                        }
                        dragging = false
                        onPreviewState.value(-1L)
                        onDragActiveChange(false)
                    },
                    onDragCancel = {
                        dragging = false
                        onPreviewState.value(-1L)
                        onDragActiveChange(false)
                    },
                    onHorizontalDrag = { change, _ ->
                        dragFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                        onPreviewState.value((dragFraction * durationState.value).toLong())
                        change.consume()
                    }
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val d = durationState.value
                    if (d > 0) {
                        val f = (offset.x / size.width).coerceIn(0f, 1f)
                        onSeekState.value((f * d).toLong())
                    }
                }
            }
    ) {
        val y = size.height / 2f
        val strokePx = stroke.toPx()
        val radius = thumbRadius.toPx()
        // Inset the track by the thumb radius so the thumb circle is never
        // clipped at 0% / 100%.
        val trackStart = radius
        val trackEnd = size.width - radius
        val activeEnd = trackStart + (trackEnd - trackStart) * display

        drawLine(
            color = inactiveColor,
            start = Offset(trackStart, y),
            end = Offset(trackEnd, y),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )

        if (activeEnd > trackStart) {
            drawLine(
                color = activeColor,
                start = Offset(trackStart, y),
                end = Offset(activeEnd, y),
                strokeWidth = strokePx,
                cap = StrokeCap.Round
            )
        }

        drawCircle(color = thumbColor, radius = radius, center = Offset(activeEnd, y))
    }
}
