package app.player.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import app.player.domain.GeneralSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class ShellPrefsStore(
    private val context: Context
) : GeneralSettingsRepository {

    private object K {
        val lastSection = stringPreferencesKey("last_section")
        val language = stringPreferencesKey("language")
        val permIntro = booleanPreferencesKey("perm_intro")
    }

    private val ds get() = context.settingsDataStore

    val lastSection: Flow<String> =
        ds.data.map { it[K.lastSection] ?: "video" }.distinctUntilChanged()

    suspend fun setLastSection(section: String) {
        ds.edit { it[K.lastSection] = section }
    }

    override val language: Flow<String?> =
        ds.data.map { it[K.language] }.distinctUntilChanged()

    override suspend fun setLanguage(lang: String) {
        ds.edit { it[K.language] = lang }
    }

    val permIntroShown: Flow<Boolean> =
        ds.data.map { it[K.permIntro] ?: false }.distinctUntilChanged()

    override suspend fun permIntroShownNow(): Boolean = permIntroShown.first()

    override suspend fun setPermIntroShown() {
        ds.edit { it[K.permIntro] = true }
    }
}
