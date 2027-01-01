package app.player.feature.video

import android.content.Context
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import app.player.playback.client.PlayerConnection
import app.player.core.suspendCatching
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class HoldPanGate {
    private val lock = Any()

    @Volatile
    private var holdActive = false

    @Volatile
    private var pendingHold: Job? = null

    fun holdLaunched(job: Job) {
        synchronized(lock) { pendingHold = job }
    }

    fun holdEngaged() {
        synchronized(lock) { holdActive = true }
    }

    fun holdDisengaged() {
        synchronized(lock) { holdActive = false }
    }

    fun holdFinished() {
        synchronized(lock) { pendingHold = null }
    }

    fun panStarts(): Boolean = synchronized(lock) {
        if (holdActive) return false
        pendingHold?.cancel()
        true
    }
}

internal fun Modifier.videoTapGestures(
    locked: Boolean,
    // A1-D2/D4: keyed to the media key so a hold-to-seek started on one item is
    // cancelled (and its speed restored) when the item changes, instead of seeking
    // the previous item's target position on the new item.
    mediaKey: String?,
    conn: PlayerConnection,
    holdSpeedState: State<Float>,
    seekStepState: State<Int>,
    holdMode: MutableIntState,
    holdGate: HoldPanGate,
    onToggleControls: () -> Unit
): Modifier = pointerInput(locked, mediaKey) {
    if (locked) return@pointerInput
    detectTapGestures(
        onTap = { onToggleControls() },

        onLongPress = { },
        onDoubleTap = { offset ->
            if (offset.x < size.width / 2) conn.seekBy(-seekStepState.value * 1_000L)
            else conn.seekBy(seekStepState.value * 1_000L)
        },
        onPress = { offset ->
            val forward = offset.x >= size.width / 2
            val timeout = viewConfiguration.longPressTimeoutMillis
            coroutineScope {
                val holdJob = launch {
                    delay(timeout)

                    val hold = conn.startHold(forward, holdSpeedState.value)
                        ?: return@launch

                    holdGate.holdEngaged()
                    holdMode.intValue = if (forward) 1 else -1
                    try {
                        hold.awaitEnd()
                    } finally {

                        holdGate.holdDisengaged()
                        holdMode.intValue = 0

                        hold.stop()
                    }
                }
                holdGate.holdLaunched(holdJob)
                try {
                    tryAwaitRelease()
                } finally {
                    holdGate.holdFinished()
                }
                holdJob.cancelAndJoin()
            }
        }
    )
}

internal fun currentSystemBrightnessFraction(context: Context): Float =
    currentSystemBrightnessFraction(
        floatGetter = { key, def ->
            android.provider.Settings.System.getFloat(context.contentResolver, key, def)
        },
        intGetter = { key, def ->
            android.provider.Settings.System.getInt(context.contentResolver, key, def)
        }
    )

internal fun currentSystemBrightnessFraction(
    floatGetter: (String, Float) -> Float,
    intGetter: (String, Int) -> Int,
    isApi30: Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
): Float {
    if (isApi30) {
        val f = floatGetter("screen_brightness_float", Float.NaN)
        if (f.isFinite()) return f.coerceIn(0f, 1f)
    }
    val v = intGetter(android.provider.Settings.System.SCREEN_BRIGHTNESS, 255)
    val realMax = LEGACY_BRIGHTNESS_MAX.coerceAtLeast(255)
    return (v.toFloat() / realMax).coerceIn(0f, 1f)
}

internal const val LEGACY_BRIGHTNESS_MAX = 255

/** Clamps a seek gesture delta (seconds) to the remaining media bounds. */
internal fun clampSeekDeltaSeconds(deltaSec: Float, positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return deltaSec
    val minDelta = -positionMs.coerceAtLeast(0L) / 1000f
    val maxDelta = (durationMs - positionMs).coerceAtLeast(0L) / 1000f
    return deltaSec.coerceIn(minDelta, maxDelta)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Modifier.videoPanGestures(
    locked: Boolean,
    // A1-D2: keyed to the media key so an in-progress brightness/volume/subtitle
    // drag is cancelled when the item changes; a mid-drag switch would otherwise
    // persist gesture values onto the NEW item's per-video preferences.
    mediaKey: String?,
    conn: PlayerConnection,
    bridge: VideoSystemBridge,
    subtitleViewRef: MutableState<OutlineSubtitleView?>,
    bottomState: State<Float>,
    hasCuesState: State<Boolean>,
    brightnessState: State<Float>,
    boxTopInWindow: Float,
    gestureMode: MutableIntState,
    gestureValue: MutableFloatState,
    holdGate: HoldPanGate,
    onBrightness: (Float) -> Unit,
    onSubBottom: (Float) -> Unit
    // Keyed on boxTopInWindow so the handler never keeps the initial (unmeasured) value;
    // keyed on mediaKey so a drag never survives an item change (A1-D2).
): Modifier = pointerInput(locked, boxTopInWindow, mediaKey) {
    if (locked) {
        // Locking mid-drag cancels pointerInput; make sure no hint stays on screen.
        gestureMode.intValue = 0
        return@pointerInput
    }

    val screenDensity: androidx.compose.ui.unit.Density = this
    try {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startX = down.position.x

            val trackedPointer = down.id

            // System brightness/volume reads are deferred until a drag actually starts.
            var brightnessStart: Float? = null
            var subHit: Boolean? = null
            var subStart: Float? = null
            var volMax = 0
            var volStart = 0f
            var volumeReady = false
            var lastAppliedVolume = -1

            val subDragSlopPx = with(screenDensity) { 12.dp.toPx() }
            val modeSlopPx = with(screenDensity) { 48.dp.toPx() }
            // Scale with the container height so landscape phones (where the
            // player is only ~360-411 dp tall) can still sweep 0% -> 100%.
            val fullDragPx = minOf(with(screenDensity) { 500.dp.toPx() }, size.height * 0.75f)
            // M1/U2: full horizontal swipe maps to +/- 90 seconds of seek delta.
            val seekFullDragPx = fullDragPx
            var totalDx = 0f
            var totalDy = 0f
            var mode = 0
            // Anchor captured once when swipe-to-seek starts; the live position
            // keeps moving during playback and must not shift the preview/commit.
            var seekAnchorPosMs = 0L
            var seekAnchorDurationMs = 0L
            while (true) {
                val event = awaitPointerEvent()

                val change = event.changes.firstOrNull { it.id == trackedPointer } ?: break
                totalDx += change.positionChange().x
                totalDy += change.positionChange().y
                if (mode == 0) {
                    val hitSub = subHit ?: hitSubtitle(
                        subtitleViewRef.value, down.position.y, bottomState.value,
                        hasCuesState.value, boxTopInWindow, screenDensity
                    ).also { subHit = it }
                    if (hitSub && abs(totalDy) > subDragSlopPx && abs(totalDy) > abs(totalDx)) {

                        mode = if (holdGate.panStarts()) 4 else 5
                    } else if (abs(totalDy) > modeSlopPx && abs(totalDy) > abs(totalDx)) {
                        // M1: axis lock — only a clearly vertical drag engages
                        // brightness/volume; sloppy diagonal swipes no longer do.
                        mode = if (holdGate.panStarts()) {
                            if (startX < size.width / 2) 2 else 3
                        } else {
                            5
                        }
                    } else if (abs(totalDx) > modeSlopPx && abs(totalDx) > abs(totalDy)) {
                        // U2: horizontal swipe-to-seek; the seek commits on release.
                        // Gated on the hold pan gate like every other mode, so a
                        // sideways drift during an active hold-to-seek cannot stack
                        // BOTH modes and teleport the position on release.
                        mode = if (holdGate.panStarts()) 6 else 5
                        if (mode == 6) {
                            seekAnchorPosMs = conn.positionMs.value
                            seekAnchorDurationMs = conn.durationMs.value
                        }
                    }
                }
                when (mode) {
                    2 -> {
                        gestureMode.intValue = 2
                        val startBrightness = brightnessStart ?: (
                            brightnessState.value.takeIf { it >= 0f }
                                ?: suspendCatching { bridge.systemBrightnessFraction() }.getOrDefault(0.5f)
                            ).also { brightnessStart = it }
                        val value = (startBrightness - totalDy / fullDragPx)
                            .coerceIn(0.02f, 1f)
                        gestureValue.floatValue = value
                        onBrightness(value)
                        change.consume()
                    }

                    3 -> {
                        gestureMode.intValue = 3
                        if (!volumeReady) {
                            volMax = bridge.musicStreamMaxVolume()
                            volStart = bridge.musicStreamVolume().toFloat()
                            volumeReady = true
                        }
                        val pos = (volStart - totalDy / fullDragPx * volMax)
                            .coerceIn(0f, volMax.toFloat())
                        val target = pos.roundToInt()
                        if (target != lastAppliedVolume) {
                            lastAppliedVolume = target
                            suspendCatching {
                                bridge.setMusicStreamVolume(target)
                            }
                        }
                        gestureValue.floatValue = pos / volMax
                        change.consume()
                    }

                    4 -> {
                        val svH = subtitleViewRef.value?.height
                            ?.takeIf { it > 0 }?.toFloat() ?: size.height.toFloat()
                        val startSub = subStart ?: bottomState.value.also { subStart = it }
                        val newSub = (startSub - totalDy / svH).coerceIn(0f, 0.95f)
                        onSubBottom(newSub)
                        change.consume()
                    }

                    6 -> {
                        gestureMode.intValue = 6
                        val deltaSec = clampSeekDeltaSeconds(
                            totalDx / seekFullDragPx * 90f,
                            seekAnchorPosMs, seekAnchorDurationMs
                        )
                        gestureValue.floatValue = deltaSec
                        change.consume()
                    }

                    5 -> { }
                }
                if (event.changes.all { !it.pressed }) {
                    if (mode == 6) {
                        // Commit relative to the drag-start anchor, not the release-time position.
                        val deltaSec = clampSeekDeltaSeconds(
                            totalDx / seekFullDragPx * 90f,
                            seekAnchorPosMs, seekAnchorDurationMs
                        )
                        val deltaMs = (deltaSec * 1000f).toLong()
                        if (deltaMs != 0L) conn.seekTo(seekAnchorPosMs + deltaMs)
                    }
                    gestureMode.intValue = 0
                    break
                }
            }
        }
    } finally {
        // Cancellation (e.g. locked flipped true mid-drag) must not leave the
        // brightness/volume hint stuck on screen.
        gestureMode.intValue = 0
    }
}
