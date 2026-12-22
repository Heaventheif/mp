package app.player.playback.engine

/**
 * Tracks the controller that owns the active playback hold (§4, multi-controller
 * safety). Holds are owned by the controller that sent ACTION_BEGIN_HOLD:
 *
 *  - END_HOLD from a controller that does not own the active hold is a stale
 *    event and must not terminate the owner's hold (explicit ownership instead
 *    of a global reset);
 *  - a secondary controller disconnecting never touches the hold;
 *  - the owner disconnecting releases the hold (the service then restores the
 *    pre-hold speed; the play state is left as the hold left it because the
 *    disconnect carries no wasPlaying information);
 *  - a new BEGIN_HOLD takes ownership over (a new hold replaces the previous
 *    one, matching PlaybackParamsAuthority.beginHold's restore-then-begin).
 */
internal class HoldOwnership<K : Any> {

    private var owner: K? = null

    val activeOwner: K? get() = owner

    /** ACTION_BEGIN_HOLD succeeded: [controller] owns the hold from now on. */
    fun onBegin(controller: K) {
        owner = controller
    }

    /**
     * ACTION_END_HOLD from [controller]: returns true and releases ownership
     * only when [controller] owns the active hold; every other END_HOLD
     * (no hold active, or a different owner) is stale and ignored.
     */
    fun onEnd(controller: K): Boolean {
        val o = owner ?: return false
        if (o != controller) return false
        owner = null
        return true
    }

    /**
     * Controller disconnected: returns true when the disconnecting controller
     * owned the hold (ownership released; the caller ends the hold).
     */
    fun onDisconnected(controller: K): Boolean {
        val o = owner ?: return false
        if (o != controller) return false
        owner = null
        return true
    }
}
