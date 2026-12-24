package app.player.feature.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.domain.CacheManager
import app.player.domain.GeneralSettingsRepository
import app.player.domain.MediaLibraryRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.CoroutineScope

class SettingsFeature(
    private val general: GeneralSettingsRepository,
    private val subtitles: SubtitleSettingsRepository,
    private val subServer: OnlineSubServerRepository,
    private val playback: PlaybackSettingsRepository,
    // U4: storage/hidden-files/SAF and cache settings were implemented in the
    // data layer but had no UI wiring.
    private val storage: StorageSettingsRepository,
    private val cache: CacheManager,
    // SAF folder lifecycle (atomic media/permission cleanup + refresh) needs
    // the library repository, not just the prefs store.
    private val library: MediaLibraryRepository,
    private val scope: CoroutineScope
) {

    fun viewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            SettingsViewModel(
                general, subtitles, subServer, playback, storage, cache, library, scope
            )
        }
    }
}
