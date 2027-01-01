package app.player.playback.engine

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import app.player.core.suspendCatching
import app.player.playback.client.EXTRA_MEDIA_TYPE
import app.player.playback.client.declaredInitialSpeed
import app.player.playback.client.declaredSubtitleDelayUs
import app.player.playback.engine.transcode.SmartMediaPlayerManager
import app.player.playback.engine.transcode.TranscodeEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlayerEngineHost(
    private val context: Context,
    internal val deps: PlaybackServiceDeps,
    internal val subtitleDelay: SubtitleDelayHandler,

    private val environmentProvider: () -> TranscodeEnvironment,

    private val scope: CoroutineScope,

    private val rebindSessionPlayer: (SeekFallbackPlayer) -> Unit,
) {

    lateinit var player: SeekFallbackPlayer

    private var seekStepMs = 10_000L
        private set
    lateinit var paramsAuthority: PlaybackParamsAuthority
        private set
    lateinit var audioFx: AudioFx
        private set
    lateinit var resumeTracker: ResumeTracker
        private set
    lateinit var reloadCoord: ReloadCoordinator
        private set
    lateinit var smartManager: SmartMediaPlayerManager
        private set

    private var fxActive = true
    private var offloadEnabled: Boolean? = null

    private var preferFfmpegAudio = false

    private var ffmpegFallbackUri: Uri? = null

    private var preferFfmpegVideo = false

    private var ffmpegVideoFallbackUri: Uri? = null

    private var corePlayerListener: Player.Listener? = null

    fun start() {

        player = SeekFallbackPlayer(
            context, subtitleDelay.factory, deps.appLogger,
            subtitleOffsetUs = { subtitleDelay.offsetUs }
        )

        paramsAuthority = PlaybackParamsAuthority(player) { pitch ->
            player.pitchProcessor.setVoiceAndPitch(null, pitch)
        }

        deps.appScope.launch(Dispatchers.IO) {
            deps.transcodeRepository.cleanupAll()
        }

        audioFx = AudioFx(player, paramsAuthority, deps.appScope, deps.audioFxFlow) { active ->
            fxActive = active
            refreshOffload()
        }

        scope.launch {
            deps.settings.seekStepSeconds.collect { seconds ->
                seekStepMs = seconds * 1_000L
                player.seekStepMs = seekStepMs
            }
        }

        scope.launch {

            var appliedLang: String? = null
            deps.settings.preferredSubLanguage.collect { lang ->
                val initial = appliedLang == null
                val changed = !initial && appliedLang != lang
                appliedLang = lang
                if (!initial && !changed) return@collect
                suspendCatching {
                    val builder = player.trackSelectionParameters.buildUpon()
                        .setPreferredTextLanguage(lang.ifBlank { null })
                        .setSelectUndeterminedTextLanguage(true)
                    if (changed) {
                        builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    }
                    player.trackSelectionParameters = builder.build()
                }
            }
        }

        resumeTracker = ResumeTracker(
            player, deps.playbackState, scope, deps.appScope,

            persistedSpeed = { paramsAuthority.persistedSpeed() },
            log = deps.appLogger,

            onDurationResolved = { key, durationMs ->
                suspendCatching { deps.durationResolver(key, durationMs) }
            }
        )

        reloadCoord = ReloadCoordinator(player, resumeTracker, scope, log = deps.appLogger)

        subtitleDelay.bind(player, reloadCoord)

        smartManager = SmartMediaPlayerManager(
            player, deps.transcodeRepository,

            environment = environmentProvider(),
            reloadGuard = { item, expected -> reloadCoord.replaceCurrentItemGuarded(item, expected) },

            onPreferFfmpegAudio = ::onPreferFfmpegAudioFallback,

            onPreferFfmpegVideo = ::onPreferFfmpegVideoFallback,

            providedScope = scope,

            log = deps.appLogger
        )
        smartManager.attach()

        attachCorePlayerListener()
    }

    private fun attachCorePlayerListener() {
        val listener = object : Player.Listener {

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {

                subtitleDelay.onItemTransitioned(
                    mediaItem?.mediaId,
                    mediaItem?.declaredSubtitleDelayUs()
                )

                val isVideo = mediaItem?.mediaMetadata?.extras?.getInt(EXTRA_MEDIA_TYPE) == 1

                val wantedType =
                    if (isVideo) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC
                if (player.audioAttributes.contentType != wantedType) {
                    suspendCatching {
                        player.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(C.USAGE_MEDIA)
                                .setContentType(wantedType)
                                .build(),
                            true
                        )
                    }
                }
                refreshOffload()

                if (mediaItem != null) {

                    paramsAuthority.onItemTransition(
                        isVideo = isVideo,
                        declaredSpeed = mediaItem.declaredInitialSpeed()
                    )

                    // Queue neighbours carry no declared speed: load their own saved one.
                    if (!isVideo && mediaItem.declaredInitialSpeed() == null) {
                        val id = mediaItem.mediaId
                        scope.launch {
                            suspendCatching {
                                deps.playbackState.saved(id)?.let {
                                    paramsAuthority.onSavedAudioSpeed(id, it.speed)
                                }
                            }
                        }
                    }
                }

                mediaItem?.let { m ->
                    scope.launch {
                        suspendCatching { deps.settings.setSessionMediaKey(m.mediaId) }
                    }
                }

                val newUri = mediaItem?.localConfiguration?.uri

                // An active audio transcode swaps the item URI to its cached resultUri.
                // If that transcode's source needed FFmpeg video decoding, keep the
                // preferFfmpegVideo flag so software video decoding is not torn down.
                val transcoded =
                    if (this@PlayerEngineHost::smartManager.isInitialized) smartManager.currentTranscoded()
                    else null
                val isTranscodeOfVideoFallback =
                    transcoded != null && transcoded.first == ffmpegVideoFallbackUri
                val keepVideoFfmpeg = preferFfmpegVideo &&
                    (newUri == ffmpegVideoFallbackUri ||
                        (isTranscodeOfVideoFallback && newUri == transcoded.second))
                val leftFfmpegItem =
                    newUri == null ||
                        (newUri != ffmpegFallbackUri && !keepVideoFfmpeg)
                if ((preferFfmpegAudio || preferFfmpegVideo) && leftFfmpegItem) {
                    scope.launch {

                        val current = player.currentMediaItem?.localConfiguration?.uri
                        val transcodedNow =
                            if (this@PlayerEngineHost::smartManager.isInitialized) smartManager.currentTranscoded()
                            else null
                        val keepVideoNow = preferFfmpegVideo &&
                            (current == ffmpegVideoFallbackUri ||
                                (transcodedNow != null &&
                                    transcodedNow.first == ffmpegVideoFallbackUri &&
                                    current == transcodedNow.second))
                        val stillLeft = current == null ||
                            (current != ffmpegFallbackUri && !keepVideoNow)
                        if (stillLeft && (preferFfmpegAudio || preferFfmpegVideo)) {
                            // The item left the FFmpeg audio/video fallback path; drop the
                            // audio fallback and keep the video fallback only while valid.
                            suspendCatching {
                                rebuildPlayer(preferFfmpegAudio = false, preferFfmpegVideo = keepVideoNow)
                            }
                        }
                    }
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                refreshOffload()
            }
        }
        corePlayerListener = listener
        player.addListener(listener)
    }

    private fun detachCorePlayerListener(target: SeekFallbackPlayer) {
        corePlayerListener?.let { listener ->
            suspendCatching { target.removeListener(listener) }
            corePlayerListener = null
        }
    }

    private suspend fun onPreferFfmpegAudioFallback(uri: Uri): Boolean = preferFfmpegFallback(
        uri, label = "preferFfmpegAudio", alreadyPreferred = preferFfmpegAudio,
        markUri = { ffmpegFallbackUri = it },
        decoderAvailable = { PlayerFactory.isFfmpegAudioAvailable() }
    ) { rebuildPlayer(preferFfmpegAudio = true) }

    private suspend fun onPreferFfmpegVideoFallback(uri: Uri): Boolean = preferFfmpegFallback(
        uri, label = "preferFfmpegVideo", alreadyPreferred = preferFfmpegVideo,
        markUri = { ffmpegVideoFallbackUri = it },
        decoderAvailable = { PlayerFactory.isFfmpegVideoAvailable() }
    ) { rebuildPlayer(preferFfmpegVideo = true) }

    private suspend fun preferFfmpegFallback(
        uri: Uri,
        label: String,
        alreadyPreferred: Boolean,
        markUri: (Uri?) -> Unit,
        // The audio and the video decoders are separate native libraries and are asked
        // separately, so a missing one never rebuilds the player for its track type.
        decoderAvailable: () -> Boolean,
        rebuild: () -> Boolean
    ): Boolean {
        if (alreadyPreferred) return false
        if (!decoderAvailable()) return false
        if (player.currentMediaItem?.localConfiguration?.uri != uri) return false
        markUri(uri)
        val switched = suspendCatching { rebuild() }.getOrDefault(false)
        if (switched) {
            deps.appLogger.debug(
                "PlaybackService",
                label + " fallback: player rebuilt for " + uri, null
            )
        } else {
            // Rebuild failed: clear the preference marker so recovery can retry.
            markUri(null)
        }
        return switched
    }

    fun rebuildPlayer(
        preferFfmpegAudio: Boolean = this.preferFfmpegAudio,
        preferFfmpegVideo: Boolean = this.preferFfmpegVideo
    ): Boolean {
        if (!this::player.isInitialized) return false
        if (this.preferFfmpegAudio == preferFfmpegAudio &&
            this.preferFfmpegVideo == preferFfmpegVideo
        ) {
            return false
        }
        val old = player

        // Tear down old decoder/AudioTrack first; never share native pitch state across players.
        suspendCatching { old.pause() }
        detachCorePlayerListener(old)

        val snapshot = PlayerRebuildSnapshot.capture(
            old,
            audioFx = if (this::audioFx.isInitialized) audioFx else null,
            smartManager = if (this::smartManager.isInitialized) smartManager else null,
            resumeTracker = if (this::resumeTracker.isInitialized) resumeTracker else null,
            paramsAuthority = if (this::paramsAuthority.isInitialized) paramsAuthority else null
        )

        if (this::smartManager.isInitialized) smartManager.release(keepActiveTranscoded = true)
        var previousDrain: Job? = null
        if (this::resumeTracker.isInitialized) {
            resumeTracker.destroy()
            previousDrain = resumeTracker.drainCompletion()
        }
        if (this::audioFx.isInitialized) audioFx.destroy()

        val newPlayer = SeekFallbackPlayer(
            context, subtitleDelay.factory, deps.appLogger,
            subtitleOffsetUs = { subtitleDelay.offsetUs },
            preferFfmpegAudio = preferFfmpegAudio,
            preferFfmpegVideo = preferFfmpegVideo
        )
        player = newPlayer
        newPlayer.seekStepMs = seekStepMs
        this.preferFfmpegAudio = preferFfmpegAudio
        this.preferFfmpegVideo = preferFfmpegVideo
        if (!preferFfmpegAudio) ffmpegFallbackUri = null
        if (!preferFfmpegVideo) ffmpegVideoFallbackUri = null

        offloadEnabled = null
        fxActive = true
        newPlayer.trackSelectionParameters = snapshot.trackSelectionParameters

        paramsAuthority = PlaybackParamsAuthority(newPlayer) { pitch ->
            newPlayer.pitchProcessor.setVoiceAndPitch(null, pitch)
        }

        paramsAuthority.onAudioFxPitch(snapshot.audioFxPitch)

        snapshot.holdPreSpeed?.let { paramsAuthority.adoptHoldSnapshot(it) }
        audioFx = AudioFx(newPlayer, paramsAuthority, deps.appScope, deps.audioFxFlow) { active ->
            fxActive = active
            refreshOffload()
        }

        snapshot.fxState?.let { audioFx.adoptSnapshotAfterRebind(it) }
        resumeTracker = ResumeTracker(
            newPlayer, deps.playbackState, scope, deps.appScope,
            persistedSpeed = { paramsAuthority.persistedSpeed() },
            log = deps.appLogger,

            onDurationResolved = { key, durationMs ->
                suspendCatching { deps.durationResolver(key, durationMs) }
            },

            inherited = snapshot.trackerState,
            priorDrain = previousDrain
        )

        if (this::reloadCoord.isInitialized) reloadCoord.cancel()
        reloadCoord = ReloadCoordinator(newPlayer, resumeTracker, scope, log = deps.appLogger)

        subtitleDelay.bind(newPlayer, reloadCoord)
        smartManager = SmartMediaPlayerManager(
            newPlayer, deps.transcodeRepository,
            environment = environmentProvider(),
            reloadGuard = { item, expected -> reloadCoord.replaceCurrentItemGuarded(item, expected) },
            onPreferFfmpegAudio = ::onPreferFfmpegAudioFallback,
            onPreferFfmpegVideo = ::onPreferFfmpegVideoFallback,
            providedScope = scope,

            inherited = snapshot.fallbacks,

            initialLastSeenUri = snapshot.lastSeenUri,

            initialTranscoded = snapshot.transcoded,

            log = deps.appLogger
        )
        smartManager.attach()
        attachCorePlayerListener()

        snapshot.restoreQueueInto(newPlayer)

        // The session controller hands the video output to the player it knows about;
        // setPlayer() does not replay it, so move it to the new player before releasing
        // the old one (otherwise decoding can succeed with nothing on screen).
        // transferVideoTargetTo re-attaches the SAME variant the controller used,
        // keeping Holder / SurfaceTextureListener callbacks intact.
        old.transferVideoTargetTo(newPlayer)

        // Bind only after items and surface are in place so the session never sees an empty
        // player (that would emit a null MediaItem transition to clients).
        rebindSessionPlayer(newPlayer)

        suspendCatching { old.release() }

        if (snapshot.items.isNotEmpty()) {
            suspendCatching { newPlayer.prepare() }
        }
        return true
    }

    fun stopPlayback(rebuild: Boolean = true) {
        val p = player
        suspendCatching {
            resumeTracker.saveNow()
            resumeTracker.forgetCurrent()
            p.pause()
            p.stop()
            p.clearMediaItems()
        }
        subtitleDelay.resetDelay()

        if (this::smartManager.isInitialized) smartManager.clearSessionFallbacks()

        if (rebuild && (preferFfmpegAudio || preferFfmpegVideo)) {
            suspendCatching { rebuildPlayer(preferFfmpegAudio = false, preferFfmpegVideo = false) }
        }

        ffmpegFallbackUri = null
        ffmpegVideoFallbackUri = null
    }

    fun destroy() {
        if (this::player.isInitialized) detachCorePlayerListener(player)
        if (this::smartManager.isInitialized) smartManager.release()
        if (this::resumeTracker.isInitialized) resumeTracker.destroy()
        if (this::audioFx.isInitialized) audioFx.destroy()
    }

    fun equalizerInfo(): Bundle = audioFx.equalizerInfo()

    fun remapResumeKey(oldKey: String, newKey: String) {
        resumeTracker.remapKey(oldKey, newKey)
    }

    fun replaceCurrentItem(item: MediaItem, expectedUri: Uri? = null) {
        scope.launch { reloadCoord.replaceCurrentItemGuarded(item, expectedUri) }
    }

    private fun refreshOffload() {
        val isVideo = player.currentMediaItem?.mediaMetadata?.extras
            ?.getInt(EXTRA_MEDIA_TYPE) == 1
        val p = player.playbackParameters
        applyOffload(!isVideo && !fxActive && p.speed == 1f && p.pitch == 1f)
    }

    private fun applyOffload(enabled: Boolean) {
        if (offloadEnabled == enabled) return
        suspendCatching {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setAudioOffloadPreferences(
                    TrackSelectionParameters.AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(
                            if (enabled) TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                            else TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                        )
                        .build()
                )
                .build()
        }.onSuccess {

            offloadEnabled = enabled
        }
    }
}
