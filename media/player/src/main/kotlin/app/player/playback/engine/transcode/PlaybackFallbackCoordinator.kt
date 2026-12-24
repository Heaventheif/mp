package app.player.playback.engine.transcode

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlaybackException
import app.player.core.suspendCatching
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class AudioTrackGroupKey(
    val id: String?,
    val sampleMimeType: String?,
    val language: String?,
    val channelCount: Int,
    val trackCount: Int
)

/**
 * True when a decoder error is a VIDEO decoder error. When rendererFormat (and
 * thus its MIME type) is null, the renderer name / message is used so video
 * decoder-init failures are not skipped.
 */
internal fun isVideoDecoderErrorAttribution(
    sampleMimeType: String?,
    rendererName: String?,
    message: String?
): Boolean {
    if (sampleMimeType != null) return MimeTypes.isVideo(sampleMimeType)
    return (rendererName != null && rendererName.contains("Video", ignoreCase = true)) ||
        (message?.contains("VideoRenderer") == true)
}

/**
 * True when a decoder error belongs to the AUDIO path. When rendererFormat (and
 * thus its MIME type) is null, the renderer name is consulted so a video or text
 * renderer failure is NEVER classified as an audio failure; unknown renderers
 * keep the established audio treatment (escalate to the audio transcode path).
 */
internal fun isAudioRelatedAttribution(
    sampleMimeType: String?,
    rendererName: String?
): Boolean {
    if (sampleMimeType != null) return MimeTypes.isAudio(sampleMimeType)
    if (rendererName != null &&
        (rendererName.contains("Video", ignoreCase = true) ||
            rendererName.contains("Text", ignoreCase = true) ||
            rendererName.contains("Subtitle", ignoreCase = true))
    ) return false
    return true
}

class FallbackBookkeeping(
    val failedAudioGroups: MutableMap<Uri, MutableSet<AudioTrackGroupKey>> = mutableMapOf(),
    val attemptedFfmpegFallback: MutableSet<Uri> = mutableSetOf(),
    val attemptedFfmpegVideoFallback: MutableSet<Uri> = mutableSetOf(),

    var videoDisabledUri: Uri? = null,
    var silentUri: Uri? = null
)

internal class PlaybackFallbackCoordinator(
    private val player: Player,
    private val repo: TranscodeCoordinator,
    private val session: FallbackSession,
    internal val recoverer: DegradedPlaybackRecoverer,
    internal val bridge: TranscodeSessionBridge,

    private val onPreferFfmpegAudio: suspend (Uri) -> Boolean = { _ -> false },

    private val onPreferFfmpegVideo: suspend (Uri) -> Boolean = { _ -> false },

    inherited: FallbackBookkeeping? = null,

    initialLastSeenUri: Uri? = null,

    private val log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger,
) {

    private val failedAudioGroups: MutableMap<Uri, MutableSet<AudioTrackGroupKey>> =
        inherited?.failedAudioGroups ?: mutableMapOf()

    private val attemptedFfmpegFallback: MutableSet<Uri> =
        inherited?.attemptedFfmpegFallback ?: mutableSetOf()

    private val attemptedFfmpegVideoFallback: MutableSet<Uri> =
        inherited?.attemptedFfmpegVideoFallback ?: mutableSetOf()

    @Volatile private var ffmpegFallbackPendingUri: Uri? = null

    @Volatile private var ffmpegVideoFallbackPendingUri: Uri? = null

    internal fun ffmpegFallbackPending(uri: Uri): Boolean =
        ffmpegFallbackPendingUri == uri

    internal fun ffmpegVideoFallbackPending(uri: Uri): Boolean =
        ffmpegVideoFallbackPendingUri == uri

    private var lastSeenUri: Uri? = initialLastSeenUri

    fun currentLastSeenUri(): Uri? = lastSeenUri

    private val listener = object : Player.Listener {

        override fun onTracksChanged(tracks: Tracks) {
            if (recoverer.isSilentPlayback()) return
            if (hasUnsupportedAudio(tracks)) {
                if (trySelectSupportedAudioTrack(tracks)) return
                if (scheduleFfmpegAudioFallback()) return
                escalateToTranscode()
            }
        }

        override fun onPlayerError(error: PlaybackException) {

            val exo = error as? ExoPlaybackException
            log.warn(
                "VideoFallback",
                "onPlayerError code=" + error.errorCodeName +
                    " renderer=" + exo?.rendererName +
                    " mime=" + exo?.rendererFormat?.sampleMimeType +
                    " codecs=" + exo?.rendererFormat?.codecs +
                    " support=" + exo?.rendererFormatSupport +
                    " msg=" + error.message,
                error.cause
            )
            if (error.isVideoDecoderError()) {
                if (scheduleFfmpegVideoFallback()) return

                val uri = player.currentMediaItem?.localConfiguration?.uri
                if (uri != null && ffmpegVideoFallbackPending(uri)) return
                log.warn("VideoFallback", "FFmpeg video fallback exhausted; disabling video", null)
                if (recoverer.recoverWithoutVideo()) return
                return
            }
            if (recoverer.isSilentPlayback()) return
            if (error.isAudioRelated()) {
                if (trySelectSupportedAudioTrack(player.currentTracks)) return
                if (scheduleFfmpegAudioFallback()) return
                escalateToTranscode()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {

            bridge.onItemTransitioned(mediaItem)

            val newUri = mediaItem?.localConfiguration?.uri
            if (newUri != lastSeenUri) {
                recoverer.clearAudioOverrides()
            }
            lastSeenUri = newUri
        }
    }

    fun attach() {
        player.addListener(listener)
    }

    internal fun detach() {
        player.removeListener(listener)
    }

    fun snapshotFallbacks(): FallbackBookkeeping = FallbackBookkeeping(
        failedAudioGroups.mapValues { it.value.toMutableSet() }.toMutableMap(),
        attemptedFfmpegFallback.toMutableSet(),
        attemptedFfmpegVideoFallback.toMutableSet(),

        recoverer.videoDisabledUri,
        recoverer.silentUri
    )

    internal fun clearAttemptHistory() {
        failedAudioGroups.clear()
        attemptedFfmpegFallback.clear()
        attemptedFfmpegVideoFallback.clear()
    }

    private fun hasUnsupportedAudio(tracks: Tracks): Boolean {
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return false
        return audioGroups.none { group ->
            (0 until group.length).any { group.isTrackSupported(it) }
        }
    }

    private fun groupKey(group: Tracks.Group): AudioTrackGroupKey {
        val f = if (group.length > 0) group.getTrackFormat(0) else null
        return AudioTrackGroupKey(
            id = f?.id,
            sampleMimeType = f?.sampleMimeType,
            language = f?.language,
            channelCount = f?.channelCount ?: -1,
            trackCount = group.length
        )
    }

    private fun trySelectSupportedAudioTrack(tracks: Tracks): Boolean {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return false
        val failed = failedAudioGroups.getOrPut(uri) { mutableSetOf() }
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return false

        audioGroups.forEach { group ->
            var selected = false
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) selected = true
            }
            if (selected) failed += groupKey(group)
        }

        val candidate = audioGroups.firstOrNull { group ->
            groupKey(group) !in failed && (0 until group.length).any { group.isTrackSupported(it) }
        } ?: return false
        val trackIndex =
            (0 until candidate.length).first { candidate.isTrackSupported(it) }

        val override = TrackSelectionOverride(candidate.mediaTrackGroup, trackIndex)
        val parameters: TrackSelectionParameters =
            player.trackSelectionParameters.buildUpon()
                .setOverrideForType(override)
                .build()
        player.trackSelectionParameters = parameters
        player.prepare()
        return true
    }

    private fun PlaybackException.isVideoDecoderError(): Boolean {
        when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> Unit
            else -> return false
        }
        val exo = this as? ExoPlaybackException
        return isVideoDecoderErrorAttribution(
            sampleMimeType = exo?.rendererFormat?.sampleMimeType,
            rendererName = exo?.rendererName,
            message = message
        )
    }

    private fun PlaybackException.isAudioRelated(): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED -> true

        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            isAudioRelatedAttribution(
                sampleMimeType = (this as? ExoPlaybackException)?.rendererFormat?.sampleMimeType,
                rendererName = (this as? ExoPlaybackException)?.rendererName
            )

        else -> false
    }

    private fun scheduleFfmpegAudioFallback(): Boolean {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return false
        if (uri in attemptedFfmpegFallback) return false
        attemptedFfmpegFallback += uri
        ffmpegFallbackPendingUri = uri
        session.scope.launch {
            try {
                val switched = suspendCatching { onPreferFfmpegAudio(uri) }.getOrDefault(false)
                if (!switched) {

                    if (ffmpegFallbackPendingUri == uri) ffmpegFallbackPendingUri = null
                    escalateToTranscode()
                }
            } finally {
                if (ffmpegFallbackPendingUri == uri) ffmpegFallbackPendingUri = null
            }
        }
        return true
    }

    private fun scheduleFfmpegVideoFallback(): Boolean {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return false
        if (uri in attemptedFfmpegVideoFallback) return false
        attemptedFfmpegVideoFallback += uri
        ffmpegVideoFallbackPendingUri = uri
        session.scope.launch {
            try {
                val switched = suspendCatching { onPreferFfmpegVideo(uri) }.getOrDefault(false)
                log.warn("VideoFallback", "FFmpeg video fallback switched=" + switched, null)

                if (ffmpegVideoFallbackPendingUri == uri) ffmpegVideoFallbackPendingUri = null
                if (!switched) {

                    recoverer.recoverWithoutVideo()
                }
            } finally {
                if (ffmpegVideoFallbackPendingUri == uri) ffmpegVideoFallbackPendingUri = null
            }
        }
        return true
    }

    private fun escalateToTranscode() {
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        val scheme = uri.scheme
        if (scheme != "content" && scheme != "file") return

        if (ffmpegFallbackPending(uri)) {
            session.scope.launch {
                while (isActive && ffmpegFallbackPending(uri)) delay(50)

                if (!session.released &&
                    player.currentMediaItem?.localConfiguration?.uri == uri
                ) {
                    escalateToTranscode()
                }
            }
            return
        }

        bridge.startTranscodeFallback(item, uri)
    }
}
