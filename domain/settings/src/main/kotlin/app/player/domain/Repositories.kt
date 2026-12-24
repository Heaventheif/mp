package app.player.domain

import app.player.core.model.MediaType
import app.player.core.model.SortField
import app.player.core.model.SubServerSave
import app.player.core.model.SubtitleStyle
import kotlinx.coroutines.flow.Flow

interface GeneralSettingsRepository {

    val language: Flow<String?>

    suspend fun setLanguage(lang: String)

    suspend fun permIntroShownNow(): Boolean

    suspend fun setPermIntroShown()
}

interface StorageSettingsRepository {

    fun sortFlow(type: MediaType): Flow<Pair<SortField, Boolean>>

    suspend fun setSort(type: MediaType, field: SortField, asc: Boolean)

    val safTrees: Flow<Set<String>>

    suspend fun safTreesNow(): Set<String>

    suspend fun addSafTree(tree: String)

    suspend fun removeSafTree(tree: String)

    val showHiddenFiles: Flow<Boolean>

    suspend fun showHiddenFilesNow(): Boolean

    suspend fun setShowHiddenFiles(enabled: Boolean)
}

interface SubtitleSettingsRepository {

    val subtitleStyle: Flow<SubtitleStyle>

    suspend fun setSubtitleStyle(style: SubtitleStyle)

    val preferredSubLanguage: Flow<String>

    suspend fun setPreferredSubLanguage(lang: String)

    val globalSubDelayUs: Flow<Long>

    suspend fun setGlobalSubDelayUs(us: Long)

    suspend fun lastSubBottomNow(): Float?

    suspend fun setLastSubBottom(v: Float)

    suspend fun subTreesNow(): Set<String>

    suspend fun addSubTree(tree: String)
}

interface OnlineSubServerRepository {

    val subServerUrl: Flow<String>

    val hasSubServerToken: Flow<Boolean>

    val sendSubFingerprint: Flow<Boolean>

    suspend fun subServerNow(): Pair<String, String>

    suspend fun setSubServer(url: String, token: String?): SubServerSave

    suspend fun clearSubServer()

    suspend fun setSendSubFingerprint(enabled: Boolean)
}

/** U4: cache usage + clearing for the Settings screen (thumb/transcode caches). */
interface CacheManager {

    /** Total bytes occupied by disposable caches. */
    suspend fun usageBytes(): Long

    /** Deletes disposable cache contents; user data is never touched. */
    suspend fun clear()
}
