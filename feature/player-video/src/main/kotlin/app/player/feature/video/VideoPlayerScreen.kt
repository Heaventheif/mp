package app.player.feature.video

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.player.ui.theme.*
import app.player.core.android.gates.PlayerMediaSnapshotProvider
import app.player.core.model.VideoPrefs
import app.player.playback.client.PlayerConnection
import app.player.playback.client.setSubtitleDelay
import app.player.playback.client.attachExternalSubtitle
import app.player.playback.client.setExternalVisible
import app.player.core.suspendCatching
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle


internal enum class BackPressOutcome { Unlock, LeavePlayer }

internal fun backPressOutcome(locked: Boolean): BackPressOutcome =
    if (locked) BackPressOutcome.Unlock else BackPressOutcome.LeavePlayer

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPlayerScreen(
    conn: PlayerConnection,
    onBack: () -> Unit,
    deps: app.player.feature.video.VideoPlayerDeps,

    onMessage: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity

    val bridge = remember(context, activity) { AndroidVideoSystemBridge(context, activity) }

    val vm: VideoPlayerViewModel = viewModel(factory = deps.viewModelFactory)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val subs by vm.subs.collectAsStateWithLifecycle()

    val title by conn.title.collectAsStateWithLifecycle()
    val isPlaying by conn.isPlaying.collectAsStateWithLifecycle()
    val durationMsState = conn.durationMs.collectAsStateWithLifecycle()
    val duration by durationMsState
    val positionMsState = conn.positionMs.collectAsStateWithLifecycle()
    val speed by conn.speed.collectAsStateWithLifecycle()
    val videoSize by conn.videoSize.collectAsStateWithLifecycle()

    val videoBackgroundAudio by vm.videoBackgroundAudio.collectAsStateWithLifecycle()

    val connectFailed by conn.connectFailed.collectAsStateWithLifecycle()

    val isConnected by conn.isConnected.collectAsStateWithLifecycle()
    val isBufferingOrIdle by conn.isBufferingOrIdle.collectAsStateWithLifecycle()
    val playbackError by conn.error.collectAsStateWithLifecycle()

    // Saveable: a rotation must not reveal hidden controls.
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }

    val sheets = rememberVideoSheetsState()
    var showMenu by remember { mutableStateOf(false) }

    val currentKey by conn.currentKey.collectAsStateWithLifecycle()
    val currentKeyNow by rememberUpdatedState(currentKey)

    DisposableEffect(vm) {
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                vm.flushPendingPrefs()
            }
        }
    }

    val subBottomState = remember { derivedStateOf { ui.subBottom } }
    val brightnessState = remember { derivedStateOf { ui.brightness } }

    fun applyDelay(requestedUs: Long) {
        // M13: wider +/-30 s bound for badly offset subtitle files.
        val us = requestedUs.coerceIn(-30_000_000L, 30_000_000L)
        vm.applyDelay(us)

        conn.launchDurable { conn.setSubtitleDelay(us) }
    }

    LaunchedEffect(currentKey) {
        val key = currentKey ?: return@LaunchedEffect

        if (conn.mediaType.value != 1) return@LaunchedEffect
        val load = vm.onMediaKeyChanged(key, conn.title.value)

        conn.setSubtitleDelay(load.delayUs)
        conn.setEmbeddedSubtitles(
            enabled = !(load.prefs.subEnabled == false && load.prefs.extSubUri == null),
            hadOverrides = true
        )

        load.prefs.extSubUri?.let { saved ->
            val ok = suspendCatching {
                conn.attachExternalSubtitle(android.net.Uri.parse(saved), announce = false)
            }.getOrDefault(false)
            // Guard on the current key: a slow parse that completes after the
            // user skipped to another track must not fail the NEW track's
            // choice (wiping its extSubUri) or hide its subtitles.
            if (currentKeyNow != key) return@let
            if (!ok) vm.onSavedExternalFailed()
            else if (load.prefs.subEnabled == false) conn.setExternalVisible(false)
        }

        if (load.autoSubtitle != null && currentKeyNow == key && vm.subs.value.extSubUri == null) {
            conn.attachExternalSubtitle(load.autoSubtitle.first, load.autoSubtitle.second, announce = false)
        }
    }

    val tracksNow by conn.currentTracks.collectAsStateWithLifecycle()
    LaunchedEffect(ui.loadedKey, tracksNow) {
        val key = ui.loadedKey ?: return@LaunchedEffect
        if (!vm.trackApplyGate(key)) return@LaunchedEffect
        val wanted = vm.wantedSubTrack() ?: run { vm.markTrackApplied(); return@LaunchedEffect }
        if (conn.selectSubtitleTrackByKey(wanted)) {
            vm.markTrackApplied()
        }
    }

    LaunchedEffect(conn) {
        conn.durableChoiceEvents.collect { (k, durable) ->
            vm.onDurableChoicePersisted(k, durable)
        }
    }

    LaunchedEffect(ui.userBottom) {
        val v = ui.userBottom ?: return@LaunchedEffect
        vm.debouncedSetLastSubBottom(v)
    }

    LaunchedEffect(
        ui.subBottom, ui.rotateMode, ui.aspectMode, ui.brightness,
        subs.subEnabled, subs.subDelayPerVideo,
        subs.extSubUri, subs.subTrack
    ) {
        val key = currentKey
        if (key != null && ui.loadedKey == key) {
            val current = VideoPrefs(
                subBottom = ui.subBottom, rotate = ui.rotateMode, aspect = ui.aspectMode,
                brightness = ui.brightness,
                subEnabled = subs.subEnabled, subDelayUs = subs.subDelayPerVideo,
                extSubUri = subs.extSubUri, subTrack = subs.subTrack
            )

            // Normalized baseline: ignore deprecated delayUs and the auto-filled default subBottom.
            @Suppress("DEPRECATION")
            val baseline = ui.loadedPrefs?.let { lp ->
                lp.copy(
                    delayUs = 0L,
                    modifiedAt = 0L,
                    subBottom = if (lp.subBottom == null && ui.userBottom == null) ui.subBottom
                    else lp.subBottom
                )
            }
            if (current != baseline) {

                vm.offerAutoSave(key, current)
            }
        }
    }

    val subtitleStyle by vm.globalSubtitleStyle.collectAsStateWithLifecycle()

    var boxTopInWindow by remember { mutableFloatStateOf(0f) }

    val subtitleViewRef = remember { mutableStateOf<OutlineSubtitleView?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val bottomState = remember { mutableFloatStateOf(0f) }
    SubtitleBottomTracker(
        subBottom = subBottomState,
        boxSize = boxSize,
        videoSize = videoSize,
        aspectMode = ui.aspectMode,
        out = bottomState
    )
    val hasCuesState = SubtitleOverlaySync(conn, subtitleViewRef)

    val anySheetOpen = sheets.subs || sheets.online || sheets.audio || sheets.delay || sheets.style ||
            sheets.speed || sheets.aspect || sheets.rotate || sheets.info || showMenu

    val anySheetOpenState = rememberUpdatedState(anySheetOpen)
    val lockedState = rememberUpdatedState(locked)

    // A1-D1: true while the seek bar is being scrubbed; the auto-hide timer must
    // not fire mid-drag (it would dispose the bar and silently cancel the seek).
    var seekDragging by remember { mutableStateOf(false) }
    val seekDraggingState = rememberUpdatedState(seekDragging)

    LaunchedEffect(controlsVisible, locked, anySheetOpen, seekDragging) {
        if (controlsVisible && !locked && !anySheetOpen && !seekDraggingState.value) {
            delay(3000)
            // Re-check: a drag may have started during the delay window.
            if (!seekDraggingState.value) controlsVisible = false
        }
    }

    val view = LocalView.current

    ImmersiveSystemBarsEffect(
        bridge, controlsVisible, anySheetOpen, isPlaying,
        anySheetOpenState, lockedState,
        onControlsVisibility = { controlsVisible = it }
    )
    KeepScreenOnEffect(view, isPlaying)
    ScreenOffPauseEffect(context, conn, videoBackgroundAudio)
    OrientationEffect(bridge, ui.rotateMode)
    BrightnessEffect(bridge, brightnessState)

    VideoActiveEffect(deps.videoSession)

    val leavePlayer = {
        // H7: stop only on an explicit false; null (not yet loaded) must not kill playback.
        if (videoBackgroundAudio == false) conn.stopPlayback()
        onBack()
    }

    BackHandler {
        when (backPressOutcome(locked)) {
            BackPressOutcome.Unlock -> {

                locked = false
                controlsVisible = true
            }
            BackPressOutcome.LeavePlayer -> leavePlayer()
        }
    }

    val enterFloating = {
        if (!app.player.feature.video.floating.FloatingVideoService.hasPermission(context)) {
            app.player.feature.video.floating.FloatingVideoService.requestPermission(context)
        } else {
            val screenRatio = if (boxSize.width > 0 && boxSize.height > 0) {
                maxOf(boxSize.width, boxSize.height).toFloat() / minOf(boxSize.width, boxSize.height)
            } else 16f / 9f
            val frameAspect = when (ui.aspectMode) {
                1, 2 -> if (boxSize.height > 0) boxSize.width.toFloat() / boxSize.height else screenRatio
                else -> app.player.feature.video.floating.FloatingGeometry.windowAspect(
                    ui.aspectMode, videoSize?.aspectRatio ?: (16f / 9f), screenRatio
                )
            }
            val bottom = app.player.feature.video.floating.FloatingGeometry.frameBottom(
                bottomState.floatValue, boxSize.width, boxSize.height, frameAspect
            )
            if (app.player.feature.video.floating.FloatingVideoService.start(
                    context, deps.floating, bottom, ui.aspectMode, screenRatio
                )
            ) {
                activity?.moveTaskToBack(true)
            }
        }
    }

    val holdMode = remember { mutableIntStateOf(0) }
    val holdSpeedSetting by vm.holdSpeed.collectAsStateWithLifecycle()
    val holdSpeedState = rememberUpdatedState(holdSpeedSetting)
    val seekStepSetting by vm.seekStepSeconds.collectAsStateWithLifecycle()
    val seekStepState = rememberUpdatedState(seekStepSetting)
    val gestureMode = remember { mutableIntStateOf(0) }
    val gestureValue = remember { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { boxSize = it }
            .onGloballyPositioned { boxTopInWindow = it.positionInWindow().y },
        contentAlignment = Alignment.Center
    ) {

            VideoSurface(conn = conn, aspectMode = ui.aspectMode)

            SubtitleOverlayLayer(
                videoSize = videoSize,
                boxSize = boxSize,
                subtitleStyle = subtitleStyle,
                bottomState = bottomState,
                subtitleViewRef = subtitleViewRef
            )

            val holdPanGate = remember { HoldPanGate() }
            // Focusable so hardware/TV keyboard events actually reach the
            // preview key handler instead of dying as dead code on an
            // unfocusable Box.
            val keyboardFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(anySheetOpen) {
                if (!anySheetOpen) keyboardFocusRequester.requestFocus()
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(keyboardFocusRequester)
                    .focusable()
                    // U4: hardware/TV keyboard shortcuts: Space toggles playback,
                    // arrow keys seek by the double-tap step (10 s).
                    .onPreviewKeyEvent { event ->
                        if (event.type != androidx.compose.ui.input.key.KeyEventType.KeyDown ||
                            locked
                        ) return@onPreviewKeyEvent false
                        when (event.key) {
                            androidx.compose.ui.input.key.Key.Spacebar -> {
                                conn.togglePlayPause()
                                controlsVisible = true
                                true
                            }
                            androidx.compose.ui.input.key.Key.DirectionLeft -> {
                                conn.seekBy(-seekStepState.value * 1_000L); true
                            }
                            androidx.compose.ui.input.key.Key.DirectionRight -> {
                                conn.seekBy(seekStepState.value * 1_000L); true
                            }
                            else -> false
                        }
                    }
                    .videoTapGestures(
                        locked = locked,
                        mediaKey = currentKey,
                        conn = conn,
                        holdSpeedState = holdSpeedState,
                        seekStepState = seekStepState,
                        holdMode = holdMode,
                        holdGate = holdPanGate,
                        onToggleControls = { controlsVisible = !controlsVisible }
                    )
                    .videoPanGestures(
                        locked = locked,
                        // A1-D2: keyed to the media key so an in-progress brightness/
                        // volume/subtitle drag is cancelled when the item changes and
                        // can never persist gesture values onto the NEW item's prefs.
                        mediaKey = currentKey,
                        conn = conn,
                        bridge = bridge,
                        subtitleViewRef = subtitleViewRef,
                        bottomState = bottomState,
                        hasCuesState = hasCuesState,
                        brightnessState = brightnessState,
                        boxTopInWindow = boxTopInWindow,
                        gestureMode = gestureMode,
                        gestureValue = gestureValue,
                        holdGate = holdPanGate,
                        onBrightness = { vm.setBrightness(it) },
                        onSubBottom = { vm.setSubBottom(it); vm.setUserBottom(it) }
                    )
            )

            GestureHints(holdMode, gestureMode, gestureValue, holdSpeedState, positionMsState, durationMsState)

            val playerStarting = (!isConnected || isBufferingOrIdle) && !connectFailed &&
                playbackError == null
            if (playerStarting) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                )
            }

            if (locked) {
                VideoLockLayer(
                    onUnlock = { locked = false },
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }

            // U3: controls fade in/out instead of popping abruptly.
            AnimatedVisibility(
                visible = controlsVisible && !locked,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(180))
            ) {
                Column(Modifier.fillMaxSize()) {

                    VideoTopBar(
                        title = title,
                        showMenu = showMenu,
                        onShowMenu = { showMenu = it },
                        speedValue = speed,
                        videoBackgroundAudio = videoBackgroundAudio == true,
                        onBack = leavePlayer,
                        onToggleVideoBackgroundAudio = {
                            vm.setVideoBackgroundAudio(videoBackgroundAudio != true)
                        },
                        onEnterFloating = { enterFloating() },
                        onLock = { locked = true; controlsVisible = true },
                        onOpenSheet = { it(sheets) }
                    )

                    Spacer(Modifier.weight(1f))

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        VideoControlsBar(
                            conn = conn,
                            onSeekDraggingChange = { seekDragging = it }
                        )
                    }
                }
            }
        }

    val onlineSessionFor: (String, String) -> OnlineSubtitleController = remember(deps, conn, vm) {
        { videoKey, videoName ->
            vm.onlineSessionFor(videoKey) { scope ->
                deps.onlineSubtitleFeature.newController(
                    videoKey = videoKey,
                    videoName = videoName,
                    playerSnapshot = PlayerMediaSnapshotProvider { conn.mediaSnapshot() },
                    scope = scope
                )
            }
        }
    }

    VideoSheetsHost(
        state = sheets,
        conn = conn,
        title = title,
        speed = speed,
        durationMs = duration,
        subtitleStyle = subtitleStyle,
        delayUs = subs.delayUs,
        aspectMode = ui.aspectMode,
        rotateMode = ui.rotateMode,
        onApplyDelay = { applyDelay(it) },
        onSetAspect = { vm.setAspect(it) },
        onSetRotate = { vm.setRotate(it) },
        onlineSessionFor = onlineSessionFor,
        releaseOnlineSession = vm::releaseOnlineSession,
        clearOnlineSessions = vm::clearOnlineSessions,
        onSetDefaultSpeed = { value -> vm.setDefaultSpeed(value) },
        onSubEnabledChanged = { vm.setSubEnabled(it) },

        onSubTrackPicked = { vm.onEmbeddedTrackPicked(it) },

        onSubAttached = { vm.onExternalSubAttached() },
        onStyleChange = { vm.setSubtitleStyle(it) },

        onMessage = onMessage
    )
}
