package app.player.playback.client

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import app.player.core.model.RepeatMode
import app.player.playback.client.EXTRA_MEDIA_TYPE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class PlayerStateMirror(

    private val scope: CoroutineScope,

    private val controller: () -> MediaController?,

    private val onItemKeyChanged: (String?, Long?) -> Unit
) {

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _hasItem = MutableStateFlow(false)
    val hasItem: StateFlow<Boolean> = _hasItem

    private val _title = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = _title

    private val _artist = MutableStateFlow<String?>(null)
    val artist: StateFlow<String?> = _artist

    private val _mediaType = MutableStateFlow(0)
    val mediaType: StateFlow<Int> = _mediaType

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs

    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed

    private val _currentKey = MutableStateFlow<String?>(null)
    val currentKey: StateFlow<String?> = _currentKey

    private val _currentTracks = MutableStateFlow<List<MediaTrackGroup>?>(null)
    val currentTracks: StateFlow<List<MediaTrackGroup>?> = _currentTracks

    private val _videoSize = MutableStateFlow<PlayerVideoSize?>(null)
    val videoSize: StateFlow<PlayerVideoSize?> = _videoSize

    private val _ended = MutableStateFlow(false)
    val isEnded: StateFlow<Boolean> = _ended

    private val _bufferingOrIdle = MutableStateFlow(false)
    val isBufferingOrIdle: StateFlow<Boolean> = _bufferingOrIdle

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    val repeatMode: StateFlow<RepeatMode> = _repeatMode

    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle

    private companion object {
        const val VIDEO_ERROR_GRACE_MS = 4_000L
    }

    private val _error = MutableStateFlow<PlaybackError?>(null)
    val error: StateFlow<PlaybackError?> = _error

    private val _unsupported = MutableStateFlow<UnsupportedFormat?>(null)
    val unsupported: StateFlow<UnsupportedFormat?> = _unsupported

    internal val listener: Player.Listener = createPlayerListener()

    @Volatile
    private var uiVisible = true

    private var pollJob: Job? = null

    internal fun syncInitial(c: MediaController) {
        _isPlaying.value = c.isPlaying
        _hasItem.value = c.currentMediaItem != null
        _title.value = c.currentMediaItem?.mediaMetadata?.title?.toString()
        _artist.value = c.currentMediaItem?.mediaMetadata?.artist?.toString()
        _mediaType.value = c.currentMediaItem?.mediaMetadata?.extras?.getInt(EXTRA_MEDIA_TYPE) ?: 0
        _repeatMode.value = RepeatMode.fromCode(c.repeatMode)
        _shuffle.value = c.shuffleModeEnabled
        _speed.value = c.playbackParameters.speed
        _currentKey.value = c.currentMediaItem?.mediaId
        _currentTracks.value = mapTracks(c.currentTracks)
        _videoSize.value = c.videoSize?.let { mapVideoSize(it) }
        _ended.value = c.playbackState == Player.STATE_ENDED
        _bufferingOrIdle.value =
            c.playbackState == Player.STATE_BUFFERING || c.playbackState == Player.STATE_IDLE
        _durationMs.value = c.takeIf { it.duration > 0 }?.duration ?: 0L
    }

    internal fun onControllerLost() {
        _isPlaying.value = false
        _hasItem.value = false
        _ended.value = false
        _bufferingOrIdle.value = true
        _currentKey.value = null
        _currentTracks.value = null
        _videoSize.value = null
        _durationMs.value = 0L
        _positionMs.value = 0L
    }

    internal fun stopPolling() {
        synchronized(this) {
            pollJob?.cancel()
            pollJob = null
        }
    }

    internal fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        restartPoll()
    }

    internal fun restartPoll() {
        synchronized(this) {
            pollJob?.cancel()
            if (_isPlaying.value && uiVisible) {
                pollJob = scope.launch {
                    var tick = 0
                    while (isActive) {
                        controller()?.let { c ->
                            _positionMs.value = c.currentPosition
                            if (c.duration > 0) _durationMs.value = c.duration
                        }
                        delay(PollCadence.delayFor(tick++))
                    }
                }
            } else {
                controller()?.let { c ->
                    _positionMs.value = c.currentPosition
                    if (c.duration > 0) _durationMs.value = c.duration
                }
            }
        }
    }

    internal fun clearUnsupported() {
        _unsupported.value = null
    }

    internal fun clearError() {
        resetError()
    }

    private var pendingVideoError: Job? = null

    private fun resetError() {
        pendingVideoError?.cancel()
        pendingVideoError = null
        lastVideoError = null
        _error.value = null
    }

    // A video-decoder error may be followed by a transparent software (FFmpeg) fallback
    // in the service; hold the dialog back briefly and drop it if playback recovers.
    private fun postError(error: PlaybackError) {
        pendingVideoError?.cancel()
        pendingVideoError = null
        if (error.kind != PlaybackErrorKind.VIDEO_DECODER) {
            _error.value = error
            return
        }
        pendingVideoError = scope.launch {
            delay(VIDEO_ERROR_GRACE_MS)
            pendingVideoError = null
            _error.value = error
        }
    }

    private fun onPlaybackRecovered() {
        val pending = pendingVideoError
        val videoDisabled = controller()?.trackSelectionParameters
            ?.disabledTrackTypes?.contains(C.TRACK_TYPE_VIDEO) == true
        if (pending != null && videoDisabled) {
            // Fallback ended in audio-only playback: the user should still be told why.
            pending.cancel()
            pendingVideoError = null
            _error.value = lastVideoError
            return
        }
        resetError()
    }

    private var lastVideoError: PlaybackError? = null

    private fun detectUnsupported(tracks: Tracks) {
        val videoDisabled = controller()?.trackSelectionParameters
            ?.disabledTrackTypes?.contains(C.TRACK_TYPE_VIDEO) == true
        val unsupported = StateMapper.unsupportedVideoFormats(
            tracks,
            videoDisabled = videoDisabled
        ) ?: return
        _unsupported.value = unsupported
        controller()?.pause()
    }

    internal fun mapTracks(tracks: Tracks?): List<MediaTrackGroup>? {
        if (tracks == null) return null
        return tracks.groups.mapIndexed { gi, g ->
            MediaTrackGroup(
                groupId = gi,
                type = g.type,
                tracks = (0 until g.length).map { i ->
                    val f = g.getTrackFormat(i)
                    MediaTrackInfo(
                        id = i,
                        type = g.type,
                        label = f.label,
                        language = f.language,
                        channels = f.channelCount.takeIf { it > 0 },
                        sampleRate = f.sampleRate.takeIf { it > 0 },
                        sampleMimeType = f.sampleMimeType,
                        codecs = f.codecs,
                        width = f.width.takeIf { it > 0 },
                        height = f.height.takeIf { it > 0 },
                        fps = f.frameRate.takeIf { it > 0f },
                        selected = g.isTrackSelected(i),
                        supported = g.isTrackSupported(i)
                    )
                }
            )
        }
    }

    private fun mapVideoSize(v: VideoSize) =
        PlayerVideoSize(v.width, v.height, v.pixelWidthHeightRatio)

    private fun createPlayerListener(): Player.Listener = object : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying

            if (isPlaying) {
                onPlaybackRecovered()
            }
            restartPoll()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _hasItem.value = mediaItem != null
            _currentKey.value = mediaItem?.mediaId
            onItemKeyChanged(mediaItem?.mediaId, mediaItem?.declaredSubtitleDelayUs())
            _title.value = mediaItem?.mediaMetadata?.title?.toString()
            _artist.value = mediaItem?.mediaMetadata?.artist?.toString()
            _mediaType.value = mediaItem?.mediaMetadata?.extras?.getInt(EXTRA_MEDIA_TYPE) ?: 0
            _positionMs.value = 0L
            _durationMs.value = controller()?.takeIf { it.duration > 0 }?.duration ?: 0L
            _unsupported.value = null

            resetError()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _ended.value = playbackState == Player.STATE_ENDED
            _bufferingOrIdle.value =
                playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE
            _durationMs.value = controller()?.takeIf { it.duration > 0 }?.duration ?: 0L

            if (playbackState == Player.STATE_READY) {
                onPlaybackRecovered()
            }
            restartPoll()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _repeatMode.value = RepeatMode.fromCode(repeatMode)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _shuffle.value = shuffleModeEnabled
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            _speed.value = playbackParameters.speed
        }

        override fun onTracksChanged(tracks: Tracks) {
            _currentTracks.value = mapTracks(tracks)
            detectUnsupported(tracks)
        }

        override fun onTrackSelectionParametersChanged(
            trackSelectionParameters: androidx.media3.common.TrackSelectionParameters
        ) {
            if (trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)) {
                _unsupported.value = null
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            _videoSize.value = PlayerVideoSize(
                videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio
            )
        }

        override fun onPlayerError(error: PlaybackException) {
            val mapped = playbackErrorOf(error)
            if (mapped.kind == PlaybackErrorKind.VIDEO_DECODER) lastVideoError = mapped
            postError(mapped)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                _positionMs.value = newPosition.positionMs
                controller()?.takeIf { it.duration > 0 }?.let { _durationMs.value = it.duration }
            }
        }
    }
}
