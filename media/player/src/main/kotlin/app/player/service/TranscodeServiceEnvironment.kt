package app.player.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import app.player.core.BlockingProbeRunner
import app.player.core.suspendCatching
import app.player.playback.engine.transcode.TranscodeEnvironment

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ContextTranscodeEnvironment(private val context: Context) : TranscodeEnvironment {

    private companion object {
        const val PROBE_TIMEOUT_MS = 10_000L
    }

    private val appContext = context.applicationContext

    override suspend fun hasEnoughSpace(sourceUri: Uri): Boolean =
        app.player.playback.engine.transcode.DiskSpaceChecker.hasEnoughSpace(appContext, sourceUri)

    private val probeScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    // Both probes block and ignore cancellation: the runner caps how many may stay stuck.
    private val probeRunner = BlockingProbeRunner(probeScope, maxStuck = 2)

    override suspend fun resolveDurationMs(sourceUri: Uri): Long =
        probeRunner.run(PROBE_TIMEOUT_MS) {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(appContext, sourceUri)
                r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?: androidx.media3.common.C.TIME_UNSET
            } finally {
                runCatching { r.release() }
            }
        }?.getOrNull() ?: androidx.media3.common.C.TIME_UNSET

    // An unreadable or timed-out probe must not block the normal fallback path.
    override suspend fun hasPlatformAudioDecoder(sourceUri: Uri): Boolean =
        probeRunner.run(PROBE_TIMEOUT_MS) {
            val extractor = android.media.MediaExtractor()
            try {
                extractor.setDataSource(appContext, sourceUri, null)
                val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                val audio = (0 until extractor.trackCount)
                    .map { extractor.getTrackFormat(it) }
                    .filter { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                audio.isEmpty() || audio.any { codecs.findDecoderForFormat(it) != null }
            } finally {
                runCatching { extractor.release() }
            }
        }?.getOrNull() ?: true

    override fun startTranscodeService(sourceUri: Uri, displayName: String) {
        startTranscodeService(sourceUri, displayName, 0L)
    }

    override fun startTranscodeService(sourceUri: Uri, displayName: String, attemptId: Long) {
        val intent = Intent(appContext, TranscodeForegroundService::class.java)
            .setAction(TranscodeForegroundService.ACTION_START)
            .putExtra(TranscodeForegroundService.EXTRA_SOURCE_URI, sourceUri)
            .putExtra(TranscodeForegroundService.EXTRA_DISPLAY_NAME, displayName)
            .putExtra(TranscodeForegroundService.EXTRA_ATTEMPT_ID, attemptId)
        ContextCompat.startForegroundService(appContext, intent)
    }

    override fun stopTranscodeService() {
        suspendCatching {
            appContext.stopService(Intent(appContext, TranscodeForegroundService::class.java))
        }
    }
}
