package app.player.data.prefs.persistence

import app.player.core.model.VideoPrefs
import java.util.ArrayDeque

/**
 * Deterministic fakes for the S1-S5 acceptance scenarios of the
 * `VideoPrefsPersistenceCoordinator` (D-23 / RISK-6). The production contract
 * these exercise:
 *
 *  - App-scoped ownership (container.appScope); survives video screen/VM teardown.
 *  - It is the ONLY full-row writer for `video_prefs` user updates.
 *  - Per-key write serialization through one writer coroutine.
 *  - Field-level durable updates (extSubUri) are applied to the FRESH row state
 *    at write time, never to a stale debounced snapshot (S2).
 *  - A pending debounced full-row snapshot never overwrites a newer durable
 *    field update for the same key (S2).
 *  - Rename drains pending work under the old key and remaps the slot to the
 *    new key; late old-key offers are redirected (S4).
 *  - Flush drains pending writes (S5).
 */

/** In-memory stand-in for the video_prefs row store with write-order recording. */
class FakeVideoPrefsRowStore : VideoPrefsRowStore, LinkedHashMap<String, VideoPrefs>() {

    val writeLog = ArrayDeque<String>()

    /** Failure injection: when set, the next [write] throws once. */
    var failNextWrite: Throwable? = null

    /** Failure injection: [read] throws this many times before succeeding. */
    var failReadCount: Int = 0

    /** Failure injected by [failReadCount] (and exhausted-write counts below). */
    var failReadWith: Throwable = IllegalStateException("read failed")

    /** When non-null, [read]/[write] failure injection applies only to this key. */
    var failOnlyKey: String? = null

    /** Failure injection: [write] throws this many times before succeeding. */
    var failWriteCount: Int = 0

    var failWriteWith: Throwable = IllegalStateException("write failed")

    private fun shouldFail(key: String): Boolean =
        failOnlyKey == null || failOnlyKey == key

    override suspend fun read(key: String): VideoPrefs? {
        if (failReadCount > 0 && shouldFail(key)) {
            failReadCount--
            throw failReadWith
        }
        return this[key]
    }

    override suspend fun write(key: String, prefs: VideoPrefs) {
        if (failWriteCount > 0 && shouldFail(key)) {
            failWriteCount--
            throw failWriteWith
        }
        failNextWrite?.let {
            failNextWrite = null
            throw it
        }
        writeLog.add("full:$key")
        put(key, prefs)
    }

    /** Simulates the storage-side rekey that follows a coordinator rename remap. */
    fun rekey(oldKey: String, newKey: String) {
        remove(oldKey)?.let { put(newKey, it) }
    }

    fun writeField(
        key: String,
        field: String,
        apply: (VideoPrefs) -> VideoPrefs
    ) {
        writeLog.add("field:$key:$field")
        val fresh = this[key] ?: VideoPrefs()
        put(key, apply(fresh))
    }

    /** Ordered copy of the write log for assertions. */
    fun logSnapshot(): List<String> = writeLog.toList()
}

/** Records durable external-subtitle results as PlayerConnection emits them. */
class FakeDurableChoiceSource {
    data class Choice(val mediaKey: String, val extSubUri: String?)

    private val pending = ArrayDeque<Choice>()

    fun offer(mediaKey: String, extSubUri: String?) {
        pending.add(Choice(mediaKey, extSubUri))
    }

    fun poll(): Choice? = pending.pollFirst()

    fun isEmpty(): Boolean = pending.isEmpty()
}

/** Simulates the rename coordinator surface the coordinator exposes. */
class FakeRenameCoordinator {
    data class Rename(val from: String, val to: String)

    val renames = ArrayDeque<Rename>()

    fun onMediaKeyRenamed(from: String, to: String) {
        renames.add(Rename(from, to))
    }

    fun poll(): Rename? = renames.pollFirst()
}

/** Monitors lifecycle stop, where the coordinator must flush (S5). */
class FakeLifecycleStopMonitor {
    var stopped = false
        private set
    var pendingAtStop: Int = -1
        private set

    fun stop(pendingCount: Int) {
        stopped = true
        pendingAtStop = pendingCount
    }
}

/** Deterministic wall-clock so debounce windows can be advanced explicitly. */
class FakeClock(var nowMs: Long = 0L) {
    fun advanceBy(ms: Long) {
        nowMs += ms
    }
}
