package app.player.data.repo

import app.player.core.database.MediaDao
import app.player.core.log.AppLogger
import app.player.core.suspendCatching
import app.player.data.source.MediaStoreScanner
import app.player.data.BlockingProbeRunner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/**
 * Bounded duration probing for SAF rows whose duration is unknown.
 *
 * Owns all probe-specific state (batch lock, failure cooldown, stuck-batch backoff).
 * [scanMutex] is the coordinator's mutex, shared on purpose: every database write made here
 * takes it, so a probe write can never interleave with a refresh/reconciliation.
 * The coordinator decides *when* [run] is called; this class decides *how*.
 */
internal class SafDurationProbe(
    private val mediaDao: MediaDao,
    private val sources: ScanSources,
    private val scanMutex: Mutex,
    private val io: CoroutineDispatcher,
    private val probeTimeoutMs: Long,
    private val elapsedRealtime: () -> Long,
    private val log: AppLogger
) {
    private val consecutiveProbeTimeouts = AtomicInteger(0)
    private val skippedStuckBatches = AtomicInteger(0)

    // Detached scope: a hung blocking probe is not a child of the caller, so the
    // caller can resume after the timeout while the stuck call remains isolated.
    private val probeRunner by lazy { BlockingProbeRunner(CoroutineScope(SupervisorJob() + io), maxStuck = 2) }

    private val probeBatchLock = Mutex()

    // Probe failures are retried after a cooldown instead of on every scan.
    private val probeFailedAt = HashMap<String, Long>()

    private fun rememberProbeFailure(key: String) {
        val now = elapsedRealtime()
        probeFailedAt[key] = now
        if (probeFailedAt.size > 256) {
            probeFailedAt.entries.removeAll { now - it.value >= ProbeFailureCooldownMs }
        }
    }

    suspend fun run() {
        if (!probeBatchLock.tryLock()) return
        try {
            withContext(io) {

                if (consecutiveProbeTimeouts.get() >= 2) {
                    if (skippedStuckBatches.get() < 3) {
                        skippedStuckBatches.incrementAndGet()
                        return@withContext
                    }

                    skippedStuckBatches.set(0)
                }

                // Probe in bounded batches so a refresh makes progress on folders with
                // many unknown-duration SAF files, without blocking the scan unbounded.
                val startAt = elapsedRealtime()
                var batches = 0
                val seenKeys = HashSet<String>()
                while (batches < MaxProbeBatches &&
                    elapsedRealtime() - startAt < ProbeBudgetMs
                ) {
                    // Stuck-probe cap reached: skip the row query and all probing.
                    if (probeRunner.saturated) break
                    // Over-fetch by the cooled-down rows so they cannot fill the page and starve older ones.
                    val batch = sources.safZeroDurationRows(ProbeBatchSize * 4 + probeFailedAt.size)
                    if (batch.isEmpty()) break
                    val now = elapsedRealtime()
                    val fresh = batch.filter { probe ->
                        seenKeys.add(probe.key) &&
                            (probeFailedAt[probe.key]
                                ?.let { now - it < ProbeFailureCooldownMs } != true)
                    }.take(ProbeBatchSize)
                    if (fresh.isEmpty()) break

                    var timeoutsThisRun = 0
                    for (probe in fresh) {
                        val key = probe.key
                        val uri = probe.uri
                        coroutineContext.ensureActive()

                        if (probeRunner.saturated) break
                        val dur = suspendCatching {
                            probeRunner.run(probeTimeoutMs) { sources.probeDurationMs(uri) }
                        }.getOrNull()?.getOrNull()
                        if (dur == null) {
                            rememberProbeFailure(key)
                            consecutiveProbeTimeouts.incrementAndGet()
                            if (++timeoutsThisRun >= 2) break
                            continue
                        }

                        consecutiveProbeTimeouts.set(0)
                        skippedStuckBatches.set(0)
                        probeFailedAt.remove(key)
                        // Writes share scanMutex with refresh() so a probe cannot interleave with a sync.
                        if (dur <= 0) {
                            suspendCatching { scanMutex.withLock { mediaDao.markDurationProbeFailed(key) } }
                                .onFailure { log.warn("LibScan", "markDurationProbeFailed failed", it) }
                        } else {
                            suspendCatching {
                                scanMutex.withLock {
                                    mediaDao.updateDurationIfUnknown(
                                        key, dur,
                                        MediaStoreScanner.dupKey(probe.sizeBytes, dur)
                                    )
                                }
                            }.onFailure { log.warn("LibScan", "updateDuration failed", it) }
                        }
                    }

                    batches++

                    // Last page reached, or circuit breaker tripped: stop early.
                    if (batch.size < ProbeBatchSize || timeoutsThisRun >= 2) break
                }
            }
        } finally {
            probeBatchLock.unlock()
        }
    }

    private companion object {
        const val ProbeBatchSize = 8
        const val MaxProbeBatches = 6
        const val ProbeBudgetMs = 15_000L
        const val ProbeFailureCooldownMs = 10 * 60 * 1000L
    }
}
