package dev.nextplayer.ffmpeg

import androidx.media3.common.util.LibraryLoader
import androidx.media3.common.util.UnstableApi

/**
 * Reports whether libass rendering is present in the loaded native libraries.
 *
 * The main pack carries libass when it was built for the `full` profile. Other
 * packs leave ASS out; the optional `pack-ass` module adds it as the separate
 * `nextffmpeg_ass` library. When neither provides it, ASS/SSA tracks fall
 * back to Media3's text parser.
 */
@UnstableApi
internal object FfmpegAss {
    private val assLoader: LibraryLoader = object : LibraryLoader("nextffmpeg_ass") {
        override fun loadLibrary(name: String) {
            System.loadLibrary(name)
        }
    }

    @Volatile private var cached: Boolean? = null

    fun isAvailable(): Boolean {
        if (!FfmpegLibrary.isAvailable()) return false
        cached?.let { return it }
        return synchronized(this) {
            cached ?: probe().also { cached = it }
        }
    }

    /** Overrides the library name loaded for the optional ASS pack. */
    @JvmStatic
    fun setLibraries(vararg libraries: String) {
        assLoader.setLibraries(*libraries)
        cached = null
    }

    private fun probe(): Boolean {
        if (hasAss()) return true
        if (!assLoader.isAvailable()) return false
        return hasAss()
    }

    private fun hasAss(): Boolean = try {
        FfmpegAssNative.nativeHasAss()
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}
