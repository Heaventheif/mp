package app.player.data.repo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class DeferredScanScheduler(
    private val bgScope: CoroutineScope,
    private val refreshIfStale: (minIntervalMs: Long) -> Unit,
    private val idleDelayMs: Long = DEFAULT_IDLE_DELAY_MS,

    private val delay: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },

    private val idleMaintenance: suspend () -> Unit = {}
) : app.player.domain.MediaScanCoordinator {
    companion object {

        const val DEFAULT_IDLE_DELAY_MS: Long = 1_000
    }

    // All four flags are read and written only inside [lock]; side effects run outside it.
    private val lock = Any()
    private var uiReadySignalled = false
    private var scheduled = false
    private var startupLaunched = false
    private var resumeScanQueued = false

    override fun requestStartupScan() {
        val launch = synchronized(lock) {
            if (scheduled) return
            scheduled = true
            claimStartupLocked()
        }
        if (launch) launchDeferredScan()
    }

    override fun onUiReady() {
        val launch = synchronized(lock) {
            if (uiReadySignalled) return
            uiReadySignalled = true
            claimStartupLocked()
        }
        if (launch) launchDeferredScan()
    }

    override fun requestResumeScan() {
        synchronized(lock) {
            if (!scheduled || !startupLaunched || resumeScanQueued) return
            resumeScanQueued = true
        }
        bgScope.launch {
            try {
                delay(idleDelayMs)
            } finally {
                synchronized(lock) { resumeScanQueued = false }
            }

            refreshIfStale(DeferredResumeScanMinIntervalMs)
        }
    }

    /** Returns true exactly once, when both signals are present. Caller must hold [lock]. */
    private fun claimStartupLocked(): Boolean {
        if (!scheduled || !uiReadySignalled || startupLaunched) return false
        startupLaunched = true
        return true
    }

    private fun launchDeferredScan() {
        bgScope.launch {
            delay(idleDelayMs)

            refreshIfStale(DeferredScanStartupMinIntervalMs)
            idleMaintenance()
        }
    }
}

const val DeferredResumeScanMinIntervalMs: Long = 15_000

const val DeferredScanStartupMinIntervalMs: Long = 60_000
