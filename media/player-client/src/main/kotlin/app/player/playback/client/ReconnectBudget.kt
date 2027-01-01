package app.player.playback.client

/** Caps automatic reconnects per time window so a crashing service cannot loop. */
internal class ReconnectBudget(
    private val maxAttempts: Int = 3,
    private val windowMs: Long = 60_000L
) {
    private val attempts = ArrayDeque<Long>()

    fun tryAcquire(nowMs: Long): Boolean {
        while (attempts.isNotEmpty() && nowMs - attempts.first() >= windowMs) attempts.removeFirst()
        if (attempts.size >= maxAttempts) return false
        attempts.addLast(nowMs)
        return true
    }
}
