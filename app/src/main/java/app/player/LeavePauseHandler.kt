package app.player

import android.app.Activity
import app.player.playback.client.SessionContract
import app.player.playback.client.LeavePausePolicy
import app.player.playback.client.OneShotSessionCommand
import app.player.feature.video.PipStateHolder

class LeavePauseHandler(
    private val activity: Activity,
    private val container: AppContainer,

    private val appLogger: app.player.core.log.AppLogger =
        container.appLogger
) {

    fun pauseVideoIfPlaying(pip: PipStateHolder, videoBackgroundAudio: Boolean?) {

        if (pip.inPip.value || container.floatingState.active.value) return
        // onUserLeaveHint can fire before onPictureInPictureModeChanged(true) is dispatched.
        if (android.os.Build.VERSION.SDK_INT >= 24 && activity.isInPictureInPictureMode) return
        // Wait for the stored setting before deciding to pause or keep playing.
        if (!(pip.videoActive && videoBackgroundAudio == false)) return
        val conn = container.rootHost.activePlayerConnection
        if (conn == null) {
            OneShotSessionCommand.send(
                activity, ::playbackSessionToken, SessionContract.ACTION_PAUSE_IF_PLAYING,
                log = appLogger
            )
            return
        }
        when (
            LeavePausePolicy.decide(
                connectionActive = true,
                controllerReady = conn.controllerReady,
                connectFailed = conn.connectFailed.value
            )
        ) {
            LeavePausePolicy.Decision.REUSE_CONNECTION ->
                conn.sendSessionCommand(SessionContract.ACTION_PAUSE_IF_PLAYING)

            LeavePausePolicy.Decision.SKIP -> Unit

            LeavePausePolicy.Decision.ONE_SHOT_COMMAND ->
                OneShotSessionCommand.send(
                    activity, ::playbackSessionToken, SessionContract.ACTION_PAUSE_IF_PLAYING,
                    log = appLogger
                )
        }
    }
}
