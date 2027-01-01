package app.player.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.player.core.model.RepeatMode
import app.player.domain.PlaybackSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class PlaybackPrefsStore(
    private val context: Context
) : PlaybackSettingsRepository {

    private object K {
        val defaultSpeed = floatPreferencesKey("default_speed")
        val holdSpeed = floatPreferencesKey("hold_speed")
        val seekStepSeconds = intPreferencesKey("seek_step_seconds")
        val repeatMode = intPreferencesKey("repeat_mode")
        val shuffle = booleanPreferencesKey("shuffle")
        val videoBackgroundAudio = booleanPreferencesKey("video_background_audio")
        val sessionContext = stringPreferencesKey("session_context")
        val sessionMediaKey = stringPreferencesKey("session_media_key")
        val audioSpeedsReset = booleanPreferencesKey("audio_speeds_reset_v1")
    }

    private val ds get() = context.settingsDataStore

    /** Runs [reset] once; the flag is stored only after it succeeds. */
    suspend fun resetAudioSpeedsOnce(reset: suspend () -> Unit) {
        if (ds.data.first()[K.audioSpeedsReset] == true) return
        reset()
        ds.edit { it[K.audioSpeedsReset] = true }
    }

    override val defaultSpeed: Flow<Float> =
        ds.data.map { it[K.defaultSpeed] ?: 1f }.distinctUntilChanged()

    override suspend fun setDefaultSpeed(speed: Float) {
        ds.edit { it[K.defaultSpeed] = speed }
    }

    override val holdSpeed: Flow<Float> =
        ds.data.map { it[K.holdSpeed] ?: 2f }.distinctUntilChanged()

    override suspend fun setHoldSpeed(speed: Float) {
        ds.edit { it[K.holdSpeed] = speed }
    }

    override val seekStepSeconds: Flow<Int> =
        ds.data.map { it[K.seekStepSeconds] ?: 10 }.distinctUntilChanged()

    override suspend fun setSeekStepSeconds(seconds: Int) {
        ds.edit { it[K.seekStepSeconds] = seconds }
    }

    override val repeatMode: Flow<RepeatMode> =
        ds.data.map { RepeatMode.fromCode(it[K.repeatMode] ?: 0) }.distinctUntilChanged()

    override suspend fun setRepeatMode(mode: RepeatMode) {
        ds.edit { it[K.repeatMode] = mode.code }
    }

    override val shuffle: Flow<Boolean> =
        ds.data.map { it[K.shuffle] ?: false }.distinctUntilChanged()

    override suspend fun setShuffle(enabled: Boolean) {
        ds.edit { it[K.shuffle] = enabled }
    }

    override val videoBackgroundAudio: Flow<Boolean> =
        ds.data.map { it[K.videoBackgroundAudio] ?: false }.distinctUntilChanged()

    override suspend fun setVideoBackgroundAudio(enabled: Boolean) {
        ds.edit { it[K.videoBackgroundAudio] = enabled }
    }

    override val sessionContext: Flow<String?> =
        ds.data.map { it[K.sessionContext] }.distinctUntilChanged()

    override val sessionMediaKey: Flow<String?> =
        ds.data.map { it[K.sessionMediaKey] }.distinctUntilChanged()

    override suspend fun setSession(contextTag: String, mediaKey: String?) {
        ds.edit {
            it[K.sessionContext] = contextTag
            it[K.sessionMediaKey] = mediaKey ?: ""
        }
    }

    override suspend fun setSessionMediaKey(key: String) {
        ds.edit {
            it[K.sessionMediaKey] = key
        }
    }
}
