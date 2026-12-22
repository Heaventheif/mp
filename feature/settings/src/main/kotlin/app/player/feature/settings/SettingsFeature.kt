package app.player.feature.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.domain.GeneralSettingsRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.CoroutineScope

class SettingsFeature(
    private val general: GeneralSettingsRepository,
    private val subtitles: SubtitleSettingsRepository,
    private val subServer: OnlineSubServerRepository,
    private val playback: PlaybackSettingsRepository,
    private val scope: CoroutineScope
) {

    fun viewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            SettingsViewModel(general, subtitles, subServer, playback, scope)
        }
    }
}
