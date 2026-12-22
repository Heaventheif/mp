package app.player.playback.engine.transcode

import android.net.Uri

interface TranscodeEnvironment {

    suspend fun hasEnoughSpace(sourceUri: Uri): Boolean

    suspend fun resolveDurationMs(sourceUri: Uri): Long = androidx.media3.common.C.TIME_UNSET

    fun startTranscodeService(sourceUri: Uri, displayName: String)

    fun startTranscodeService(sourceUri: Uri, displayName: String, attemptId: Long) {
        startTranscodeService(sourceUri, displayName)
    }

    fun stopTranscodeService()
}
