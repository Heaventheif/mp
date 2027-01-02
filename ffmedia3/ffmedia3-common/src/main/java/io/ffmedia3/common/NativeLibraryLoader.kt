package io.ffmedia3.common

import androidx.media3.common.util.UnstableApi

/**
 * Loads the native library of a feature once per process and remembers the outcome.
 *
 * Each feature has its own native library (`libffmedia3_extractor.so`, `libffmedia3_audio.so`,
 * `libffmedia3_video.so`), and a project ships only those it depends on. When a library cannot
 * be loaded, because it is not packaged for the device's ABI, the feature reports every format
 * as unsupported (or every file as unknown) so that Media3 keeps using its own decoders and
 * extractors, instead of throwing.
 */
@UnstableApi
object NativeLibraryLoader {
    private class Loaded<T>(val instance: T?, val failure: Throwable?)

    private val loaded = java.util.concurrent.ConcurrentHashMap<String, Loaded<Any>>()

    /**
     * The object `create` builds on top of the native library `name`, or `null` when that library
     * could not be loaded. `create` is called once (its `init` block loads the library); a load
     * failure is remembered, so the library is not looked for again.
     */
    @Synchronized
    fun <T : Any> load(name: String, create: () -> T): T? {
        @Suppress("UNCHECKED_CAST")
        val entry = loaded[name] as Loaded<T>?
        if (entry != null) return entry.instance
        var instance: T? = null
        var failure: Throwable? = null
        try {
            instance = create()
        } catch (e: UnsatisfiedLinkError) {
            failure = e
        } catch (e: ExceptionInInitializerError) {
            failure = e.cause ?: e
        }
        loaded[name] = Loaded(instance, failure)
        if (failure != null) {
            FfmpegDiagnostics.report(
                FfmpegDiagnostics.Kind.NATIVE_LIBRARY_NOT_LOADED,
                name,
                failure.toString(),
            )
        }
        return instance
    }

    /** Why the library `name` could not be loaded, or `null` when it was (or was never asked for). */
    fun failureOf(name: String): Throwable? = loaded[name]?.failure
}
