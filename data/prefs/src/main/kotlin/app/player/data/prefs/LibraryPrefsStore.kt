package app.player.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.domain.StorageSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class LibraryPrefsStore(
    private val context: Context
) : StorageSettingsRepository {

    private object K {
        val audioSort = stringPreferencesKey("audio_sort")
        val audioSortAsc = booleanPreferencesKey("audio_sort_asc")
        val videoSort = stringPreferencesKey("video_sort")
        val videoSortAsc = booleanPreferencesKey("video_sort_asc")
        val safTrees = stringSetPreferencesKey("saf_trees")
        val showHiddenFiles = booleanPreferencesKey("show_hidden_files")
    }

    private val ds get() = context.settingsDataStore

    private val isAudio: (MediaType) -> Boolean = { it == MediaType.AUDIO }

    override fun sortFlow(type: MediaType): Flow<Pair<SortField, Boolean>> =
        ds.data.map { p ->
            val field = if (isAudio(type)) {
                SortField.fromId(p[K.audioSort]) ?: SortField.NAME
            } else {
                SortField.fromId(p[K.videoSort]) ?: SortField.NAME
            }
            val asc = if (isAudio(type)) p[K.audioSortAsc] ?: true
            else p[K.videoSortAsc] ?: true
            field to asc
        }.distinctUntilChanged()

    override suspend fun setSort(type: MediaType, field: SortField, asc: Boolean) {
        ds.edit {
            if (isAudio(type)) {
                it[K.audioSort] = field.id
                it[K.audioSortAsc] = asc
            } else {
                it[K.videoSort] = field.id
                it[K.videoSortAsc] = asc
            }
        }
    }

    override val safTrees: Flow<Set<String>> =
        ds.data.map { it[K.safTrees] ?: emptySet() }.distinctUntilChanged()

    override suspend fun safTreesNow(): Set<String> =
        ds.data.first()[K.safTrees] ?: emptySet()

    override suspend fun addSafTree(tree: String) {
        ds.edit { it[K.safTrees] = (it[K.safTrees] ?: emptySet()) + tree }
    }

    override suspend fun removeSafTree(tree: String) {
        ds.edit { it[K.safTrees] = (it[K.safTrees] ?: emptySet()) - tree }
    }

    override val showHiddenFiles: Flow<Boolean> =
        ds.data.map { it[K.showHiddenFiles] ?: false }.distinctUntilChanged()

    override suspend fun setShowHiddenFiles(enabled: Boolean) {
        ds.edit { it[K.showHiddenFiles] = enabled }
    }

    override suspend fun showHiddenFilesNow(): Boolean =
        ds.data.first()[K.showHiddenFiles] ?: false
}
