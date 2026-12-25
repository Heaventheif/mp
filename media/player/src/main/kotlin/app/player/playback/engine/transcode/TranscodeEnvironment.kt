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

    /**
     * True when at least one audio track has a platform (MediaCodec) decoder,
     * or when the source has no audio track. Transformer can only use platform
     * decoders, so a source without one must fail before a service is started.
     */
    suspend fun hasPlatformAudioDecoder(sourceUri: Uri): Boolean = true
}
