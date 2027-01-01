package app.player.media.dsp

import java.nio.ByteBuffer

object PitchShiftNative {

    @Volatile
    @JvmField
    var available: Boolean = false

    private val loadLock = Any()

    @Volatile
    private var loadAttempted = false

    private val startLock = Any()

    @Volatile
    private var pendingLoad: java.util.concurrent.CountDownLatch? = null

    /** True from [startLoading] until that attempt has published its result. */
    val loading: Boolean
        get() = pendingLoad != null

    /**
     * Starts the one-time load on its own thread and returns at once, so it is
     * safe to call on the main thread. Use [awaitPendingLoad] where the result
     * is needed.
     */
    fun startLoading(context: android.content.Context, log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger) {
        // Not loadLock: the running load holds it, and this caller must not wait.
        synchronized(startLock) {
            if (available || loadAttempted || pendingLoad != null) return
            val done = java.util.concurrent.CountDownLatch(1)
            pendingLoad = done
            val appContext = context.applicationContext
            kotlin.concurrent.thread(name = "pitchshift-load") {
                try {
                    ensureLoaded(appContext, log)
                } finally {
                    pendingLoad = null
                    done.countDown()
                }
            }
        }
    }

    /** Blocks until the load begun by [startLoading] ends. Never call on the main thread. */
    fun awaitPendingLoad() {
        try {
            pendingLoad?.await()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    fun ensureLoaded(context: android.content.Context, log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger) {
        if (available || loadAttempted) return
        synchronized(loadLock) {
            if (available || loadAttempted) return
            val version = try {
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(
                    context.packageManager.getPackageInfo(context.packageName, 0)
                )
            } catch (_: Throwable) { 0L }

            val fingerprint = android.os.Build.FINGERPRINT ?: ""
            val envTag = if (fingerprint.isBlank()) "unknown" else fingerprint
            val marker = java.io.File(context.filesDir, crashMarkerName(version, envTag))

            try {
                context.filesDir
                    .listFiles { f ->
                        f.name.startsWith("pitchshift_load_") &&
                                f.name.endsWith(".marker") &&
                                f.name != marker.name
                    }
                    ?.forEach { it.delete() }
            } catch (_: Throwable) { }
            if (marker.exists()) {
                // A previous run crashed inside the marker window: the failure is
                // deterministic for this build/fingerprint, do not retry.
                loadAttempted = true
                log.warn(
                    "PitchShift",
                    "native library skipped: crash marker present for versionCode $version fingerprint-$envTag — using Sonic fallback"
                )
                return
            }
            try {
                marker.createNewFile()
            } catch (_: Throwable) { }
            val loaded = try {
                // The crash-marker window covers loadLibrary AND the first native
                // init / synthetic pass; the marker is removed only on success.
                loadAndProbe(context, log)
            } catch (t: Throwable) {
                log.warn("PitchShift", "libpitchshift load failed — using Sonic fallback", t)
                false
            }
            available = loaded
            // loadAttempted is set only after the attempt completed: a caller that
            // arrives while a background pre-warm is still running blocks on
            // loadLock and observes the final result instead of a premature false.
            loadAttempted = true
            // A failed (non-crashing) load keeps the marker: the failure is
            // deterministic, do not retry every launch.
            if (loaded) marker.delete()
        }
    }

    /** Library load + first-use probe; seam so tests can substitute the sequence. */
    internal var loadAndProbe: (
        android.content.Context,
        app.player.core.log.AppLogger
    ) -> Boolean = { _, log ->
        System.loadLibrary("pitchshift")
        // First native init and a small synthetic pass run inside the marker window.
        probe(2, 48000)
        probe(1, 44100)
        log.debug("PitchShift", "libpitchshift loaded")
        true
    }

    private fun probe(channels: Int, rate: Int) {
        val h = nativeCreate(channels, rate)
        check(h != 0L) { "native init probe failed" }
        try {
            val frames = 256
            val bytes = frames * channels * 2
            val inBuf = ByteBuffer.allocateDirect(bytes)
            val outBuf = ByteBuffer.allocateDirect(bytes)
            nativeSetPitch(h, 1.2f)
            nativeSetVoice(h, 0f, 0f, 0f, FloatArray(0))
            check(nativeProcess(h, inBuf, 0, outBuf, 0, frames)) { "native process probe failed" }
            nativeFlush(h, outBuf, 0, frames)
        } finally {
            nativeDestroy(h)
        }
    }

    @JvmStatic external fun nativeCreate(channels: Int, sampleRate: Int): Long

    @JvmStatic external fun nativeDestroy(handle: Long)

    @JvmStatic external fun nativeSetPitch(handle: Long, factor: Float)

    @JvmStatic external fun nativeSetVoice(
        handle: Long, formantSemitones: Float, tonalityHz: Float, gainDb: Float, eq: FloatArray
    )

    @JvmStatic external fun nativeReset(handle: Long)

    @JvmStatic external fun nativeFlushFrames(handle: Long): Int

    @JvmStatic external fun nativeProcess(
        handle: Long, input: ByteBuffer, inOffset: Int, output: ByteBuffer, outOffset: Int, frames: Int
    ): Boolean

    @JvmStatic external fun nativeFlush(handle: Long, output: ByteBuffer, outOffset: Int, frames: Int): Boolean

    /** Crash-marker file name for the running build and device fingerprint. */
    internal fun crashMarkerName(versionCode: Long, envTag: String): String =
        "pitchshift_load_${versionCode}_" +
            java.lang.Long.toHexString(envTag.hashCode().toLong() and 0xffffffffL) +
            ".marker"

    /** Test-only: resets the load state so a fresh attempt can be observed. */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        synchronized(loadLock) {
            available = false
            loadAttempted = false
            pendingLoad = null
        }
    }

    /**
     * Explicit user retry: clears this build's crash marker and attempts the
     * load again. Takes effect on the next audio-sink reconfiguration.
     */
    fun retryLoad(
        context: android.content.Context,
        log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger
    ) {
        synchronized(loadLock) {
            loadAttempted = false
            val fingerprint = android.os.Build.FINGERPRINT ?: ""
            val envTag = if (fingerprint.isBlank()) "unknown" else fingerprint
            val version = try {
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(
                    context.packageManager.getPackageInfo(context.packageName, 0)
                )
            } catch (_: Throwable) { 0L }
            val marker = java.io.File(context.filesDir, crashMarkerName(version, envTag))
            try {
                marker.delete()
            } catch (_: Throwable) { }
            log.warn("PitchShift", "native voice engine retry requested; marker cleared")
        }
        ensureLoaded(context, log)
    }
}
