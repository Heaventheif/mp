package app.player.data.prefs.persistence

import app.player.core.model.VideoPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S1-S5 acceptance scenarios for the app-scoped persistence coordinator
 * (D-23 / RISK-6). The coordinator now EXISTS (Phase 4), so these run for real
 * against deterministic fakes; before Phase 4 they were @Ignore'd placeholders.
 */
@Suppress("ClassName")
class SubtitlePersistenceScenariosTest {

    private fun prefs(
        extSubUri: String? = null,
        brightness: Float = -1f,
        subBottom: Float? = null
    ): VideoPrefs = VideoPrefs(
        delayUs = 0L,
        subBottom = subBottom,
        rotate = 1,
        aspect = 3,
        brightness = brightness,
        subEnabled = null,
        subDelayUs = null,
        subSize = null,
        subColor = null,
        extSubUri = extSubUri,
        subTrack = null,
        modifiedAt = 0L
    )

    /**
     * S1: a durable external-subtitle result for key k1 arrives while the video
     * screen entry is destroyed (background playback). The write must complete
     * through the app-scoped coordinator with exactly ONE full-row write.
     */
    @Test
    fun `S1 durable choice persists without any screen`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        // No snapshot, no screen collector: the coordinator alone persists it.
        coordinator.applyDurableExtSubUri("k1", "file:///video_subs/abc.srt")

        val row = store.read("k1")
        assertNotNull(row)
        assertEquals("file:///video_subs/abc.srt", row?.extSubUri)
        assertEquals(listOf("full:k1"), store.logSnapshot())
    }

    /**
     * S2: a debounced snapshot captured at T0 (with the OLD extSubUri) must never
     * overwrite a durable extSubUri update that landed at T1 > T0. Unrelated fields
     * of the snapshot are still preserved.
     */
    @Test
    fun `S2 stale debounced snapshot never overwrites a newer durable value`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        // T0: snapshot pending (captured with the old extSubUri + a brightness edit).
        coordinator.offerSnapshot("k1", prefs(extSubUri = "old", brightness = 0.5f))
        // T1: durable update lands while the snapshot is still pending.
        coordinator.applyDurableExtSubUri("k1", "new")
        // Let any debounced snapshot write happen.
        coordinator.flushNow()

        val row = store.read("k1")
        assertEquals("new", row?.extSubUri)
        assertEquals(0.5f, row?.brightness ?: -1f, 0.0001f)
    }

    /** S2 (reverse timing): the snapshot is already WRITTEN when the durable update lands. */
    @Test
    fun `S2b durable update applied over an already written snapshot`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "old", subBottom = 0.2f))
        coordinator.flushNow()
        assertEquals("old", store.read("k1")?.extSubUri)

        coordinator.applyDurableExtSubUri("k1", "new")
        val row = store.read("k1")
        assertEquals("new", row?.extSubUri)
        // Unrelated fields from the older snapshot survive the durable field update.
        assertEquals(0.2f, row?.subBottom ?: -1f, 0.0001f)
    }

    /**
     * S3: duplicate durable results (as can happen across a controller disconnect
     * and reconnect) produce exactly one write per distinct (key, value).
     */
    @Test
    fun `S3 duplicate durable results collapse to one write per distinct value`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.applyDurableExtSubUri("k1", "uri1")
        coordinator.applyDurableExtSubUri("k1", "uri1") // duplicate after "reconnect"

        assertEquals(listOf("full:k1"), store.logSnapshot())
        assertEquals("uri1", store.read("k1")?.extSubUri)

        // A genuinely new value still writes.
        coordinator.applyDurableExtSubUri("k1", "uri2")
        assertEquals(listOf("full:k1", "full:k1"), store.logSnapshot())
        assertEquals("uri2", store.read("k1")?.extSubUri)
    }

    /**
     * S3 (clear): clearing the choice (uri == null) also deduplicates.
     */
    @Test
    fun `S3b clearing the choice twice writes once`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.applyDurableExtSubUri("k1", null)
        coordinator.applyDurableExtSubUri("k1", null)

        assertEquals(listOf("full:k1"), store.logSnapshot())
        assertNull(store.read("k1")?.extSubUri)
    }

    /**
     * S4: a pending save for k1 when the media key is renamed k1 -> k2 must land
     * under k2 after the rekey; no row may remain under k1, and late k1 offers are
     * redirected to k2.
     */
    @Test
    fun `S4 rename during pending save preserves row and key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        // Full-row write for k1 pending (in flight in production terms).
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u", brightness = 0.7f))
        // Production order: rename barrier FIRST, then the storage rekey.
        coordinator.onMediaKeyRenamed("k1", "k2")
        // The barrier drains the pending write under the OLD key first...
        assertEquals(listOf("full:k1"), store.logSnapshot())
        // ...and the storage rekey moves the row.
        store.rekey("k1", "k2")
        coordinator.flushNow()

        assertNull(store.read("k1"))
        val row = store.read("k2")
        assertNotNull(row)
        assertEquals("u", row?.extSubUri)

        // A late offer under the dead key is redirected to the new key.
        coordinator.offerSnapshot("k1", prefs(extSubUri = "late", brightness = 0.9f))
        coordinator.flushNow()
        assertNull(store.read("k1"))
        assertEquals("late", store.read("k2")?.extSubUri)
        assertEquals(0.9f, store.read("k2")?.brightness ?: -1f, 0.0001f)
    }

    /**
     * S5: clearing the ViewModel with pending writes loses nothing: the app-scope
     * flush drains everything (the coordinator never depends on the VM lifetime).
     */
    @Test
    fun `S5 clearing the viewmodel with pending writes loses nothing`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        val stopMonitor = FakeLifecycleStopMonitor()

        coordinator.offerSnapshot("k1", prefs(extSubUri = "u", brightness = 0.4f))
        // Simulate onCleared(): pending count recorded at stop, then flush-on-stop.
        stopMonitor.stop(if (coordinator.pendingSnapshotFor("k1") != null) 1 else 0)
        coordinator.flushNow()

        assertTrue(stopMonitor.stopped)
        assertEquals(1, stopMonitor.pendingAtStop)
        assertNull(coordinator.pendingSnapshotFor("k1")) // drained
        assertEquals("u", store.read("k1")?.extSubUri)
        assertEquals(0.4f, store.read("k1")?.brightness ?: -1f, 0.0001f)
        assertTrue(store.logSnapshot().isNotEmpty())
    }

    /**
     * Single-writer invariant (unit level): every write the coordinator performs
     * goes through the one injected row store; snapshots and durable updates never
     * bypass it. The architectural side (PlayerConnection/VM hold no direct writer)
     * is verified by wiring + source audit, recorded in VERIFICATION.md.
     */
    @Test
    fun `single full-row writer invariant - all writes go through the row store`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.offerSnapshot("a", prefs(brightness = 0.1f))
        coordinator.offerSnapshot("b", prefs(brightness = 0.2f))
        coordinator.applyDurableExtSubUri("c", "uri-c")
        coordinator.flushNow()

        // Every logged write is a full-row write issued by the coordinator itself.
        assertTrue(store.logSnapshot().all { it.startsWith("full:") })
        assertTrue(store.logSnapshot().contains("full:a"))
        assertTrue(store.logSnapshot().contains("full:b"))
        assertTrue(store.logSnapshot().contains("full:c"))
    }

    // ------------------------------------------------- fix 1: bounded drain on failure

    /**
     * Fix 1: a persistently failing write for k1 must not spin the drain loop
     * (the old code looped until the 10_000-pass guard). k1 gets exactly
     * maxAttempts store calls per event, k2 still persists, flushNow() returns,
     * and k1's snapshot stays pending for a later retry.
     */
    @Test
    fun `failing write does not spin writeAllPendingSlots and allows other keys to persist`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 100 // k1 write fails persistently during this pass
        store.failOnlyKey = "k1"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u1", brightness = 0.1f))
        coordinator.offerSnapshot("k2", prefs(extSubUri = "u2", brightness = 0.2f))
        coordinator.flushNow() // must RETURN despite k1 failing

        // k1 was attempted exactly maxAttempts times — no 10k-pass spin.
        assertEquals(100 - 3, store.failWriteCount)
        // k2 persisted normally; k1 did not.
        assertEquals("u2", store.read("k2")?.extSubUri)
        assertNull(store.read("k1"))
        // k1's snapshot survives pending for a later event.
        assertNotNull(coordinator.pendingSnapshotFor("k1"))
        assertEquals(0.1f, coordinator.pendingSnapshotFor("k1")?.brightness ?: -1f, 0.0001f)
    }

    /** Fix 1: once the store recovers, a later flush commits the parked snapshot. */
    @Test
    fun `failed snapshot stays pending and persists on subsequent flush once store recovers`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 3 // fails all attempts of the first event
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u1", brightness = 0.6f))
        coordinator.flushNow()
        assertEquals(0, store.failWriteCount)
        assertNull(store.read("k1"))

        // Store recovered: the next flush retries and commits.
        coordinator.flushNow()
        assertEquals("u1", store.read("k1")?.extSubUri)
        assertEquals(0.6f, store.read("k1")?.brightness ?: -1f, 0.0001f)
        assertNull(coordinator.pendingSnapshotFor("k1"))
    }

    /**
     * Fix 1: an offer for k1 landing DURING the failed retries must supersede the
     * old snapshot (Superseded, not Failed) and never overwrite the newer one.
     */
    @Test
    fun `newer offer during retry supersedes failing snapshot without overwriting`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 1,
            maxAttempts = 3
        )
        // First offer fails once; while writeWithRetry is retrying, a newer offer lands.
        store.failWriteCount = 1
        store.failOnlyKey = "k1"
        coordinator.offerSnapshot("k1", prefs(extSubUri = "old", brightness = 0.1f))
        // Let the worker enter the retry window, then supersede.
        testScheduler.advanceTimeBy(2)
        coordinator.offerSnapshot("k1", prefs(extSubUri = "new", brightness = 0.9f))
        coordinator.flushNow()

        // The NEW snapshot must win, regardless of the old one's failure.
        val row = store.read("k1")
        assertEquals("new", row?.extSubUri)
        assertEquals(0.9f, row?.brightness ?: -1f, 0.0001f)
    }

    /**
     * Fix 1: a snapshot that failed to write keeps its captured seq; a parked
     * durable intent (durableSeq > pendingSeq) still wins when retried.
     */
    @Test
    fun `durable field still wins when retried after a transient snapshot write failure`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        // Snapshot captured at T0 with the STALE uri; durable lands at T1 > T0.
        coordinator.offerSnapshot("k1", prefs(extSubUri = "stale", brightness = 0.3f))
        store.failWriteCount = 6 // both writes below fail their full attempt budget
        store.failOnlyKey = "k1"
        coordinator.flushNow() // snapshot write fails; pending restored (capturedSeq kept)
        coordinator.applyDurableExtSubUri("k1", "durable-uri") // T1: also fails, intent parked
        store.failWriteCount = 0

        coordinator.flushNow() // retry: durableSeq > pendingSeq, so durable wins
        val row = store.read("k1")
        assertEquals("durable-uri", row?.extSubUri)
        assertEquals(0.3f, row?.brightness ?: -1f, 0.0001f)
        assertNull(coordinator.pendingSnapshotFor("k1"))
    }

    // ------------------------------------------------- fix 2: read failure never wipes rows

    /**
     * Fix 2: a durable write whose base read FAILS must not fall back to a fresh
     * VideoPrefs() and overwrite the existing row with defaults.
     */
    @Test
    fun `durable read failure never overwrites existing row with defaults`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store["k1"] = prefs(extSubUri = "old", brightness = 0.3f).copy(subTrack = "ar|AR")
        store.failReadCount = 3 // read fails for the whole event
        store.failOnlyKey = "k1"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )

        coordinator.applyDurableExtSubUri("k1", "file:///subs/new.srt")

        // No write happened at all: the row is intact, defaults were NOT persisted.
        val rowAfter = store["k1"] // direct map read: fixture read stays failed
        assertEquals(0.3f, rowAfter?.brightness ?: -1f, 0.0001f)
        assertEquals("ar|AR", rowAfter?.subTrack)
        assertEquals("old", rowAfter?.extSubUri)
        assertTrue(store.logSnapshot().isEmpty())
    }

    /**
     * Fix 2: after a read failure parked the intent, the next flush re-reads (now
     * recovered) and commits extSubUri on top of the PRESERVED row fields.
     */
    @Test
    fun `durable read failure preserves intent and commits on next flush once read recovers`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store["k1"] = prefs(extSubUri = "old", brightness = 0.3f).copy(subTrack = "ar|AR")
        store.failReadCount = 3
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.applyDurableExtSubUri("k1", "file:///subs/new.srt")
        assertEquals(0, store.failReadCount)

        // Read recovered: the parked durable intent commits with fields preserved.
        coordinator.flushNow()
        val row = store.read("k1")
        assertEquals("file:///subs/new.srt", row?.extSubUri)
        assertEquals(0.3f, row?.brightness ?: -1f, 0.0001f)
        assertEquals("ar|AR", row?.subTrack)
    }

    /**
     * Fix 2: a genuinely absent row (read succeeds with null) still takes the S1
     * fresh-row path — one write creating VideoPrefs(extSubUri = uri).
     */
    @Test
    fun `durable read failure with absent row after recovery still follows S1`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failReadCount = 3
        store.failOnlyKey = "fresh"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.applyDurableExtSubUri("fresh", "file:///subs/x.srt")
        assertNull(store["fresh"]) // read failed: no default row written

        coordinator.flushNow() // read now succeeds with null -> S1 fresh row
        assertEquals("file:///subs/x.srt", store.read("fresh")?.extSubUri)
        assertEquals(listOf("full:fresh"), store.logSnapshot())
    }

    /**
     * Fix 2: a repeated durable call for the SAME value must not be deduplicated
     * away after a failed read — rowExtSubUriKnown is still false and the intent
     * is parked, so the second call must still lead to a real write.
     */
    @Test
    fun `repeated durable call after failed read is not deduplicated away`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failReadCount = 3
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.applyDurableExtSubUri("k1", "v1") // read fails; intent parked
        // Controller reconnects and re-emits the same value.
        coordinator.applyDurableExtSubUri("k1", "v1")

        coordinator.flushNow()
        // The re-emitted value produced a real write (not skipped as a duplicate).
        assertEquals("v1", store.read("k1")?.extSubUri)
        assertEquals(listOf("full:k1"), store.logSnapshot())
    }

    /**
     * Fix 2: when a pending snapshot already holds the base state, a failing read
     * is irrelevant — the durable write builds on the in-memory snapshot.
     */
    @Test
    fun `durable with pending snapshot builds on memory even when reads fail`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failReadCount = 10 // any read would fail
        store.failOnlyKey = "k1"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "old", brightness = 0.8f))
        coordinator.applyDurableExtSubUri("k1", "new-uri")
        coordinator.flushNow()

        // Built on the pending snapshot (no read needed): fields survive.
        // (Direct map read: the fixture's read() may still be poisoned.)
        val row = store["k1"]
        assertEquals("new-uri", row?.extSubUri)
        assertEquals(0.8f, row?.brightness ?: -1f, 0.0001f)
    }

    // ------------------------------------------------- fix 4: two-phase withMediaKeyRenames

    /**
     * Fix 4: commit applies the mapping: buffered old-key updates merge into the
     * new key and late old-key offers are redirected.
     */
    @Test
    fun `withMediaKeyRenames commit redirects old offers and merges buffered updates to new key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        // A durable intent for the old key arrives DURING the parked transaction:
        // it parks on the old slot; CommitRename merges it and wakes the writer,
        // so it must land under the NEW key.
        coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
            coordinator.applyDurableExtSubUri("k1", "durable-in-flight")
            Unit
        }
        store.rekey("k1", "k2") // storage-side row move after commit
        coordinator.flushNow()

        // The in-flight old-key intent landed under the NEW key after commit.
        assertEquals("durable-in-flight", store.read("k2")?.extSubUri)
        assertNull(store.read("k1"))
        // Late offers are redirected like the legacy S4 path.
        coordinator.offerSnapshot("k1", prefs(extSubUri = "late", brightness = 0.5f))
        coordinator.flushNow()
        assertEquals("late", store.read("k2")?.extSubUri)
    }

    /**
     * Fix 4: rollback leaves renames untouched: no redirect, old slot stays
     * separate from any pre-existing new-key slot, and old-key writes resume.
     */
    @Test
    fun `withMediaKeyRenames rollback leaves renames untouched and keeps old slot separate from existing new slot`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store["k2"] = prefs(extSubUri = "existing-new", brightness = 0.2f)
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        try {
            coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
                throw IllegalStateException("storage transaction failed")
            }
        } catch (_: IllegalStateException) {
        }

        // No poisoning: the pre-existing new-key row is untouched, and a later
        // old-key write still lands under k1 (no silent redirect to k2).
        coordinator.offerSnapshot("k1", prefs(extSubUri = "after-rollback", brightness = 0.4f))
        coordinator.flushNow()
        assertEquals("after-rollback", store.read("k1")?.extSubUri)
        assertEquals("existing-new", store.read("k2")?.extSubUri)
        assertEquals(0.2f, store.read("k2")?.brightness ?: -1f, 0.0001f)
    }

    /**
     * Fix 4: cancelling the commit must still release the transition guard
     * (RollbackRename via NonCancellable) so the old key can be written again.
     */
    @Test
    fun `withMediaKeyRenames rollback after cancellation releases transition guard and flushes pending old key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        val commit = launch {
            coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
                throw kotlinx.coroutines.CancellationException("cancelled mid-transaction")
            }
        }
        commit.join()

        // Guard released: old-key writes flow again under the original key.
        coordinator.offerSnapshot("k1", prefs(extSubUri = "still-old", brightness = 0.7f))
        coordinator.flushNow()
        assertEquals("still-old", store.read("k1")?.extSubUri)
        assertNull(store.read("k2"))
    }

    /**
     * Fix 4: a batch (ScanCoordinator-style) rolls back as a unit: no pair of the
     * batch is applied when the transaction fails mid-way.
     */
    @Test
    fun `withMediaKeyRenames batch rollback reverts all pairs atomically`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        try {
            coordinator.withMediaKeyRenames(listOf("a" to "x", "b" to "y", "c" to "z")) {
                throw IllegalStateException("tx failed after first pairs")
            }
        } catch (_: IllegalStateException) {
        }

        // NONE of the three pairs may be redirected.
        for ((oldKey, _) in listOf("a" to "x", "b" to "y", "c" to "z")) {
            coordinator.offerSnapshot(oldKey, prefs(extSubUri = "late-$oldKey"))
        }
        coordinator.flushNow()
        assertEquals("late-a", store.read("a")?.extSubUri)
        assertEquals("late-b", store.read("b")?.extSubUri)
        assertEquals("late-c", store.read("c")?.extSubUri)
        assertNull(store.read("x"))
        assertNull(store.read("y"))
        assertNull(store.read("z"))
    }

    /**
     * Fix 4: an unrelated key is NOT parked by the transition guard: its writes
     * proceed while the rename transaction is in flight.
     */
    @Test
    fun `unrelated key writes proceed while rename transaction is in flight`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        val otherWritten = CompletableDeferred<Boolean>()
        val inTx = launch {
            coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
                // While k1/k2 are parked, an unrelated key must persist normally.
                coordinator.offerSnapshot("other", prefs(extSubUri = "unrelated", brightness = 0.5f))
                coordinator.flushNow()
                otherWritten.complete(store.read("other") != null)
                Unit
            }
        }
        inTx.join()

        assertTrue(otherWritten.isCompleted)
        assertEquals(true, otherWritten.getCompleted())
        assertEquals("unrelated", store.read("other")?.extSubUri)
    }

    // ------------------------------------------------- scoped drain + shutdown

    /** Commit must not retry an unrelated failing key. */
    @Test
    fun `withMediaKeyRenames commit does not retry unrelated failing key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 100
        store.failOnlyKey = "other"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.offerSnapshot("other", prefs(extSubUri = "u-other", brightness = 0.2f))
        coordinator.flushNow()
        assertEquals(97, store.failWriteCount)
        assertNotNull(coordinator.pendingSnapshotFor("other"))

        coordinator.withMediaKeyRenames(listOf("k1" to "k2")) { Unit }

        // Commit drained only k1/k2: the unrelated key kept its failed budget.
        assertEquals(97, store.failWriteCount)
        assertNotNull(coordinator.pendingSnapshotFor("other"))
    }

    /** Standalone Event.Rename must not retry an unrelated failing key. */
    @Test
    fun `onMediaKeyRenamed does not retry unrelated failing key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 100
        store.failOnlyKey = "other"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0,
            maxAttempts = 3
        )
        coordinator.offerSnapshot("other", prefs(extSubUri = "u-other", brightness = 0.2f))
        coordinator.flushNow()
        assertEquals(97, store.failWriteCount)

        coordinator.onMediaKeyRenamed("k1", "k2")

        assertEquals(97, store.failWriteCount)
        assertNotNull(coordinator.pendingSnapshotFor("other"))
    }

    /** A snapshot offered during the transaction lands under the new key only. */
    @Test
    fun `commitRename writes buffered snapshot under new key only`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store["k1"] = prefs(extSubUri = "existing", brightness = 0.2f)
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )

        coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
            coordinator.offerSnapshot("k1", prefs(extSubUri = "buffered", brightness = 0.7f))
            store.rekey("k1", "k2")
            Unit
        }

        assertNull(store.read("k1"))
        val row = store.read("k2")
        assertNotNull(row)
        assertEquals("buffered", row?.extSubUri)
        assertEquals(0.7f, row?.brightness ?: -1f, 0.0001f)
        assertNull(coordinator.pendingSnapshotFor("k1"))
    }

    /** Cancelling the coordinator scope must release awaiting barrier callers. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `cancelling coordinator scope unblocks pending flushNow`() = runTest {
        val store = FakeVideoPrefsRowStore()
        // Keep the writer suspended in retry backoff so flushNow stays pending.
        store.failWriteCount = 100
        val workerJob = Job(backgroundScope.coroutineContext[Job])
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = CoroutineScope(backgroundScope.coroutineContext + workerJob),
            store = store, debounceMs = 10, retryDelayMs = 1_000, maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u"))
        val flushOutcome = CompletableDeferred<String>()
        val waiter = backgroundScope.launch {
            val outcome = try {
                coordinator.flushNow()
                "returned"
            } catch (_: kotlinx.coroutines.CancellationException) {
                "cancelled"
            }
            flushOutcome.complete(outcome)
        }
        runCurrent()
        assertTrue(!flushOutcome.isCompleted)

        workerJob.cancelAndJoin()

        assertEquals("cancelled", withTimeout(1_000) { flushOutcome.await() })
        waiter.join()
    }

    // ------------------------------------------------- review fixes: debounce and supersede

    /** Continuous edits must not reset the debounce window forever. */
    @Test
    fun `continuous offers persist within a bounded debounce window`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 100, retryDelayMs = 0
        )
        val producer = backgroundScope.launch {
            repeat(8) { i ->
                coordinator.offerSnapshot("k1", prefs(extSubUri = "u$i", brightness = i.toFloat()))
                delay(40)
            }
        }
        // Advance while the producer still keeps offering every 40 ms.
        repeat(4) {
            testScheduler.advanceTimeBy(40)
            runCurrent()
        }

        assertTrue("continuous offers starved persistence", store.logSnapshot().isNotEmpty())
        producer.cancel()
        coordinator.flushNow()
    }

    /** A newer snapshot offered during a superseded durable retry must not win. */
    @Test
    fun `superseded durable write wins over a newer snapshot with a stale uri`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 2
        store.failOnlyKey = "k1"
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 100, retryDelayMs = 1_000,
            maxAttempts = 3
        )
        val durable = backgroundScope.launch {
            coordinator.applyDurableExtSubUri("k1", "durable-new")
        }
        runCurrent()
        // Enter the retry delay, then offer a newer snapshot that still has the old uri.
        testScheduler.advanceTimeBy(50)
        runCurrent()
        coordinator.offerSnapshot("k1", prefs(extSubUri = "stale-old", brightness = 0.6f))
        testScheduler.advanceUntilIdle()
        durable.join()
        coordinator.flushNow()

        val row = store.read("k1")
        assertEquals("durable-new", row?.extSubUri)
        assertEquals(0.6f, row?.brightness ?: -1f, 0.0001f)
    }

    // ------------------------------------------------- stopped worker contracts

    /** A stopped worker must refuse offers instead of pretending to accept them. */
    @Test
    fun `offerSnapshot returns false after coordinator scope is cancelled`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val workerJob = Job(backgroundScope.coroutineContext[Job])
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = CoroutineScope(backgroundScope.coroutineContext + workerJob),
            store = store, debounceMs = 10, retryDelayMs = 0
        )
        workerJob.cancelAndJoin()

        assertFalse(coordinator.offerSnapshot("k1", prefs(extSubUri = "u")))
        assertNull(coordinator.pendingSnapshotFor("k1"))
        assertTrue(store.logSnapshot().isEmpty())
    }

    /** A queued durable waiter must report cancellation, not fake success. */
    @Test
    fun `queued durable update reports cancellation when worker stops`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 100
        val workerJob = Job(backgroundScope.coroutineContext[Job])
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = CoroutineScope(backgroundScope.coroutineContext + workerJob),
            store = store, debounceMs = 10, retryDelayMs = 1_000, maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u"))
        runCurrent()
        testScheduler.advanceTimeBy(10)
        runCurrent()

        val outcome = CompletableDeferred<Result<Unit>>()
        val caller = backgroundScope.launch {
            outcome.complete(runCatching { coordinator.applyDurableExtSubUri("k1", "uri") })
        }
        runCurrent()
        workerJob.cancelAndJoin()

        val result = withTimeout(1_000) { outcome.await() }
        caller.join()
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    /** Commit must not run unprotected when the coordinator is already stopped. */
    @Test
    fun `withMediaKeyRenames refuses commit after coordinator scope is cancelled`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val workerJob = Job(backgroundScope.coroutineContext[Job])
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = CoroutineScope(backgroundScope.coroutineContext + workerJob),
            store = store, debounceMs = 10, retryDelayMs = 0
        )
        workerJob.cancelAndJoin()

        var commitCalled = false
        val error = runCatching {
            coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
                commitCalled = true
                Unit
            }
        }.exceptionOrNull()

        assertTrue(error is kotlinx.coroutines.CancellationException)
        assertFalse(commitCalled)
        assertTrue(store.logSnapshot().isEmpty())
    }

    /** Prepare cancelled while draining must not let the commit run unprotected. */
    @Test
    fun `withMediaKeyRenames refuses commit when prepare is cancelled in flight`() = runTest {
        val store = FakeVideoPrefsRowStore()
        store.failWriteCount = 100
        val workerJob = Job(backgroundScope.coroutineContext[Job])
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = CoroutineScope(backgroundScope.coroutineContext + workerJob),
            store = store, debounceMs = 10, retryDelayMs = 1_000, maxAttempts = 3
        )
        coordinator.offerSnapshot("k1", prefs(extSubUri = "u"))
        runCurrent()
        testScheduler.advanceTimeBy(10)
        runCurrent() // worker is now suspended in write retry backoff

        var commitCalled = false
        val outcome = CompletableDeferred<Result<Unit>>()
        val caller = backgroundScope.launch {
            outcome.complete(runCatching {
                coordinator.withMediaKeyRenames(listOf("k1" to "k2")) {
                    commitCalled = true
                    Unit
                }
            })
        }
        runCurrent()
        workerJob.cancelAndJoin()

        val result = withTimeout(1_000) { outcome.await() }
        caller.join()
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(commitCalled)
    }

    /** A->B->C->A rename cycle must collapse aliases onto the surviving key. */
    @Test
    fun `three-step rename cycle keeps all aliases resolving to final key`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.onMediaKeyRenamed("a", "b")
        coordinator.onMediaKeyRenamed("b", "c")
        coordinator.onMediaKeyRenamed("c", "a")

        coordinator.offerSnapshot("b", prefs(extSubUri = "u1"))
        coordinator.offerSnapshot("c", prefs(extSubUri = "u2", brightness = 0.7f))
        coordinator.flushNow()

        assertEquals("u2", store.read("a")?.extSubUri)
        assertEquals(0.7f, store.read("a")?.brightness ?: -1f, 0.0001f)
        assertNull(store["b"])
        assertNull(store["c"])
    }

    /** A 4-node cycle with an alias into an intermediate node resolves every old key to "a". */
    @Test
    fun `four-node rename cycle collapses aliases regardless of iteration order`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        coordinator.onMediaKeyRenamed("x", "b")
        coordinator.onMediaKeyRenamed("a", "b")
        coordinator.onMediaKeyRenamed("b", "c")
        coordinator.onMediaKeyRenamed("c", "d")
        coordinator.onMediaKeyRenamed("d", "a")

        val keys = listOf("a", "b", "c", "d", "x")
        keys.forEachIndexed { i, key ->
            coordinator.offerSnapshot(key, prefs(extSubUri = "u$i", brightness = 0.1f * (i + 1)))
            val pending = coordinator.pendingSnapshotFor("a")
            assertNotNull("old key $key must resolve to a", pending)
            assertEquals(pending, coordinator.pendingSnapshotFor(key))
        }
        coordinator.flushNow()

        assertEquals("u4", store.read("a")?.extSubUri)
        assertEquals(0.5f, store.read("a")?.brightness ?: -1f, 0.0001f)
        keys.filter { it != "a" }.forEach { assertNull(store[it]) }
        assertEquals(listOf("full:a"), store.logSnapshot())
    }

    /** Idle slots are evicted beyond the cap so the slot map cannot grow forever. */
    @Test
    fun `idle slots are trimmed beyond cap`() = runTest {
        val store = FakeVideoPrefsRowStore()
        val coordinator = VideoPrefsPersistenceCoordinator(
            scope = backgroundScope, store = store, debounceMs = 10, retryDelayMs = 0
        )
        for (i in 0 until 300) {
            coordinator.offerSnapshot("k$i", prefs(brightness = 0.5f))
        }
        coordinator.flushNow()

        val field = VideoPrefsPersistenceCoordinator::class.java.getDeclaredField("slots")
        field.isAccessible = true
        val slots = field.get(coordinator) as Map<*, *>
        assertTrue("slots must stay bounded, was ${slots.size}", slots.size <= 256)
        assertEquals(300, store.logSnapshot().count { it.startsWith("full:k") })
    }
}
