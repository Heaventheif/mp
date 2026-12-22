package app.player.playback.engine

internal enum class ResumptionDecision {

    RESUME,

    REJECT_UI_CONTROLLER,

    REJECT_NO_SESSION,

    REJECT_VIDEO_NOT_RESUMABLE
}

internal object ServiceControlPolicy {

    fun rejectBeforeRestore(isUiController: Boolean): Boolean = isUiController

    fun decideAfterRestore(
        hasRestoredItems: Boolean,
        restoredIsVideo: Boolean,
        videoBackgroundAudio: Boolean
    ): ResumptionDecision = when {
        !hasRestoredItems -> ResumptionDecision.REJECT_NO_SESSION
        restoredIsVideo && !videoBackgroundAudio -> ResumptionDecision.REJECT_VIDEO_NOT_RESUMABLE
        else -> ResumptionDecision.RESUME
    }

    fun shouldStopOrphanedVideo(
        uiControllerCount: Int,
        videoBackgroundAudio: Boolean,
        currentIsVideo: Boolean,
        mediaItemCount: Int
    ): Boolean = uiControllerCount == 0 && !videoBackgroundAudio &&
        currentIsVideo && mediaItemCount > 0
}

internal class UiControllerTracker<K> {
    private val connected = HashSet<K>()

    val count: Int get() = connected.size
    val isEmpty: Boolean get() = connected.isEmpty()

    fun onConnected(key: K) {
        connected.add(key)
    }

    fun onDisconnected(key: K): Boolean = connected.remove(key)
}
