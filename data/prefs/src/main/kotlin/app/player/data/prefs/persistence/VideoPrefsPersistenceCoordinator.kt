package app.player.data.prefs.persistence

import app.player.core.log.AppLogger
import app.player.core.model.VideoPrefs
import app.player.core.suspendCatching
import app.player.domain.VideoPreferencesRepository
import app.player.domain.VideoPrefsPersistence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * Narrow row-store seam so the coordinator is deterministically testable on the JVM.
 * The production adapter is [RoomVideoPrefsRowStore]; tests use fakes.
 */
interface VideoPrefsRowStore {
    suspend fun read(key: String): VideoPrefs?

    suspend fun write(key: String, prefs: VideoPrefs)
}

/** Room-backed row store: the only production full-row writer remains the DAO upsert. */
class RoomVideoPrefsRowStore(
    private val repo: VideoPreferencesRepository
) : VideoPrefsRowStore {
    override suspend fun read(key: String): VideoPrefs = repo.get(key)

    override suspend fun write(key: String, prefs: VideoPrefs) = repo.save(key, prefs)
}

/**
 * D-23 (approved) app-scoped persistence coordinator for `video_prefs`.
 *
 *  - App-scoped: constructed with the application scope, outlives every screen/VM
 *    (RISK-6: durable subtitle choices no longer ride the video screen lifetime).
 *  - ONLY full-row writer for ongoing user updates: the debounced UI autosave path
 *    and durable external-subtitle results both funnel through one serialized
 *    writer coroutine. PlayerConnection produces durable results but never writes.
 *  - Stale-write rejection: a durable extSubUri recorded after a snapshot was
 *    captured wins over that snapshot's extSubUri (S2).
 *  - Rename remap: pending work is re-keyed (and late offers redirected) when the
 *    media key changes, before the storage rekey is committed (S4).
 *  - Bounded retry: a failing write is attempted once per drain pass (with its
 *    own maxAttempts) and then skipped until a later event, instead of spinning
 *    the single writer coroutine; a failing read never degrades to defaults.
 */
class VideoPrefsPersistenceCoordinator(
    private val scope: CoroutineScope,
    private val store: VideoPrefsRowStore,
    private val log: AppLogger = app.player.core.log.NoopAppLogger,
    private val debounceMs: Long = 300L,
    private val maxAttempts: Int = 3,
    private val retryDelayMs: Long = 100L
) : VideoPrefsPersistence {

    /** Explicit outcome of a retried row write; `null` used to conflate failure and supersede. */
    private sealed class WriteOutcome<out T> {
        data class Ok<T>(val value: T) : WriteOutcome<T>()
        data object Superseded : WriteOutcome<Nothing>()
        data object Failed : WriteOutcome<Nothing>()
    }

    /**
     * Distinguishes "row genuinely absent" (Ok(null)) from "read failed" (Failed).
     * Only the former may fall back to a fresh VideoPrefs(); a failed read must
     * never be treated as an absent row, or the durable write would wipe the row.
     */
    private sealed class ReadOutcome {
        data class Ok(val prefs: VideoPrefs?) : ReadOutcome()
        data object Failed : ReadOutcome()
    }

    private sealed class Event {
        class Offer : Event()
        class Durable(
            val key: String,
            val uri: String?,
            val seq: Long,
            val done: CompletableDeferred<Boolean>
        ) : Event()

        class Rename(
            val oldKey: String,
            val newKey: String,
            val done: CompletableDeferred<Boolean>
        ) : Event()

        class PrepareRename(
            val pairs: List<Pair<String, String>>,
            val held: MutableSet<String>,
            val done: CompletableDeferred<Boolean>
        ) : Event()

        class CommitRename(
            val pairs: List<Pair<String, String>>,
            val held: MutableSet<String>,
            val done: CompletableDeferred<Boolean>
        ) : Event()

        class RollbackRename(
            val pairs: List<Pair<String, String>>,
            val held: MutableSet<String>,
            val done: CompletableDeferred<Boolean>
        ) : Event()

        class Flush(val done: CompletableDeferred<Boolean>) : Event()
    }

    private class Slot {
        var pending: VideoPrefs? = null
        var pendingSeq: Long = 0L
        var durableUri: String? = null
        var durableSeq: Long = 0L

        /** Durable intent parked because its base read (or write) failed; retried on later events. */
        var durableNeedsWrite: Boolean = false

        /** extSubUri value known to be in the row after our last write (unknown until first write). */
        var rowExtSubUriKnown: Boolean = false
        var rowExtSubUri: String? = null

        fun hasState(): Boolean =
            pending != null || durableNeedsWrite || durableSeq != 0L || rowExtSubUriKnown
    }

    private val lock = Any()
    private val slots = LinkedHashMap<String, Slot>()
    private val renames = HashMap<String, String>()

    /**
     * Ref-counted keys with an in-flight two-phase rename: while > 0 the writer
     * neither drains those slots nor records the mapping, so a failed/cancelled
     * Room transaction leaves old-key work intact. A count (not a set) keeps a
     * nested/overlapping pair list from releasing the guard early.
     */
    private val transitionCounts = HashMap<String, Int>()
    private var seqCounter = 0L

    // UNLIMITED: barrier events (Durable/Rename/Flush) must never conflate away.
    private val signal = Channel<Event>(Channel.UNLIMITED)

    private val _persisted = MutableSharedFlow<Pair<String, VideoPrefs>>(extraBufferCapacity = 64)
    override val persisted: SharedFlow<Pair<String, VideoPrefs>> = _persisted

    private val worker: Job = scope.launch { writeLoop() }.also { job ->
        // Runs even when the scope is cancelled before writeLoop starts.
        job.invokeOnCompletion { failPendingWaiters() }
    }

    override fun offerSnapshot(key: String, prefs: VideoPrefs): Boolean = synchronized(lock) {
        if (!worker.isActive) return false
        // Store under the RENAME-RESOLVED key: a late offer under a dead key
        // must land in the live slot, or the writer can never match it.
        val resolvedKey = resolveRenamesLocked(key)
        val existing = slots[resolvedKey]
        val previousPending = existing?.pending
        val previousSeq = existing?.pendingSeq ?: 0L
        val slot = existing ?: slotFor(resolvedKey)
        slot.pending = prefs
        slot.pendingSeq = ++seqCounter
        if (signal.trySend(Event.Offer()).isSuccess) {
            true
        } else {
            // The worker is stopped: do not accept a write that can never be persisted.
            slot.pending = previousPending
            slot.pendingSeq = previousSeq
            if (existing == null && !slot.hasState()) slots.remove(resolvedKey)
            false
        }
    }

    override fun pendingSnapshotFor(key: String): VideoPrefs? = synchronized(lock) {
        slots[resolveRenamesLocked(key)]?.pending
    }

    override suspend fun applyDurableExtSubUri(key: String, uri: String?) {
        val seq = synchronized(lock) { ++seqCounter }
        val done = CompletableDeferred<Boolean>()
        if (!signal.trySend(Event.Durable(key, uri, seq, done)).isSuccess) {
            throw CancellationException("video prefs coordinator is stopped")
        }
        if (!done.await()) throw CancellationException("video prefs durable update was cancelled")
    }

    override suspend fun onMediaKeyRenamed(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        val done = CompletableDeferred<Boolean>()
        if (!signal.trySend(Event.Rename(oldKey, newKey, done)).isSuccess) {
            throw CancellationException("video prefs coordinator is stopped")
        }
        if (!done.await()) throw CancellationException("video prefs rename was cancelled")
    }

    override suspend fun <R> withMediaKeyRenames(
        pairs: List<Pair<String, String>>,
        commit: suspend () -> R
    ): R {
        val effective = pairs.filter { (o, n) -> o != n }.distinct()
        if (effective.isEmpty()) return commit()

        val prepared = CompletableDeferred<Boolean>()
        // Exact keys parked by Prepare. Commit/Rollback release these, because a
        // rename handled in between can change how the pairs resolve.
        val held = HashSet<String>()
        if (!signal.trySend(Event.PrepareRename(effective, held, prepared)).isSuccess) {
            throw CancellationException("video prefs coordinator is stopped before rename prepare")
        }

        var preparedOk = false
        var succeeded = false
        try {
            // Wait for Prepare to finish even if this caller is cancelled, so the
            // outcome is known and an acquired guard can always be rolled back.
            preparedOk = withContext(NonCancellable) { prepared.await() }
            if (!preparedOk) {
                throw CancellationException("video prefs rename prepare was cancelled")
            }
            // Never run the transaction unprotected after caller cancellation.
            currentCoroutineContext().ensureActive()
            val result = commit()
            succeeded = true
            return result
        } finally {
            // NonCancellable: even a cancelled commit must release the transition
            // guard through RollbackRename, or the key would be stuck forever.
            if (preparedOk) {
                withContext(NonCancellable) {
                    val done = CompletableDeferred<Boolean>()
                    val event = if (succeeded) {
                        Event.CommitRename(effective, held, done)
                    } else {
                        Event.RollbackRename(effective, held, done)
                    }
                    if (signal.trySend(event).isSuccess) done.await()
                }
            }
        }
    }

    override suspend fun flushNow() {
        val done = CompletableDeferred<Boolean>()
        if (!signal.trySend(Event.Flush(done)).isSuccess) {
            throw CancellationException("video prefs coordinator is stopped")
        }
        if (!done.await()) throw CancellationException("video prefs flush was cancelled")
    }

    private fun slotFor(key: String): Slot = slots.getOrPut(key) { Slot() }

    /** Drops clean idle slots beyond the cap; the row cache can be re-read from storage. */
    private fun trimSlotsLocked() {
        if (slots.size <= MAX_SLOTS) return
        val iter = slots.entries.iterator()
        while (iter.hasNext() && slots.size > MAX_SLOTS) {
            val entry = iter.next()
            val slot = entry.value
            if (slot.pending == null && !slot.durableNeedsWrite && !isInTransitionLocked(entry.key)) {
                iter.remove()
            }
        }
    }

    /** Follows rename chains old -> mid -> new. Callers hold [lock]. */
    private fun resolveRenamesLocked(key: String): String {
        var cur = key
        var guard = 0
        while (true) {
            val next = renames[cur] ?: return cur
            cur = next
            if (++guard > 64) return cur
        }
    }

    private suspend fun writeLoop() {
        try {
            while (true) {
                val event = signal.receive()
                when (event) {
                    is Event.Offer -> {
                        // Fixed debounce window: continuous offers cannot postpone the
                        // write forever. Events that arrive inside the window are still
                        // handled in order before the pending snapshots drain.
                        waitForOfferWindow()
                        writeAllPendingSlots()
                        flushPendingDurable(null)
                    }
                    else -> handle(event)
                }
            }
        } finally {
            failPendingWaiters()
        }
    }

    /** Releases queued barrier waiters with a false outcome when the worker stops. */
    private fun failPendingWaiters() {
        signal.close()
        while (true) {
            val pending = signal.tryReceive().getOrNull() ?: break
            completeWaiter(pending, handled = false)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun waitForOfferWindow() = coroutineScope {
        val windowDone = CompletableDeferred<Unit>()
        val timer = launch {
            delay(debounceMs)
            windowDone.complete(Unit)
        }
        try {
            while (true) {
                val next = select<Event?> {
                    windowDone.onAwait { null }
                    signal.onReceive { it }
                } ?: break
                handle(next)
            }
        } finally {
            timer.cancel()
        }
    }

    private fun completeWaiter(event: Event, handled: Boolean) {
        when (event) {
            is Event.Durable -> event.done.complete(handled)
            is Event.Rename -> event.done.complete(handled)
            is Event.PrepareRename -> event.done.complete(handled)
            is Event.CommitRename -> event.done.complete(handled)
            is Event.RollbackRename -> event.done.complete(handled)
            is Event.Flush -> event.done.complete(handled)
            else -> Unit
        }
    }

    /** Handles a non-offer event; offers are already recorded in the slots. */
    private suspend fun handle(event: Event) {
        var handled = false
        try {
            when (event) {
                is Event.Offer -> Unit
                is Event.Durable -> writeDurable(event)
                is Event.Rename -> applyRename(event.oldKey, event.newKey)
                is Event.PrepareRename -> prepareRename(event)
                is Event.CommitRename -> commitRename(event)
                is Event.RollbackRename -> rollbackRename(event)
                is Event.Flush -> {
                    writeAllPendingSlots()
                    flushPendingDurable(null)
                }
            }
            handled = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            log.warn(TAG, "persistence op failed: $event", failure)
        } finally {
            completeWaiter(event, handled)
        }
    }

    /**
     * Drains pending snapshots. A key whose write fails in THIS pass (after its
     * own maxAttempts) is recorded in [failedInPass] and skipped for the rest of
     * the pass, so a persistently failing row store can no longer spin this loop
     * and freeze the single writer coroutine. A newer offer for the same key gets
     * a fresh pendingSeq and is retried within the same pass; the failed key is
     * retried by the next Offer/Durable/Flush event.
     */
    private suspend fun writeAllPendingSlots(keysFilter: Set<String>? = null) {
        val failedInPass = HashMap<String, Long>()
        var passes = 0
        while (true) {
            val batch = synchronized(lock) {
                slots.entries
                    .filter { it.value.pending != null }
                    .filter { keysFilter == null || it.key in keysFilter }
                    // Two-phase rename: keys with an in-flight rekey transaction are
                    // parked (not drained) so their writes land under the key that
                    // actually survives the transaction.
                    .filter { !isInTransitionLocked(it.key) }
                    .map { it.key to it.value.pending!! }
                    // Skip keys already failed with THIS pendingSeq in this pass.
                    .filter { failedInPass[it.first] != (slots[it.first]?.pendingSeq ?: -1L) }
            }
            if (batch.isEmpty()) return
            var wroteAny = false
            for ((key, prefs) in batch) {
                val seq = synchronized(lock) { slots[key]?.pendingSeq }
                if (writeSnapshot(key, prefs)) {
                    wroteAny = true
                } else {
                    // Record (key -> seq) so this exact snapshot is not reselected
                    // for the rest of the pass; a newer offer retries normally.
                    synchronized(lock) {
                        val slot = slots[key]
                        if (slot != null && slot.pending != null) {
                            failedInPass[key] = slot.pendingSeq
                        }
                    }
                }
            }
            // Defensive: if a batch somehow survives its own write pass (a slot
            // that can never be matched), give up instead of spinning forever.
            if (++passes > MAX_DRAIN_PASSES) {
                log.warn(TAG, "pending snapshot batch did not drain; giving up this pass")
                return
            }
            if (!wroteAny) return
        }
    }

    /** Writes one pending snapshot; false = failed (or superseded), true = written. */
    private suspend fun writeSnapshot(key: String, prefs: VideoPrefs): Boolean {
        class Plan(val effKey: String, val row: VideoPrefs, val capturedSeq: Long)
        val plan = synchronized(lock) {
            // `key` comes from the slots map (already rename-resolved), so this is a
            // direct lookup; a slot that vanished (renamed away mid-batch) is a no-op.
            val slot = slots[key] ?: return true
            // Superseded by a newer offer: skip, the loop writes the newer one.
            if (slot.pending !== prefs) return true
            val capturedSeq = slot.pendingSeq
            // S2: a durable extSubUri recorded AFTER this snapshot wins over its field.
            // A parked durable intent also wins: a snapshot offered while that durable
            // write was retrying may have been captured before the UI saw the choice.
            val durableWins = slot.durableNeedsWrite ||
                (slot.durableSeq > slot.pendingSeq && slot.durableUri != prefs.extSubUri)
            val row = if (durableWins) prefs.copy(extSubUri = slot.durableUri) else prefs
            slot.pending = null
            // Where the row lands: still resolve, in case a rename was recorded after
            // this slot was created.
            Plan(resolveRenamesLocked(key), row, capturedSeq)
        }
        return when (val result = writeWithRetry(plan.effKey) {
            store.write(plan.effKey, plan.row)
            plan.row
        }) {
            is WriteOutcome.Ok -> {
                synchronized(lock) {
                    val slot = slotFor(plan.effKey)
                    slot.rowExtSubUriKnown = true
                    slot.rowExtSubUri = result.value.extSubUri
                    // The written row carries the durable intent for this key; a
                    // parked durable retry is no longer needed.
                    if (slot.durableNeedsWrite && result.value.extSubUri == slot.durableUri) {
                        slot.durableNeedsWrite = false
                    }
                    trimSlotsLocked()
                }
                _persisted.tryEmit(plan.effKey to result.value)
                true
            }
            WriteOutcome.Superseded -> true
            WriteOutcome.Failed -> {
                // Terminal failure: put the snapshot back so a later flush retries
                // it, unless a newer offer already replaced it. Keep the captured
                // seq on the slot so a durableSeq > pendingSeq comparison stays valid.
                synchronized(lock) {
                    val slot = slotFor(plan.effKey)
                    if (slot.pending == null) {
                        slot.pending = prefs
                        slot.pendingSeq = maxOf(slot.pendingSeq, plan.capturedSeq)
                    }
                }
                false
            }
        }
    }

    private suspend fun writeDurable(event: Event.Durable) {
        val effKey = synchronized(lock) { resolveRenamesLocked(event.key) }
        if (synchronized(lock) { isInTransitionLocked(effKey) }) {
            // Two-phase rename in flight: record the intent on the slot now and let
            // Commit/Rollback wake the writer to apply it under the surviving key.
            synchronized(lock) {
                val slot = slotFor(effKey)
                if (event.seq >= slot.durableSeq) {
                    slot.durableUri = event.uri
                    slot.durableSeq = event.seq
                    slot.durableNeedsWrite = true
                }
            }
            return
        }
        val skip = synchronized(lock) {
            val slot = slotFor(effKey)
            // S3: the row already carries this exact value, nothing else is pending,
            // and no durable intent is parked from an earlier failed read/write.
            slot.pending == null && !slot.durableNeedsWrite &&
                slot.rowExtSubUriKnown && slot.rowExtSubUri == event.uri
        }
        if (skip) {
            synchronized(lock) {
                val slot = slotFor(effKey)
                slot.durableUri = event.uri
                slot.durableSeq = event.seq
            }
            return
        }
        // Base row: a pending snapshot if present, else the stored row. A FAILED
        // read must not degrade to VideoPrefs() defaults: that would persist a
        // fresh row over the user's real one. Park the intent and retry later.
        val pendingBase = synchronized(lock) { slotFor(effKey).pending }
        val base = if (pendingBase != null) {
            pendingBase
        } else {
            when (val read = readWithRetry(effKey)) {
                is ReadOutcome.Ok -> read.prefs ?: VideoPrefs()
                ReadOutcome.Failed -> {
                    log.warn(TAG, "video prefs read failed for $effKey; parking durable intent")
                    synchronized(lock) {
                        val slot = slotFor(effKey)
                        if (event.seq >= slot.durableSeq) {
                            slot.durableUri = event.uri
                            slot.durableSeq = event.seq
                            slot.durableNeedsWrite = true
                        }
                    }
                    return
                }
            }
        }
        // Stamp a fresh modifiedAt so a durable subtitle write is not older than
        // an existing row (VideoPrefs.toEntity keeps a positive modifiedAt).
        val row = base.copy(extSubUri = event.uri, modifiedAt = System.currentTimeMillis())
        val result = writeWithRetry(effKey) {
            store.write(effKey, row)
            row
        }
        synchronized(lock) {
            val slot = slotFor(effKey)
            if (event.seq >= slot.durableSeq || result is WriteOutcome.Ok) {
                slot.durableUri = event.uri
                slot.durableSeq = event.seq
            }
            if (result is WriteOutcome.Ok) {
                slot.rowExtSubUriKnown = true
                slot.rowExtSubUri = event.uri
                if (event.seq >= slot.durableSeq) slot.durableNeedsWrite = false
                // The pending snapshot (if older than this durable update) was folded
                // into the written row; drop it so it cannot overwrite the field later.
                if (slot.pending != null && slot.durableSeq > slot.pendingSeq) slot.pending = null
            } else if ((result is WriteOutcome.Failed || result is WriteOutcome.Superseded) &&
                event.seq >= slot.durableSeq
            ) {
                // Failed or superseded: keep the durable intent parked so the newer
                // snapshot write applies it instead of a possibly stale extSubUri.
                slot.durableNeedsWrite = true
            }
        }
        if (result is WriteOutcome.Ok) _persisted.tryEmit(effKey to result.value)
    }

    /**
     * Retries parked durable intents (durableNeedsWrite with no pending snapshot)
     * after Offer/Flush events and at rename settle. A pending snapshot path folds
     * the durable field automatically via durableSeq > pendingSeq (S2), and a
     * successful writeSnapshot clears the flag.
     */
    private suspend fun flushPendingDurable(keysFilter: Set<String>? = null) {
        val parked = synchronized(lock) {
            slots.entries
                .filter { it.value.durableNeedsWrite && it.value.pending == null }
                .filter { !isInTransitionLocked(it.key) }
                .filter { keysFilter == null || it.key in keysFilter }
                .map { it.key to (it.value.durableUri to it.value.durableSeq) }
        }
        for ((key, intent) in parked) {
            val (uri, seq) = intent
            val done = CompletableDeferred<Boolean>()
            writeDurable(Event.Durable(key, uri, seq, done))
            done.complete(true)
        }
    }

    /**
     * Keys touched by a two-phase rename pair list (old, resolved-old, and new key):
     * drained only, never drained-and-merged, while the Room transaction runs.
     */
    private fun transitionKeysLocked(pairs: List<Pair<String, String>>): Set<String> {
        val keys = HashSet<String>()
        for ((oldKey, newKey) in pairs) {
            keys.add(oldKey)
            keys.add(resolveRenamesLocked(oldKey))
            keys.add(newKey)
        }
        return keys
    }

    private fun isInTransitionLocked(key: String): Boolean = (transitionCounts[key] ?: 0) > 0

    /**
     * Phase 1: park the involved keys. Pending snapshots for exactly those keys are
     * drained FIRST (under their current key), so the storage rekey moves rows that
     * already exist; then the guard blocks further drains until commit/rollback.
     */
    private suspend fun prepareRename(event: Event.PrepareRename) {
        val keysToDrain = synchronized(lock) { transitionKeysLocked(event.pairs) }
        // Drain only the involved keys: an unrelated failing row must not stall a
        // rename, and a failing involved key must not stall unrelated keys.
        writeAllPendingSlots(keysFilter = keysToDrain)
        synchronized(lock) {
            for (key in keysToDrain) transitionCounts[key] = (transitionCounts[key] ?: 0) + 1
            event.held.addAll(keysToDrain)
        }
    }

    /**
     * Phase 2 (success): apply the real per-pair mapping and slot merge — including
     * anything offered/parked for the old key DURING the transaction — then release
     * the guard and wake the writer for writes that were parked in transition.
     */
    private suspend fun commitRename(event: Event.CommitRename) {
        val keysToWake = synchronized(lock) { transitionKeysLocked(event.pairs) + event.held }
        // Involved keys were drained in prepareRename and remain parked in transitionCounts;
        // skip draining here so unrelated failing keys are never retried during commit.
        for ((oldKey, newKey) in event.pairs) {
            applyRename(oldKey, newKey, drainFirst = false)
        }
        synchronized(lock) {
            releaseTransitionLocked(event.held)
        }
        // Wake writes parked while the transaction was in flight; they now land
        // under the NEW keys (offers were redirected by the mapping).
        writeAllPendingSlots(keysFilter = keysToWake)
        flushPendingDurable(keysToWake)
    }

    /**
     * Phase 2 (failure/cancellation): no mapping, no merge. Only release the guard
     * so old-key work (offers, parked durables) resumes under its original key.
     */
    private suspend fun rollbackRename(event: Event.RollbackRename) {
        val keysToWake = synchronized(lock) { transitionKeysLocked(event.pairs) + event.held }
        synchronized(lock) {
            releaseTransitionLocked(event.held)
        }
        // Wake writes parked while the transaction was in flight; they stay under
        // their ORIGINAL keys (no mapping was applied).
        writeAllPendingSlots(keysFilter = keysToWake)
        flushPendingDurable(keysToWake)
    }

    private fun releaseTransitionLocked(keys: Set<String>) {
        for (key in keys) {
            val next = (transitionCounts[key] ?: 0) - 1
            if (next <= 0) transitionCounts.remove(key) else transitionCounts[key] = next
        }
    }

    private suspend fun applyRename(
        oldKey: String,
        newKey: String,
        drainFirst: Boolean = true
    ) {
        if (drainFirst) {
            // Drain only the renamed keys first: those writes must land under the old
            // key so the storage rekey moves them, without retrying unrelated slots.
            val scopedKeys = synchronized(lock) { transitionKeysLocked(listOf(oldKey to newKey)) }
            val hasPending = synchronized(lock) {
                scopedKeys.any { slots[it]?.pending != null }
            }
            if (hasPending) {
                writeAllPendingSlots(keysFilter = scopedKeys)
            }
        }
        synchronized(lock) {
            val resolvedOld = resolveRenamesLocked(oldKey)
            if (resolvedOld != newKey) {
                // General cycle (A->B->C->A): redirect every key resolving to
                // resolvedOld onto newKey and drop any self-mapping.
                if (resolveRenamesLocked(newKey) == resolvedOld) {
                    val aliases = renames.keys.filter { resolveRenamesLocked(it) == resolvedOld }
                    for (k in aliases) renames[k] = newKey
                    if (renames[newKey] == newKey) renames.remove(newKey)
                }
                renames[resolvedOld] = newKey
            }
            val oldSlot = slots.remove(resolvedOld)
            if (oldSlot == null) {
                trimSlotsLocked()
                return
            }
            val newSlot = slotFor(newKey)
            // Keep the newest captured snapshot.
            if (oldSlot.pending != null &&
                (newSlot.pending == null || oldSlot.pendingSeq > newSlot.pendingSeq)
            ) {
                newSlot.pending = oldSlot.pending
                newSlot.pendingSeq = oldSlot.pendingSeq
            }
            // Keep the newest durable record (and any intent parked by a failed
            // read/write that has not been satisfied yet).
            if (oldSlot.durableSeq > newSlot.durableSeq) {
                newSlot.durableUri = oldSlot.durableUri
                newSlot.durableSeq = oldSlot.durableSeq
                newSlot.durableNeedsWrite = oldSlot.durableNeedsWrite
            } else if (oldSlot.durableSeq == newSlot.durableSeq && oldSlot.durableNeedsWrite) {
                newSlot.durableNeedsWrite = true
            }
            if (oldSlot.rowExtSubUriKnown && !newSlot.rowExtSubUriKnown) {
                newSlot.rowExtSubUriKnown = true
                newSlot.rowExtSubUri = oldSlot.rowExtSubUri
            }
            trimSlotsLocked()
        }
    }

    private suspend fun writeWithRetry(key: String, block: suspend () -> VideoPrefs): WriteOutcome<VideoPrefs> {
        var lastFailure: Throwable? = null
        repeat(maxAttempts) { attempt ->
            try {
                return WriteOutcome.Ok(block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                lastFailure = failure
                // A newer offer for the same key supersedes this write: let the old
                // snapshot go; the loop writes the newer one. Not a failure.
                if (synchronized(lock) { slots[key]?.pending != null }) {
                    return WriteOutcome.Superseded
                }
                if (attempt + 1 < maxAttempts && retryDelayMs > 0) delay(retryDelayMs)
            }
        }
        log.warn(TAG, "video prefs write failed for $key after $maxAttempts attempts", lastFailure)
        return WriteOutcome.Failed
    }

    /**
     * Distinguishes a genuinely absent row (Ok(null)) from a failed read. A failed
     * read never falls back to defaults; callers park the intent and retry later.
     */
    private suspend fun readWithRetry(key: String): ReadOutcome {
        var lastFailure: Throwable? = null
        repeat(maxAttempts) { attempt ->
            try {
                return ReadOutcome.Ok(store.read(key))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                lastFailure = failure
                if (attempt + 1 < maxAttempts && retryDelayMs > 0) delay(retryDelayMs)
            }
        }
        log.warn(TAG, "video prefs read failed for $key after $maxAttempts attempts", lastFailure)
        return ReadOutcome.Failed
    }

    private companion object {
        const val TAG = "VideoPrefsCoord"

        /** Last-resort bound on drain passes; failing keys are skipped per pass anyway. */
        const val MAX_DRAIN_PASSES = 32

        /** Idle slot cap; evicted slots lose only their rebuildable row cache. */
        const val MAX_SLOTS = 256
    }
}
