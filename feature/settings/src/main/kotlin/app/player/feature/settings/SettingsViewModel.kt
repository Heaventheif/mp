package app.player.feature.settings

import androidx.lifecycle.ViewModel
import app.player.core.model.SubServerSave
import app.player.core.model.SubtitleStyle
import app.player.core.suspendCatching
import app.player.domain.CacheManager
import app.player.domain.GeneralSettingsRepository
import app.player.domain.MediaLibraryRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal fun subServerSavedMessage(result: SubServerSave): Int = when (result) {
    SubServerSave.Saved -> app.player.feature.settings.R.string.sub_server_saved
    SubServerSave.InvalidUrl -> app.player.feature.settings.R.string.sub_server_saved_invalid
    SubServerSave.TokenNotSaved -> app.player.feature.settings.R.string.sub_server_token_not_saved
    SubServerSave.TokenRequired -> app.player.feature.settings.R.string.sub_server_token_host_changed
}

class SettingsViewModel(
    private val general: GeneralSettingsRepository,
    private val subtitles: SubtitleSettingsRepository,
    private val subServer: OnlineSubServerRepository,
    private val playback: PlaybackSettingsRepository,
    private val storage: StorageSettingsRepository,
    private val cache: CacheManager,
    private val library: MediaLibraryRepository,
    private val scope: CoroutineScope
) : ViewModel() {

    val language: Flow<String?> = general.language
    val subtitleStyle: Flow<SubtitleStyle> = subtitles.subtitleStyle
    val preferredSubLanguage: Flow<String> = subtitles.preferredSubLanguage
    val sendSubFingerprint: Flow<Boolean> = subServer.sendSubFingerprint

    val holdSpeed: Flow<Float> = playback.holdSpeed

    // U4: previously unreachable backend settings now exposed in Settings.
    val defaultSpeed: Flow<Float> = playback.defaultSpeed
    val videoBackgroundAudio: Flow<Boolean> = playback.videoBackgroundAudio
    val globalSubDelayUs: Flow<Long> = subtitles.globalSubDelayUs
    val showHiddenFiles: Flow<Boolean> = storage.showHiddenFiles
    val safTrees: Flow<Set<String>> = storage.safTrees

    private val _cacheUsage = MutableStateFlow(0L)
    val cacheUsage: StateFlow<Long> = _cacheUsage.asStateFlow()

    // Result of the last cache clear: true only after clear() finished OK, so
    // the UI can stop announcing success before the work ran (and report
    // failures instead of swallowing them).
    private val _cacheCleared = MutableSharedFlow<Boolean>(
        replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val cacheCleared: SharedFlow<Boolean> = _cacheCleared.asSharedFlow()

    fun refreshCacheUsage() {
        scope.launch { _cacheUsage.value = cache.usageBytes() }
    }

    fun clearCache() {
        scope.launch {
            val ok = suspendCatching { cache.clear() }.isSuccess
            if (ok) _cacheUsage.value = cache.usageBytes()
            _cacheCleared.emit(ok)
        }
    }

    val subServerUrl: Flow<String> = subServer.subServerUrl

    val hasSubServerToken: Flow<Boolean> = subServer.hasSubServerToken

    private val _events = MutableSharedFlow<SubServerSave>(
        replay = 0, extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<SubServerSave> = _events.asSharedFlow()

    suspend fun setLanguage(lang: String) { general.setLanguage(lang) }

    suspend fun setHoldSpeed(speed: Float) { playback.setHoldSpeed(speed) }

    suspend fun setPreferredSubLanguage(lang: String) { subtitles.setPreferredSubLanguage(lang) }

    suspend fun setSendSubFingerprint(enabled: Boolean) { subServer.setSendSubFingerprint(enabled) }

    suspend fun setSubtitleStyle(style: SubtitleStyle) { subtitles.setSubtitleStyle(style) }

    fun applyLanguage(lang: String) { scope.launch { general.setLanguage(lang) } }

    fun applyHoldSpeed(speed: Float) { scope.launch { playback.setHoldSpeed(speed) } }

    fun applyPreferredSubLanguage(lang: String) {
        scope.launch { subtitles.setPreferredSubLanguage(lang) }
    }

    fun applySendSubFingerprint(enabled: Boolean) {
        scope.launch { subServer.setSendSubFingerprint(enabled) }
    }

    fun applySubtitleStyle(style: SubtitleStyle) {
        scope.launch { subtitles.setSubtitleStyle(style) }
    }

    fun applyDefaultSpeed(speed: Float) {
        scope.launch { playback.setDefaultSpeed(speed) }
    }

    fun applyVideoBackgroundAudio(enabled: Boolean) {
        scope.launch { playback.setVideoBackgroundAudio(enabled) }
    }

    fun applyGlobalSubDelayUs(us: Long) {
        scope.launch { subtitles.setGlobalSubDelayUs(us) }
    }

    fun applyShowHiddenFiles(enabled: Boolean) {
        scope.launch { storage.setShowHiddenFiles(enabled) }
    }

    fun addSafTree(uri: android.net.Uri) {
        scope.launch {
            // Persisted only after the UI verified the persistable grant, so no
            // dead URIs land in the store; refresh so the new folder's media
            // shows up immediately instead of waiting for the next scan.
            storage.addSafTree(uri.toString())
            library.refresh()
        }
    }

    fun removeSafTree(tree: String) {
        scope.launch {
            // Full lifecycle cleanup lives in the library repository: media,
            // playback state, video prefs, durable subtitles, and the URI grant.
            library.removeSafTree(tree)
        }
    }

    fun applySubServer(url: String, token: String?) {
        scope.launch {
            val result = subServer.setSubServer(url, token)
            _events.emit(result)
        }
    }

    fun applyClearSubServer() {
        scope.launch { subServer.clearSubServer() }
    }

    suspend fun setSubServer(url: String, token: String?): SubServerSave =
        subServer.setSubServer(url, token)

    suspend fun clearSubServer() { subServer.clearSubServer() }
}
