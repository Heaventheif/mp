package app.player.playback.client

object LeavePausePolicy {

    enum class Decision {

        REUSE_CONNECTION,

        SKIP,

        ONE_SHOT_COMMAND
    }

    fun decide(connectionActive: Boolean, controllerReady: Boolean, connectFailed: Boolean): Decision =
        when {
            !connectionActive -> Decision.ONE_SHOT_COMMAND
            controllerReady -> Decision.REUSE_CONNECTION
            connectFailed -> Decision.SKIP
            else -> Decision.REUSE_CONNECTION
        }
}
