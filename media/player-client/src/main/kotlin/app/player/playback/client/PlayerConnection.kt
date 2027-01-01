package app.player.playback.client

import app.player.core.suspendCatching

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommand
import app.player.core.model.UiMedia
import app.player.core.model.MediaType
import app.player.core.model.Pitch
import app.player.core.model.RepeatMode

import app.player.core.log.AppLogger
import app.player.core.model.CharsetDetector

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PlayerConnection(
    context: Context,

    tokenFactory: (Context) -> SessionToken,

    private val settings: app.player.domain.PlaybackSettingsRepository,
    private val audioFx: app.player.domain.AudioFxRepository,
    private val playbackStateRepo: app.player.domain.PlaybackStateRepository,

    private val durableSubs: app.player.domain.DurableSubtitleRepository,

    private val charsetDetector: CharsetDetector? = null,

    // D-23: durable external-subtitle results are handed to the app-scoped
    // persistence coordinator here; PlayerConnection never writes video_prefs itself.
    private val durableResultSink: (suspend (key: String, uri: String?) -> Unit)? = null,

    // H4: when provided (AppContainer.appScope), the externalChoice persistence
    // consumer runs app-scoped and survives release(); the choice channel is
    // closed on release so buffered items still drain. Null keeps the legacy
    // connection-scoped collector for direct constructions (tests).
    private val durableChoiceScope: kotlinx.coroutines.CoroutineScope? = null,

    private val log: AppLogger = app.player.core.log.NoopAppLogger,

    private val initialSubDelays: suspend (List<String>) -> Map<String, Long> = { emptyMap() }
) {

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val connector = ControllerConnector(
        context,
        tokenFactory,
        onDisconnected = { c -> handleControllerDisconnected(c) },
        onStaleDisconnected = { c -> handleStaleControllerDisconnected(c) }
    )

    private val appContext = context.applicationContext

    internal val controller: MediaController? get() = connector.controller

    internal val _controllerFlow = MutableStateFlow<MediaController?>(null)
    internal val controllerFlow: StateFlow<MediaController?> = _controllerFlow

    val connectFailed: StateFlow<Boolean> get() = connector.connectFailed

    val isConnected: StateFlow<Boolean> get() = _connected

    val controllerReady: Boolean get() = connector.controller != null

    private val _playStartFailed = MutableStateFlow(false)
    val playStartFailed: StateFlow<Boolean> = _playStartFailed

    private val _videoOpenPending = MutableStateFlow(false)

    /**
     * True from a video play request until the player screen clears it (or a
     * short grace period ends). The shell must not auto-stop a video item on
     * another screen while navigation to Screen.VideoPlayer is still in flight.
     */
    val videoOpenPending: StateFlow<Boolean> = _videoOpenPending

    fun clearVideoOpenPending() {
        _videoOpenPending.value = false
    }

    private val _connected = MutableStateFlow(false)

    fun clearPlayStartFailed() {
        _playStartFailed.value = false
    }

    val unsupported: StateFlow<UnsupportedFormat?> get() = mirror.unsupported

    fun clearUnsupported() = mirror.clearUnsupported()

    val isPlaying: StateFlow<Boolean> get() = mirror.isPlaying
    val hasItem: StateFlow<Boolean> get() = mirror.hasItem
    val title: StateFlow<String?> get() = mirror.title
    val artist: StateFlow<String?> get() = mirror.artist
    val mediaType: StateFlow<Int> get() = mirror.mediaType
    val positionMs: StateFlow<Long> get() = mirror.positionMs
    val durationMs: StateFlow<Long> get() = mirror.durationMs
    val speed: StateFlow<Float> get() = mirror.speed
    val currentKey: StateFlow<String?> get() = mirror.currentKey
    val currentTracks: StateFlow<List<MediaTrackGroup>?> get() = mirror.currentTracks
    val videoSize: StateFlow<PlayerVideoSize?> get() = mirror.videoSize

    val isEnded: StateFlow<Boolean> get() = mirror.isEnded
    val isBufferingOrIdle: StateFlow<Boolean> get() = mirror.isBufferingOrIdle

    val repeatMode: StateFlow<RepeatMode> get() = mirror.repeatMode
    val shuffle: StateFlow<Boolean> get() = mirror.shuffle

    val error: StateFlow<PlaybackError?> get() = mirror.error

    internal val subtitles = SubtitleOverlayController(
        appContext, scope, { connector.controller }, { awaitReadyOrNull() }, charsetDetector
    )

    val externalSubs: StateFlow<List<SubtitleTextEntry>?> get() = subtitles.externalSubs
    val externalName: StateFlow<String?> get() = subtitles.externalName
    val externalVisible: StateFlow<Boolean> get() = subtitles.externalVisible
    val subDelayUs: StateFlow<Long> get() = subtitles.subDelayUs

    private val _durableChoiceEvents = Channel<Pair<String, String?>>(Channel.BUFFERED)
    val durableChoiceEvents: Flow<Pair<String, String?>> = _durableChoiceEvents.receiveAsFlow()

    init {
        if (durableChoiceScope != null) {
            ExternalSubtitleChoicePersister(
                appContext, durableSubs, ::resolveKey, durableResultSink, log, durableChoiceScope
            ).consumeFrom(subtitles.externalChoice) { resolvedKey, result ->
                _durableChoiceEvents.trySend(resolvedKey to result)
            }
        }
    }

    internal val mirror = PlayerStateMirror(
        scope,
        controller = { connector.controller },
        onItemKeyChanged = { key, delayUs -> subtitles.clearIfNotCurrent(key, delayUs) }
    )

    private val holdScopeOwner = HoldScopeOwner()

    internal val holdSeek = HoldSeekController(
        scope,
        controller = { connector.controller },
        connectionReady = { _connected.value },
        holdScopeOwner = holdScopeOwner
    )

    internal val queue = PlayerQueueController(
        appContext, settings, playbackStateRepo, scope,
        log = log,
        controller = { connector.controller },
        awaitReadyOrNull = { awaitReadyOrNull() },
        currentKey = { mirror.currentKey.value },
        onPlayStartFailed = { _playStartFailed.value = true },
        onKeyRemapped = { o, n ->
            recordKeyRemap(o, n)
            subtitles.remapKey(o, n)
        },
        initialSubDelays = initialSubDelays
    )

    private val _pitch = MutableStateFlow(1f)

    val effectivePitch: StateFlow<Float> get() = _pitch

    @Volatile
    private var released = false

    private val reconnectBudget = ReconnectBudget()

    private val settingsJobs = mutableListOf<kotlinx.coroutines.Job>()

    val bridge: PlayerSurfaceBinder = PlayerSurfaceBinder({ connector.controller })

    private val keyRemapLock = Any()
    private val keyRemaps = HashMap<String, String>()

    internal fun recordKeyRemap(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        synchronized(keyRemapLock) {
            val resolvedOld = resolveKeyLocked(oldKey)
            if (resolvedOld == newKey) return
            if (resolveKeyLocked(newKey) == resolvedOld) {
                val aliases = keyRemaps.keys.filter { resolveKeyLocked(it) == resolvedOld }
                for (alias in aliases) keyRemaps[alias] = newKey
                if (keyRemaps[newKey] == newKey) keyRemaps.remove(newKey)
            }
            keyRemaps[resolvedOld] = newKey
        }
    }

    internal fun resolveKey(key: String): String = synchronized(keyRemapLock) {
        resolveKeyLocked(key)
    }

    private fun resolveKeyLocked(key: String): String {
        var cur = key
        var guard = 0
        while (true) {
            val next = keyRemaps[cur] ?: return cur
            cur = next
            if (++guard > 64) return cur
        }
    }

    private fun handleStaleControllerDisconnected(c: MediaController) {
        // Only detach the old instance; shared state belongs to the current controller.
        runCatching { c.removeListener(mirror.listener) }
        bridge.onDisconnected(c)
    }

    private fun handleControllerDisconnected(c: MediaController) {
        synchronized(this) {
            // Client state may already belong to a replacement controller: only detach `c`.
            val published = connector.controller
            val shown = _controllerFlow.value
            if ((published != null && published !== c) || (shown != null && shown !== c)) {
                handleStaleControllerDisconnected(c)
                return
            }
            runCatching { c.removeListener(mirror.listener) }
            mirror.stopPolling()
            settingsJobs.forEach { it.cancel() }
            settingsJobs.clear()
            _controllerFlow.value = null
            _connected.value = false
            bridge.onDisconnected(c)
            if (!released) {
                mirror.onControllerLost()
                log.warn(TAG, "media controller disconnected; reconnecting")
                scheduleReconnect()
            }
        }
    }

    private fun scheduleReconnect() {
        if (!reconnectBudget.tryAcquire(SystemClock.elapsedRealtime())) {
            connector.markFailed()
            return
        }
        scope.launch {
            delay(RECONNECT_DELAY_MS)
            if (!released) retryConnect()
        }
    }

    suspend fun connect() {

        val connectStart = SystemClock.elapsedRealtime()

        val c = connector.connect()

        synchronized(this) {
            if (released || connector.controller !== c) return
            if (_controllerFlow.value === c) return
        }
        suspendCatching { SessionCommands.endHold(c, applyPlayState = false) }

        synchronized(this) {

            if (released || connector.controller !== c) return
            if (_controllerFlow.value === c) return
            _controllerFlow.value = c

            c.addListener(mirror.listener)
            bridge.onConnected(c)

            _connected.value = true
            mirror.syncInitial(c)

            settingsJobs.forEach { it.cancel() }
            settingsJobs.clear()

            settingsJobs += scope.launch {
                settings.repeatMode.collect { mode ->
                    if (c.repeatMode != mode.code) suspendCatching { c.repeatMode = mode.code }
                }
            }
            settingsJobs += scope.launch {
                settings.shuffle.collect { s ->
                    if (c.shuffleModeEnabled != s) suspendCatching { c.shuffleModeEnabled = s }
                }
            }
            settingsJobs += scope.launch {
                audioFx.flow.collect { st ->

                    _pitch.value = st.effectivePitch
                }
            }

            // H4: when no app scope was provided, keep the legacy
            // connection-scoped persistence consumer (direct constructions/tests).
            if (durableChoiceScope == null) {
                settingsJobs += scope.launch {
                    subtitles.externalChoice.collect { (k, uri) ->
                        val (resolvedKey, result) = withContext(NonCancellable) {
                            if (uri == null) {
                                val key = resolveKey(k)
                                durableSubs.releaseFor(key)
                                key to null
                            } else {
                                persistExternalSubtitleChoiceResolved(
                                    appContext, durableSubs, k, uri, log, keyResolver = ::resolveKey
                                )
                            }
                        }

                        _durableChoiceEvents.trySend(resolvedKey to result)
                        // Screen-independent persistence of the choice (RISK-6 / D-23).
                        durableResultSink?.let { sink ->
                            suspendCatching { withContext(NonCancellable) { sink(resolvedKey, result) } }
                                .onFailure { log.warn("PlaybackDiag", "durable subtitle choice persistence failed", it) }
                        }
                    }
                }
            }

            mirror.restartPoll()
        }
        log.debug(
            "PlaybackDiag",
            "controller connected in " + (SystemClock.elapsedRealtime() - connectStart) + "ms"
        )
    }

    fun retryConnect() {
        if (!connector.canRetry()) return
        scope.launch { suspendCatching { connect() } }
    }

    fun launchDurable(block: suspend () -> Unit): Job? {
        if (released) return null
        return scope.launch { block() }
    }

    fun sendSessionCommand(action: String) {
        if (released) return
        scope.launch {
            // Bounded wait: a stale pause must never fire minutes later on reconnect.
            val c = withTimeoutOrNull(2_000) { controllerFlow.first { it != null } } ?: return@launch
            suspendCatching {
                c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY)
            }
        }
    }

    /** Clears the native pitch-engine crash marker and retries the load (H8-2). */
    fun retryNativeVoiceEngine() {
        sendSessionCommand(SessionContract.ACTION_RETRY_NATIVE_PITCH)
    }

    fun setUiVisible(visible: Boolean) {
        mirror.setUiVisible(visible)
    }

    fun release() {

        synchronized(this) {
            released = true
            mirror.stopPolling()
            holdSeek.cancelAll()
            settingsJobs.forEach { it.cancel() }
            settingsJobs.clear()
            // Close the choice channel so the app-scoped persistence consumer
            // drains every buffered choice before its collector completes (H4).
            subtitles.closeChoices()
        }

        controller?.let { c -> suspendCatching { bridge.onDisconnected(c) } }
        connector.release(mirror.listener)
        _controllerFlow.value = null
        _connected.value = false
        _videoOpenPending.value = false
        synchronized(keyRemapLock) { keyRemaps.clear() }
        scope.cancel()
    }

    private suspend fun awaitReadyOrNull(): MediaController? =
        connector.awaitReadyOrNull()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun onItemRenamed(oldKey: String, updated: UiMedia) =
        launchDurable { queue.onItemRenamed(oldKey, updated) }

    fun removeQueuedItem(key: String) = launchDurable { queue.removeQueuedItem(key) }

    fun clearError() {
        mirror.clearError()
    }

    suspend fun playItems(
        items: List<UiMedia>,
        index: Int,
        contextTag: String,
        startOver: Boolean = false
    ): Boolean = openingVideo(items.getOrNull(index)?.type == MediaType.VIDEO) {
        queue.playItems(items, index, contextTag, startOver)
    }

    suspend fun playNext(entity: UiMedia) = queue.playNext(entity)

    suspend fun playSingle(uri: Uri, name: String, type: Int): Boolean =
        openingVideo(type == MediaType.VIDEO.code) { queue.playSingle(uri, name, type) }

    // Marks a video request before the queue lands: PlayerStateMirror exposes
    // hasItem/mediaType=video while the caller still awaits navigation.
    private suspend fun openingVideo(isVideo: Boolean, open: suspend () -> Boolean): Boolean {
        if (isVideo) _videoOpenPending.value = true
        val ok = open()
        if (!ok) _videoOpenPending.value = false
        return ok
    }

    private fun runWithController(command: (MediaController) -> Unit) {
        val c = controller
        if (c != null) {
            command(c)
            return
        }
        scope.launch { awaitReadyOrNull()?.let(command) }
    }

    fun togglePlayPause() {
        runWithController { it.togglePlayPause() }
    }

    fun next() {
        runWithController { it.seekToNext() }
    }

    fun previous() {
        runWithController { it.seekToPrevious() }
    }

    fun seekTo(positionMs: Long) {
        runWithController { it.seekTo(positionMs.coerceAtLeast(0)) }
    }

    fun seekBy(deltaMs: Long) {
        runWithController { c -> c.seekTo((c.currentPosition + deltaMs).coerceAtLeast(0)) }
    }

    fun setRepeatMode(mode: RepeatMode) {

        runWithController { c ->
            c.repeatMode = mode.code
            // A failed preference write must not crash the connection scope.
            scope.launch { suspendCatching { settings.setRepeatMode(mode) } }
        }
    }

    fun toggleShuffle() {

        runWithController { c ->
            val value = !c.shuffleModeEnabled
            c.shuffleModeEnabled = value
            scope.launch { suspendCatching { settings.setShuffle(value) } }
        }
    }

    fun setPitch(pitch: Float) {
        val p = Pitch.clamp(pitch)
        setPitchLive(p)
        // Live DSP update straight away (M4); the DataStore write stays debounced
        // inside AudioFxRepository.postPitch.
        audioFx.postPitch(p)
    }

    /**
     * Live DSP-only pitch update (no persistence write). Used by AudioFxViewModel,
     * which owns the store write through persist(), so the two writers never race.
     */
    fun setPitchLive(pitch: Float) {
        val p = Pitch.clamp(pitch)
        _pitch.value = p
        runWithController { c ->
            scope.launch { suspendCatching { SessionCommands.setPitch(c, p) } }
        }
    }

    fun play() {
        runWithController { it.play() }
    }

    fun setSpeed(speed: Float) {

        runWithController { c ->
            holdSeek.onSpeedRequest(c, speed)
        }
    }

    fun stopPlayback() = queue.stopPlayback()

    suspend fun equalizerInfo(): Bundle? {
        val c = controller ?: return null
        return SessionCommands.equalizerInfo(c)
    }

    suspend fun awaitConnected() {
        _controllerFlow.first { it != null }
    }

    fun pause() {
        runWithController { it.pause() }
    }

    fun startHold(forward: Boolean, speed: Float): HoldPlayback? =
        holdSeek.startHold(forward, speed)

    fun setEmbeddedSubtitles(enabled: Boolean, hadOverrides: Boolean = false) {
        val c = controller ?: return
        suspendCatching {
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                .apply { if (hadOverrides) clearOverridesOfType(C.TRACK_TYPE_TEXT) }
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
                .build()
        }
    }

    fun selectAudioTrack(groupId: Int, trackId: Int) {
        val c = controller ?: return
        val g = c.currentTracks.groups.getOrNull(groupId) ?: return

        if (g.type != C.TRACK_TYPE_AUDIO) return
        suspendCatching {
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(
                    TrackSelectionOverride(g.mediaTrackGroup, trackId)
                )
                .build()
        }
    }

    fun selectSubtitleTrack(groupId: Int, trackId: Int) {
        val c = controller ?: return
        val g = c.currentTracks.groups.getOrNull(groupId) ?: return

        if (g.type != C.TRACK_TYPE_TEXT) return
        suspendCatching {
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(
                    TrackSelectionOverride(g.mediaTrackGroup, trackId)
                )
                .build()
        }
    }

    fun selectSubtitleTrackByKey(key: String): Boolean {
        val c = controller ?: return false
        for (g in c.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (subtitleTrackKey(f.language, f.label, i) == key ||
                    subtitleTrackKey(f.language, f.label) == key
                ) {
                    selectSubtitleTrack(c.currentTracks.groups.indexOf(g), i)
                    return true
                }
            }
        }
        return false
    }

    /** Simultaneous external cues as separate entries so each keeps its own {\anN}. */
    fun externalSubtitleEntriesAt(posMs: Long): List<String> =
        subtitles.activeExternalEntriesAt(posMs)

    fun externalSubtitleNextBoundaryMs(posMs: Long): Long? =
        subtitles.nextExternalBoundaryMs(posMs)

    fun mediaSnapshot(): app.player.core.model.PlayerMediaSnapshot? {
        val c = controller ?: return null
        val audio = linkedSetOf<String>()
        val subs = linkedSetOf<String>()
        var videoWidth: Int? = null
        var videoHeight: Int? = null
        var fps: Float? = null
        var videoMime: String? = null

        for (g in c.currentTracks.groups) {
            if (g.length == 0) continue
            val selected = (0 until g.length).firstOrNull { g.isTrackSelected(it) }
            val f = g.getTrackFormat(selected ?: 0)
            val languages = (0 until g.length).mapNotNull { i ->
                g.getTrackFormat(i).language?.trim()?.lowercase()
                    ?.takeIf { it.isNotEmpty() && it != "und" }
            }
            when (g.type) {
                C.TRACK_TYPE_VIDEO -> if (videoWidth == null || selected != null) {
                    videoWidth = f.width.takeIf { it > 0 }
                    videoHeight = f.height.takeIf { it > 0 }
                    fps = f.frameRate.takeIf { it > 0f }
                    videoMime = f.sampleMimeType
                }
                C.TRACK_TYPE_AUDIO -> audio.addAll(languages)
                C.TRACK_TYPE_TEXT -> subs.addAll(languages)
            }
        }
        val size = mirror.videoSize.value
        return app.player.core.model.PlayerMediaSnapshot(
            durationMs = c.duration.takeIf { it > 0 },
            width = videoWidth ?: size?.width,
            height = videoHeight ?: size?.height,
            fps = fps,
            videoMimeType = videoMime,
            audioLangs = audio.toList(),
            embeddedSubLangs = subs.toList()
        )
    }

    private companion object {
        private const val RECONNECT_DELAY_MS = 1_000L
        const val TAG = "PlayerConn"
    }
}
