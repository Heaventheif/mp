package app.player.domain

import app.player.core.model.AudioFxState
import app.player.core.model.RepeatMode
import app.player.core.model.SavedPlaybackPosition
import kotlinx.coroutines.flow.Flow

interface PlaybackStateRepository {

    suspend fun get(key: String): SavedPlaybackPosition?

    suspend fun saved(key: String): SavedPlaybackPosition?

    suspend fun save(key: String, positionMs: Long, speed: Float)

    suspend fun bumpPlayCount(key: String)

    suspend fun delete(key: String)
}

interface PlaybackSettingsRepository {

    val repeatMode: Flow<RepeatMode>

    val shuffle: Flow<Boolean>

    val defaultSpeed: Flow<Float>

    val holdSpeed: Flow<Float>

    /** Rewind/forward step in seconds. */
    val seekStepSeconds: Flow<Int>

    val videoBackgroundAudio: Flow<Boolean>

    val sessionContext: Flow<String?>

    val sessionMediaKey: Flow<String?>

    suspend fun setRepeatMode(mode: RepeatMode)

    suspend fun setShuffle(enabled: Boolean)

    suspend fun setDefaultSpeed(speed: Float)

    suspend fun setHoldSpeed(speed: Float)

    suspend fun setSeekStepSeconds(seconds: Int)

    suspend fun setVideoBackgroundAudio(enabled: Boolean)

    suspend fun setSession(contextTag: String, mediaKey: String?)

    suspend fun setSessionMediaKey(key: String)
}

interface AudioFxRepository {

    val flow: Flow<AudioFxState>

    suspend fun set(state: AudioFxState)

    suspend fun setPitch(pitch: Float)

    fun postPitch(pitch: Float)
}

interface DurableSubtitleRepository {

    suspend fun persistFor(
        mediaKey: String,
        uriString: String,
        displayName: String? = null
    ): String

    suspend fun persistBytes(
        mediaKey: String,
        uriString: String,
        bytes: ByteArray,
        displayName: String? = null
    ): String

    suspend fun releaseFor(mediaKey: String)

    suspend fun contentDisplayName(uriString: String): String?
}

interface ServiceSettingsRepository {

    val videoBackgroundAudio: Flow<Boolean>

    val preferredSubLanguage: Flow<String>

    /** Rewind/forward step used by notification and headset seeks. */
    val seekStepSeconds: Flow<Int>

    suspend fun setSessionMediaKey(key: String)
}
