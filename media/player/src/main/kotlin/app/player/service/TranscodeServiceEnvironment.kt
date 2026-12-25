package app.player.service

import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import app.player.core.suspendCatching
import app.player.playback.engine.transcode.TranscodeEnvironment

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ContextTranscodeEnvironment(private val context: Context) : TranscodeEnvironment {

    private val appContext = context.applicationContext

    override suspend fun hasEnoughSpace(sourceUri: Uri): Boolean =
        app.player.playback.engine.transcode.DiskSpaceChecker.hasEnoughSpace(appContext, sourceUri)

    private val probeScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    // MediaMetadataRetriever blocks and is not cancellable: probe on a detached scope and bound the wait.
    override suspend fun resolveDurationMs(sourceUri: Uri): Long {
        val probe = probeScope.async {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(appContext, sourceUri)
                r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?: androidx.media3.common.C.TIME_UNSET
            } catch (e: Exception) {
                androidx.media3.common.C.TIME_UNSET
            } finally {
                runCatching { r.release() }
            }
        }
        return kotlinx.coroutines.withTimeoutOrNull(10_000L) { probe.await() }
            ?: androidx.media3.common.C.TIME_UNSET.also { probe.cancel() }
    }

    // MediaCodecList/MediaExtractor block: probe on the IO scope and bound the wait.
    override suspend fun hasPlatformAudioDecoder(sourceUri: Uri): Boolean {
        val probe = probeScope.async {
            val extractor = android.media.MediaExtractor()
            try {
                extractor.setDataSource(appContext, sourceUri, null)
                val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                var sawAudio = false
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("audio/")) continue
                    sawAudio = true
                    if (codecs.findDecoderForFormat(format) != null) return@async true
                }
                !sawAudio
            } catch (e: Exception) {
                // An unreadable probe must not block the normal fallback path.
                true
            } finally {
                runCatching { extractor.release() }
            }
        }
        return withTimeoutOrNull(10_000L) { probe.await() }
            ?: true.also { probe.cancel() }
    }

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
