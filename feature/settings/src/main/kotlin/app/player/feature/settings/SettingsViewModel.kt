package app.player.feature.settings

import androidx.lifecycle.ViewModel
import app.player.core.model.SubServerSave
import app.player.core.model.SubtitleStyle
import app.player.domain.GeneralSettingsRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    private val scope: CoroutineScope
) : ViewModel() {

    val language: Flow<String?> = general.language
    val subtitleStyle: Flow<SubtitleStyle> = subtitles.subtitleStyle
    val preferredSubLanguage: Flow<String> = subtitles.preferredSubLanguage
    val sendSubFingerprint: Flow<Boolean> = subServer.sendSubFingerprint

    val holdSpeed: Flow<Float> = playback.holdSpeed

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
