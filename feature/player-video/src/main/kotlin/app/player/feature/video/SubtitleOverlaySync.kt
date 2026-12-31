package app.player.feature.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.IntSize
import app.player.playback.client.PlayerVideoSize
import app.player.playback.client.SubtitleCue
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun SubtitleOverlaySync(
    conn: PlayerConnection,
    subtitleViewRef: MutableState<OutlineSubtitleView?>
): State<Boolean> {

    val controllerBridge = conn.bridge

    val hasCues = remember { mutableStateOf(false) }

    val lastCues = remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }

    val lastExternalCues = remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }

    val externalSubs by conn.externalSubs.collectAsStateWithLifecycle()
    val externalVisible by conn.externalVisible.collectAsStateWithLifecycle()
    val subDelayUs by conn.subDelayUs.collectAsStateWithLifecycle()
    val isConnected by conn.isConnected.collectAsStateWithLifecycle()

    // Keyed on externalSubs presence too: when an external subtitle is cleared, this
    // effect restarts and immediately re-collects the current StateFlow value, restoring
    // the active embedded cue instead of waiting for the next cue transition.
    LaunchedEffect(controllerBridge, externalSubs != null) {
        if (externalSubs != null) return@LaunchedEffect
        controllerBridge.cues.collect { cues ->
            if (conn.externalSubs.value != null) return@collect
            hasCues.value = cues.isNotEmpty()
            lastCues.value = cues
            subtitleViewRef.value?.setCues(cues)
        }
    }

    LaunchedEffect(subtitleViewRef.value) {
        val v = subtitleViewRef.value ?: return@LaunchedEffect
        v.setCues(
            cuesOnViewAttach(
                externalSubsActive = conn.externalSubs.value != null,
                externalVisible = conn.externalVisible.value,
                lastCues = lastCues.value,
                lastExternalCues = lastExternalCues.value
            )
        )
    }

    LaunchedEffect(externalSubs, externalVisible, subDelayUs, isConnected) {
        if (!subtitleSyncLoopActive(
                externalSubsAttached = externalSubs != null,
                externalVisible = externalVisible,
                isConnected = isConnected
            )
        ) {

            if (externalSubs != null && !externalVisible) {
                hasCues.value = false
                lastExternalCues.value = emptyList()
                subtitleViewRef.value?.setCues(emptyList())
            }
            return@LaunchedEffect
        }

        runExternalSubtitleLoop(
            conn, subDelayUs,
            onEntriesPresent = { hasCues.value = it },
            onCues = {
                lastExternalCues.value = it
                subtitleViewRef.value?.setCues(it)
            }
        )
    }

    // Clear only on full disposal; a restarting effect would race with restored embedded cues.
    DisposableEffect(Unit) {
        onDispose { subtitleViewRef.value?.setCues(emptyList()) }
    }
    return hasCues
}

internal fun subtitleSyncLoopActive(
    externalSubsAttached: Boolean,
    externalVisible: Boolean,
    isConnected: Boolean
): Boolean = externalSubsAttached && externalVisible && isConnected

internal fun cuesOnViewAttach(
    externalSubsActive: Boolean,
    externalVisible: Boolean,
    lastCues: List<SubtitleCue>,
    lastExternalCues: List<SubtitleCue>
): List<SubtitleCue> =
    if (externalSubsActive && externalVisible) lastExternalCues else lastCues

/** Default distance of the subtitle from the bottom of the video frame. */
internal const val DEFAULT_SUB_BOTTOM = 0.08f

internal fun subtitleFrameHeight(boxSize: IntSize, videoRatio: Float): Float =
    minOf(boxSize.height.toFloat(), boxSize.width / videoRatio)

internal fun defaultSubtitleBottom(
    boxSize: IntSize,
    defaultBottomFraction: Float,
    videoSize: PlayerVideoSize?,
    aspectMode: Int,
    inPip: Boolean
): Float {
    val boxH = boxSize.height.toFloat()
    val boxW = boxSize.width.toFloat()
    if (boxH <= 0f || boxW <= 0f) return defaultBottomFraction
    val vr = videoSize?.aspectRatio ?: (16f / 9f)
    val frameH = when {
        inPip || aspectMode == 1 || aspectMode == 2 -> boxH
        aspectMode == 3 -> minOf(boxH, boxW * 3f / 4f)
        else -> minOf(boxH, boxW / vr)
    }
    val gapBelow = (boxH - frameH) / 2f
    return ((gapBelow + defaultBottomFraction * frameH) / boxH).coerceIn(0f, 0.95f)
}

/** External-subtitle timing loop, shared by the full-screen player and the floating window. */
internal suspend fun runExternalSubtitleLoop(
    conn: PlayerConnection,
    subDelayUs: Long,
    onCues: (List<SubtitleCue>) -> Unit,
    onEntriesPresent: (Boolean) -> Unit = {}
): Unit = coroutineScope {
    val controllerBridge = conn.bridge
    val wake = Channel<Unit>(capacity = 1)

    launch { conn.isPlaying.collect { if (it) wake.trySend(Unit) } }
    launch { conn.positionMs.collect { wake.trySend(Unit) } }
    try {
        var last: List<String>? = null
        while (true) {

            val posAdjusted = controllerBridge.currentPositionMs() - subDelayUs / 1000
            val entries = conn.externalSubtitleEntriesAt(posAdjusted)
            if (entries != last) {
                last = entries
                onEntriesPresent(entries.isNotEmpty())

                // One SubtitleCue per active entry: a top-aligned {\an8} sign
                // keeps its placement instead of moving bottom dialogue too.
                val cues = entries.map { SubtitleCue(text = it) }
                onCues(cues)
            }
            if (controllerBridge.isPlayingNow()) {
                // Sleep until the next cue start/end transition instead of
                // polling every 100 ms; position/state flows wake us early
                // on seek, pause, delay or speed changes.
                val next = conn.externalSubtitleNextBoundaryMs(posAdjusted)
                val speed = conn.speed.value.takeIf { it > 0f } ?: 1f
                val waitMs = if (next != null) {
                    ((next - posAdjusted) / speed).toLong().coerceIn(10L, 400L)
                } else {
                    400L
                }
                withTimeoutOrNull(waitMs) { wake.receive() }
            } else {

                wake.receive()
            }
        }
    } finally {
        wake.close()
    }
}
