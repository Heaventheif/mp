package app.player.feature.video

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.player.core.model.SubtitleStyle
import app.player.core.model.VideoPrefs
import app.player.core.suspendCatching
import app.player.domain.AutoSubtitleFinder
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class VideoPlayerViewModel(

    private val playbackSettings: PlaybackSettingsRepository,
    private val subtitleSettings: SubtitleSettingsRepository,
    private val videoPrefs: VideoPreferencesRepository,

    // D-23: app-scoped persistence coordinator; the ONLY full-row writer for video_prefs.
    private val videoPrefsPersistence: VideoPrefsPersistence,

    private val appScope: CoroutineScope,

    private val autoSubtitleFinder: AutoSubtitleFinder,

    private val log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger
) : ViewModel() {

    data class VideoPlayerUiState(
        val loadedKey: String? = null,
        val loadedPrefs: VideoPrefs? = null,
        val aspectMode: Int = 3,
        // M12: AUTO default so a widescreen video is not forced portrait before
        // per-video preferences load.
        val rotateMode: Int = 0,
        val brightness: Float = -1f,
        val subBottom: Float? = null,
        val userBottom: Float? = null
    )

    private val _subs = MutableStateFlow(VideoSubtitleUiState())
    val subs: StateFlow<VideoSubtitleUiState> = _subs.asStateFlow()

    private val _ui = MutableStateFlow(VideoPlayerUiState())
    val ui: StateFlow<VideoPlayerUiState> = _ui.asStateFlow()

    val holdSpeed: StateFlow<Float> =
        playbackSettings.holdSpeed.stateIn(viewModelScope, SharingStarted.Eagerly, 2f)

    // H7: null until DataStore emits; a cold-start Back press must not read the
    // default false and stop playback the user explicitly keeps in background.
    val videoBackgroundAudio: StateFlow<Boolean?> =
        playbackSettings.videoBackgroundAudio.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val globalSubtitleStyle: StateFlow<SubtitleStyle> =
        subtitleSettings.subtitleStyle.stateIn(viewModelScope, SharingStarted.Eagerly, SubtitleStyle())

    init {
        // Baseline updates so the screen's save effect stops re-offering a persisted state.
        viewModelScope.launch {
            videoPrefsPersistence.persisted.collect { (key, saved) ->
                _ui.update { cur ->
                    if (cur.loadedKey == key) {
                        cur.copy(loadedPrefs = saved.copy(modifiedAt = System.currentTimeMillis()))
                    } else cur
                }
            }
        }
    }

    data class MediaLoad(
        val prefs: VideoPrefs,
        val delayUs: Long,

        val autoSubtitle: Pair<Uri, String>?
    )

    suspend fun onMediaKeyChanged(key: String, displayName: String?): MediaLoad {

        // Drain the coordinator queue first so the row read below is fresh.
        suspendCatching { videoPrefsPersistence.flushNow() }
        val p = videoPrefsPersistence.pendingSnapshotFor(key) ?: videoPrefs.get(key)

        onlineSessions.releaseOthers(keeping = key)
        _subs.value = _subs.value.resetForNewKey().loadedFrom(p)
        val delayUs = resolveInitialSubDelay(p.subDelayUs, subtitleSettings.globalSubDelayUs)

        _subs.value = _subs.value.withInitialDelay(delayUs)
        val bottom = p.subBottom ?: subtitleSettings.lastSubBottomNow()
        _ui.value = _ui.value.copy(
            loadedKey = key,
            loadedPrefs = p,
            aspectMode = p.aspect,
            rotateMode = p.rotate,
            brightness = p.brightness,
            subBottom = bottom,
            // Per-media: a manual subtitle position from the previous video must not carry over.
            userBottom = null
        )
        val auto = if (p.extSubUri == null && p.subEnabled != false) {
            suspendCatching {
                autoSubtitleFinder.findFor(key, displayName)?.let { Uri.parse(it.uri) to it.label }
            }.getOrNull()
        } else null
        return MediaLoad(p, delayUs, auto)
    }

    fun onSavedExternalFailed() {
        _subs.value = _subs.value.copy(extSubUri = null)
    }

    fun trackApplyGate(key: String?): Boolean {
        val k = key ?: return false
        val s = _subs.value
        return !(s.trackAppliedFor == k || s.extSubUri != null || s.subEnabled == false)
    }

    fun wantedSubTrack(): String? = _subs.value.subTrack

    fun markTrackApplied() {
        _subs.value = _subs.value.copy(trackAppliedFor = _ui.value.loadedKey)
    }

    fun onDurableChoicePersisted(key: String?, durable: String?) {
        if (key == _ui.value.loadedKey) {
            _subs.value = _subs.value.copy(extSubUri = durable)
        }
    }

    fun setAspect(mode: Int) { _ui.value = _ui.value.copy(aspectMode = mode) }
    fun setRotate(mode: Int) { _ui.value = _ui.value.copy(rotateMode = mode) }
    fun setBrightness(value: Float) { _ui.value = _ui.value.copy(brightness = value) }
    fun setSubBottom(value: Float?) { _ui.value = _ui.value.copy(subBottom = value) }
    fun setUserBottom(value: Float?) { _ui.value = _ui.value.copy(userBottom = value) }

    fun applyDelay(us: Long) { _subs.value = _subs.value.withUserDelay(us) }
    fun setSubEnabled(enabled: Boolean) { _subs.value = _subs.value.copy(subEnabled = enabled) }
    fun onEmbeddedTrackPicked(track: String) { _subs.value = _subs.value.withTrackPicked(track) }
    fun onExternalSubAttached() { _subs.value = _subs.value.withSubAttached() }
    fun onStyleSavedForVideo(style: SubtitleStyle) {
        _subs.value = _subs.value.withStyleSavedForVideo(style, globalSubtitleStyle.value)
    }

    fun setDefaultSpeed(value: Float) { appScope.launch { playbackSettings.setDefaultSpeed(value) } }
    fun setVideoBackgroundAudio(enabled: Boolean) { appScope.launch { playbackSettings.setVideoBackgroundAudio(enabled) } }
    fun setSubtitleStyle(style: SubtitleStyle) { appScope.launch { subtitleSettings.setSubtitleStyle(style) } }

    private var bottomSaveJob: Job? = null
    fun debouncedSetLastSubBottom(value: Float) {
        bottomSaveJob?.cancel()
        bottomSaveJob = appScope.launch {
            delay(300)
            subtitleSettings.setLastSubBottom(value)
        }
    }

    fun offerAutoSave(key: String, prefs: VideoPrefs): Boolean =
        videoPrefsPersistence.offerSnapshot(key, prefs)

    fun flushPendingPrefs() {
        appScope.launch { suspendCatching { videoPrefsPersistence.flushNow() } }
    }

    private val onlineSessions = OnlineSubtitleSessionStore()

    fun onlineSessionFor(
        videoKey: String,
        create: (scope: CoroutineScope) -> OnlineSubtitleController
    ): OnlineSubtitleController = onlineSessions.acquire(videoKey, create)

    fun releaseOnlineSession(videoKey: String) {
        onlineSessions.release(videoKey)
    }

    fun clearOnlineSessions() {
        onlineSessions.clear()
    }

    override fun onCleared() {

        // The coordinator is app-scoped and never stops; just drain what this VM offered.
        appScope.launch {
            try {
                videoPrefsPersistence.flushNow()
            } catch (e: Exception) {
                log.warn("VideoPlayerVM", "final video prefs flush failed", e)
            }
        }
        clearOnlineSessions()
        super.onCleared()
    }
}
