package app.player.service

import app.player.media.player.R
import app.player.core.suspendCatching
import app.player.playback.client.SettableFuture
import app.player.playback.client.SessionContract.ACTION_SET_DELAY
import app.player.playback.client.SessionContract.EXTRA_DELAY_US
import app.player.playback.client.SessionContract.ACTION_EQ_INFO
import app.player.playback.client.SessionContract.ACTION_SET_SPEED
import app.player.playback.client.SessionContract.EXTRA_SPEED
import app.player.playback.client.SessionContract.ACTION_BEGIN_HOLD
import app.player.playback.client.SessionContract.EXTRA_HOLD_SPEED
import app.player.playback.client.SessionContract.ACTION_END_HOLD
import app.player.playback.client.SessionContract.EXTRA_HOLD_APPLY_PLAY_STATE
import app.player.playback.client.SessionContract.EXTRA_HOLD_FORWARD
import app.player.playback.client.SessionContract.EXTRA_HOLD_WAS_PLAYING
import app.player.playback.client.SessionContract.ACTION_STOP_PLAYBACK
import app.player.playback.client.SessionContract.EXTRA_EXPECTED_KEY
import app.player.playback.client.SessionContract.ACTION_REMAP_KEY
import app.player.playback.client.SessionContract.ACTION_SET_PITCH
import app.player.playback.client.SessionContract.EXTRA_PITCH
import app.player.playback.client.SessionContract.ACTION_RETRY_NATIVE_PITCH
import app.player.playback.client.SessionContract.EXTRA_OLD_KEY
import app.player.playback.client.SessionContract.EXTRA_NEW_KEY
import app.player.playback.client.SessionContract.ACTION_REPLACE_CURRENT
import app.player.playback.client.SessionContract.EXTRA_REPLACE_ITEM
import app.player.playback.client.SessionContract.ACTION_PAUSE_IF_PLAYING
import app.player.playback.client.SessionContract.ACTION_TOGGLE_PLAY_PAUSE
import app.player.playback.client.SessionContract.ACTION_SEEK_TO_NEXT
import app.player.playback.client.SessionContract.HINT_UI_CONTROLLER
import app.player.playback.client.HoldRestoreStep
import app.player.playback.client.holdRestoreSequence
import app.player.playback.client.immediateFuture
import app.player.playback.client.EXTRA_MEDIA_TYPE
import app.player.playback.engine.ResumptionDecision
import app.player.playback.engine.UiControllerTracker
import app.player.playback.client.togglePlayPause
import app.player.playback.engine.PlaybackParamsAuthority
import app.player.playback.engine.HoldOwnership
import app.player.playback.engine.PlaybackServiceDeps
import app.player.playback.engine.PlaybackServiceHost
import app.player.playback.engine.PlayerEngineHost
import app.player.playback.engine.SeekFallbackPlayer
import app.player.playback.engine.ServiceControlPolicy
import app.player.playback.engine.SubtitleDelayHandler
import app.player.media.subtitle.OffsetSubtitleParserFactory
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private companion object {
        private const val UI_GONE_GRACE_MS = 2_000L
    }

    private lateinit var deps: PlaybackServiceDeps
    private lateinit var subtitleDelay: SubtitleDelayHandler

    private lateinit var engineHost: PlayerEngineHost
    private var session: MediaSession? = null
    private var sessionEpoch = 0

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var videoBgAudio = false

    private val uiTracker = UiControllerTracker<MediaSession.ControllerInfo>()
    private var orphanJob: Job? = null

    // §4 multi-controller hold safety: the controller that owns the active hold.
    private val holdOwnership = HoldOwnership<MediaSession.ControllerInfo>()

    private val createdAtElapsedMs = android.os.SystemClock.elapsedRealtime()

    private val player: SeekFallbackPlayer get() = engineHost.player
    private val paramsAuthority: PlaybackParamsAuthority get() = engineHost.paramsAuthority

    override fun onCreate() {
        super.onCreate()
        deps = (application as PlaybackServiceHost).playbackServiceDeps
        sessionEpoch = deps.transcodeRepository.beginSession()

        deps.appLogger.debug(
            "PlaybackDiag",
            "service onCreate at elapsedRealtime=" + createdAtElapsedMs + "ms"
        )

        subtitleDelay = SubtitleDelayHandler(
            OffsetSubtitleParserFactory(
                DefaultSubtitleParserFactory(),
                app.player.core.android.IcuCharsetDetector()
            )
        )

        engineHost = PlayerEngineHost(
            context = this,
            deps = deps,
            subtitleDelay = subtitleDelay,

            environmentProvider = { ContextTranscodeEnvironment(this) },
            scope = serviceScope,

            rebindSessionPlayer = { p -> session?.setPlayer(p) }
        )

        // NATIVE-1: start the pitch-shift native load on IO so marker file I/O
        // overlaps service setup. PlayerFactory.create() still calls
        // ensureLoaded() on Main and waits on the same lock, so the one-time
        // load is not fully off the main thread; PlayerFactory must keep that
        // wait so the processor never sees a premature "not available" state.
        // The libc++_shared.so constructor crash still needs a device tombstone.
        serviceScope.launch(Dispatchers.IO) {
            app.player.media.dsp.PitchShiftNative.ensureLoaded(
                this@PlaybackService, deps.appLogger
            )
        }

        engineHost.start()

        serviceScope.launch {
            deps.settings.videoBackgroundAudio.collect { videoBgAudio = it }
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        } ?: PendingIntent.getActivity(

            this, 0, Intent(Intent.ACTION_MAIN).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE
        )

        session = MediaSession.Builder(this, engineHost.player)
            .setSessionActivity(sessionActivity)
            .setCallback(ServiceCallback())
            .setMediaButtonPreferences(mediaButtonPreferences())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {

        super.onTaskRemoved(rootIntent)
        val p = session?.player

        val isVideo = p?.currentMediaItem?.mediaMetadata?.extras?.getInt(EXTRA_MEDIA_TYPE) == 1
        if (p != null && isVideo && p.mediaItemCount > 0 && !videoBgAudio) {

            engineHost.stopPlayback(rebuild = false)
            stopSelf()
            return
        }

        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 ||
            p.playbackState == Player.STATE_ENDED || p.playbackState == Player.STATE_IDLE
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {

        if (this::engineHost.isInitialized) engineHost.destroy()
        if (this::deps.isInitialized) {

            val epoch = sessionEpoch
            deps.appScope.launch(Dispatchers.IO) {
                deps.transcodeRepository.endSessionIfCurrent(epoch)
            }
        }
        session?.run {
            player.release()
            release()
        }
        session = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private inner class ServiceCallback : MediaSession.Callback {

        override fun onConnect(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val ownApp = isOwnApp(controller)
            val trustedSystem = mediaSession.isMediaNotificationController(controller) ||
                mediaSession.isAutomotiveController(controller) ||
                mediaSession.isAutoCompanionController(controller)
            if (!ownApp && !trustedSystem) {
                return MediaSession.ConnectionResult.reject()
            }
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(mediaSession)

            if (ownApp) {
                val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    .buildUpon()
                    .add(SessionCommand(ACTION_SET_DELAY, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_EQ_INFO, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SET_SPEED, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SET_PITCH, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_RETRY_NATIVE_PITCH, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_BEGIN_HOLD, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_END_HOLD, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_STOP_PLAYBACK, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_REMAP_KEY, Bundle.EMPTY))

                    .add(SessionCommand(ACTION_REPLACE_CURRENT, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_PAUSE_IF_PLAYING, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_TOGGLE_PLAY_PAUSE, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SEEK_TO_NEXT, Bundle.EMPTY))
                    .build()
                builder.setAvailableSessionCommands(sessionCommands)
            }
            return builder.build()
        }

        override fun onPostConnect(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ) {
            if (isUiController(controller)) {

                deps.appLogger.debug(
                    "PlaybackDiag",
                    "ui controller connected, service age=" +
                        (android.os.SystemClock.elapsedRealtime() - createdAtElapsedMs) + "ms"
                )
                uiTracker.onConnected(controller)
                orphanJob?.cancel()
            }
        }

        override fun onDisconnected(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ) {

            // A secondary controller disconnecting must not terminate another
            // controller's hold; only the owner's disconnect ends the hold.
            if (holdOwnership.onDisconnected(controller)) {
                releaseHoldForDisconnectedOwner()
            }

            if (uiTracker.onDisconnected(controller) && uiTracker.isEmpty) {
                scheduleStopIfOrphanedVideo()
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture<MediaSession.MediaItemsWithStartPosition>()

            if (ServiceControlPolicy.rejectBeforeRestore(isUiController(controller))) {
                future.setException(IllegalStateException("ui controller does not resume"))
                return future
            }

            serviceScope.launch(start = CoroutineStart.ATOMIC) {
                try {
                    val restored = suspendCatching { deps.sessionRestorer.restore() }.getOrNull()

                    val restoredIsVideo = restored?.mediaItems
                        ?.getOrNull(restored.startIndex)
                        ?.mediaMetadata?.extras?.getInt(EXTRA_MEDIA_TYPE) == 1
                    val decision = ServiceControlPolicy.decideAfterRestore(
                        hasRestoredItems = restored != null && restored.mediaItems.isNotEmpty(),
                        restoredIsVideo = restoredIsVideo,
                        videoBackgroundAudio = videoBgAudio
                    )
                    if (restored == null || decision != ResumptionDecision.RESUME) {
                        future.setException(IllegalStateException("resumption rejected: $decision"))
                    } else {

                        deps.sessionRestorer.lastRestoredVideoSpeed?.let {
                            suspendCatching {
                                paramsAuthority.onRestoredVideoSpeed(it, restoredIsVideo)
                            }
                        }
                        future.set(restored)
                    }
                } catch (t: Throwable) {
                    suspendCatching { future.setException(t) }
                    if (t is CancellationException) throw t
                }
            }
            return future
        }

        @Suppress("WrongConstant")
        override fun onCustomCommand(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            extras: Bundle
        ): ListenableFuture<SessionResult> {
            // Defense in depth: trusted system controllers may connect for transport
            // controls, but custom app commands are reserved to our own app.
            if (!isOwnApp(controller)) {
                return immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
            }
            return when (customCommand.customAction) {
                ACTION_SET_DELAY -> {

                    subtitleDelay.onSetDelay(
                        extras.getLong(EXTRA_DELAY_US).coerceIn(-30_000_000L, 30_000_000L)
                    )
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_EQ_INFO -> {
                    val info = engineHost.equalizerInfo()
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, info))
                }

                ACTION_SET_SPEED -> {

                    val requested = extras.getFloat(EXTRA_SPEED)
                    paramsAuthority.onSpeedRequest(requested)
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_SET_PITCH -> {

                    // Live DSP update during pitch drags; debounced persistence
                    // follows through the DataStore flow.
                    val requested = extras.getFloat(EXTRA_PITCH)
                    paramsAuthority.onManualPitch(requested)
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_RETRY_NATIVE_PITCH -> {
                    // Blocking file delete + System.loadLibrary + probe: keep off
                    // the CPU pool and off the main thread.
                    deps.appScope.launch(Dispatchers.IO) {
                        app.player.media.dsp.PitchShiftNative.retryLoad(
                            applicationContext, deps.appLogger
                        )
                    }
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_BEGIN_HOLD -> {

                    val holdSpeed = extras.getFloat(EXTRA_HOLD_SPEED)
                    if (paramsAuthority.beginHold(holdSpeed)) {
                        holdOwnership.onBegin(controller)
                    } else {
                        deps.appLogger.debug(
                            "PlaybackDiag",
                            "begin_hold rejected invalid speed: " + holdSpeed
                        )
                    }
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_END_HOLD -> {

                    // Only the controller that owns the active hold may end it; a
                    // stale END_HOLD (owner already disconnected, or another
                    // controller's hold active) must not terminate it.
                    if (holdOwnership.onEnd(controller) && paramsAuthority.holdActive) {
                        val applyPlayState =
                            extras.getBoolean(EXTRA_HOLD_APPLY_PLAY_STATE, false)
                        val forward = extras.getBoolean(EXTRA_HOLD_FORWARD, false)
                        val wasPlaying = extras.getBoolean(EXTRA_HOLD_WAS_PLAYING, false)
                        holdRestoreSequence().forEach { step ->
                            when (step) {
                                HoldRestoreStep.RESTORE_SPEED ->
                                    paramsAuthority.restoreHoldSpeed()
                                HoldRestoreStep.RESTORE_PLAY_STATE -> if (applyPlayState) {

                                    suspendCatching {
                                        if (forward) {
                                            if (!wasPlaying) player.pause()
                                        } else if (wasPlaying) {
                                            player.play()
                                        }
                                    }
                                }
                                HoldRestoreStep.CLEAR_TRANSIENT ->
                                    paramsAuthority.clearHoldTransient()
                            }
                        }
                    }
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_STOP_PLAYBACK -> {

                    val expected = extras.getString(EXTRA_EXPECTED_KEY)
                    val current = player.currentMediaItem?.mediaId
                    if (expected == null || current == null || current == expected) {
                        engineHost.stopPlayback()
                    }
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_REMAP_KEY -> {

                    val oldKey = extras.getString(EXTRA_OLD_KEY)
                    val newKey = extras.getString(EXTRA_NEW_KEY)
                    if (oldKey != null && newKey != null) {
                        engineHost.remapResumeKey(oldKey, newKey)
                    }
                    immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                ACTION_REPLACE_CURRENT -> {

                    val itemBundle = extras.getBundle(EXTRA_REPLACE_ITEM)
                    val expected = extras.getString(EXTRA_EXPECTED_KEY)
                    val newItem = itemBundle?.let { runCatching { MediaItem.fromBundle(it) }.getOrNull() }
                    if (newItem == null) {
                        immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
                    } else {
                        val currentId = player.currentMediaItem?.mediaId
                        val currentUri = player.currentMediaItem?.localConfiguration?.uri
                        if (expected == null || currentId == expected) {
                            engineHost.replaceCurrentItem(newItem, currentUri)
                        }
                        immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                }

                ACTION_PAUSE_IF_PLAYING, ACTION_TOGGLE_PLAY_PAUSE, ACTION_SEEK_TO_NEXT ->
                    runPlayerAction(customCommand.customAction)

                else -> immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
        }

        @Suppress("WrongConstant")
        private fun runPlayerAction(action: String): ListenableFuture<SessionResult> {
            when (action) {
                ACTION_PAUSE_IF_PLAYING -> pauseIfPlaying()
                ACTION_TOGGLE_PLAY_PAUSE -> togglePlayPause()
                ACTION_SEEK_TO_NEXT -> seekToNext()
                else -> return immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
            return immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun isOwnApp(c: MediaSession.ControllerInfo): Boolean =
        c.uid == android.os.Process.myUid()

    /**
     * The hold owner disconnected without END_HOLD: restore the pre-hold speed
     * and clear the transient state. The play state is left as the hold left it
     * (the disconnect carries no wasPlaying information).
     */
    private fun releaseHoldForDisconnectedOwner() {
        if (!paramsAuthority.holdActive) return
        deps.appLogger.debug(
            "PlaybackDiag",
            "hold owner disconnected; restoring pre-hold speed"
        )
        paramsAuthority.restoreHoldSpeed()
        paramsAuthority.clearHoldTransient()
    }

    private fun isUiController(c: MediaSession.ControllerInfo): Boolean =
        isOwnApp(c) && c.connectionHints.getBoolean(HINT_UI_CONTROLLER, false)

    /** Grace period before an orphaned video is stopped; internal for tuning. */
    internal var uiGoneGraceMs: Long = UI_GONE_GRACE_MS

    private fun scheduleStopIfOrphanedVideo() {
        orphanJob?.cancel()
        orphanJob = serviceScope.launch {
            delay(uiGoneGraceMs)
            val isVideo = player.currentMediaItem?.mediaMetadata?.extras
                ?.getInt(EXTRA_MEDIA_TYPE) == 1
            if (ServiceControlPolicy.shouldStopOrphanedVideo(
                    uiControllerCount = uiTracker.count,
                    videoBackgroundAudio = videoBgAudio,
                    currentIsVideo = isVideo,
                    mediaItemCount = player.mediaItemCount
                )
            ) engineHost.stopPlayback()
        }
    }

    private fun pauseIfPlaying() {
        suspendCatching {
            // playWhenReady also covers buffering, which would otherwise start playing in the background.
            if (player.playWhenReady) player.pause()
        }
    }

    private fun mediaButtonPreferences(): List<CommandButton> {

        fun button(icon: Int, command: Int, name: String) =
            CommandButton.Builder(icon)
                .setPlayerCommand(command)
                .setDisplayName(name)
                .build()
        return listOf(
            button(CommandButton.ICON_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS, getString(R.string.previous)),
            button(CommandButton.ICON_PLAY, Player.COMMAND_PLAY_PAUSE, getString(R.string.play)),
            button(CommandButton.ICON_NEXT, Player.COMMAND_SEEK_TO_NEXT, getString(R.string.next))
        )
    }

    private fun togglePlayPause() {

        player.togglePlayPause()
    }

    private fun seekToNext() {
        player.seekToNext()
    }
}
