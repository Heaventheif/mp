package app.player.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.player.core.model.SubtitleStyle
import app.player.domain.SubtitleSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class SubtitlePrefsStore(
    private val context: Context
) : SubtitleSettingsRepository {

    private object K {
        val subSize = floatPreferencesKey("sub_size")
        val subColor = androidx.datastore.preferences.core.intPreferencesKey("sub_color")
        val subOutlineSize = floatPreferencesKey("sub_outline_size")
        val subOutlineColor = androidx.datastore.preferences.core.intPreferencesKey("sub_outline_color")
        val subLang = stringPreferencesKey("preferred_sub_lang")
        val globalSubDelayUs = longPreferencesKey("global_sub_delay_us")
        val lastSubBottom = floatPreferencesKey("last_sub_bottom")
        val subTrees = stringSetPreferencesKey("sub_trees")
    }

    private val ds get() = context.settingsDataStore

    override val subtitleStyle: Flow<SubtitleStyle> = ds.data.map { p ->
        SubtitleStyle(
            sizeFraction = p[K.subSize] ?: SubtitleStyle.DEFAULT_SIZE,
            textColor = p[K.subColor] ?: 0xFFFFFFFF.toInt(),
            outlineFraction = p[K.subOutlineSize] ?: SubtitleStyle.DEFAULT_OUTLINE,
            outlineColor = p[K.subOutlineColor] ?: 0xFF000000.toInt()
        )
    }.distinctUntilChanged()

    override suspend fun setSubtitleStyle(style: SubtitleStyle) {
        ds.edit {
            it[K.subSize] = style.sizeFraction
            it[K.subColor] = style.textColor
            it[K.subOutlineSize] = style.outlineFraction
            it[K.subOutlineColor] = style.outlineColor
        }
    }

    override val preferredSubLanguage: Flow<String> =
        ds.data.map { it[K.subLang] ?: "ar" }.distinctUntilChanged()

    override suspend fun setPreferredSubLanguage(lang: String) {
        ds.edit { it[K.subLang] = lang }
    }

    override val globalSubDelayUs: Flow<Long> =
        ds.data.map { it[K.globalSubDelayUs] ?: 0L }.distinctUntilChanged()

    override suspend fun setGlobalSubDelayUs(us: Long) {
        ds.edit { it[K.globalSubDelayUs] = us }
    }

    override suspend fun lastSubBottomNow(): Float? = ds.data.first()[K.lastSubBottom]

    override suspend fun setLastSubBottom(v: Float) {
        ds.edit { it[K.lastSubBottom] = v }
    }

    override suspend fun subTreesNow(): Set<String> =
        ds.data.first()[K.subTrees] ?: emptySet()

    override suspend fun addSubTree(tree: String) {
        ds.edit { it[K.subTrees] = (it[K.subTrees] ?: emptySet()) + tree }
    }
}
