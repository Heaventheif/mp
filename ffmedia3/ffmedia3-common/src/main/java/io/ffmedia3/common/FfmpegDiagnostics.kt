package io.ffmedia3.common

import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A lightweight observer for what the native layer of FFMedia3 runs into: native libraries that
 * did not load, fonts and attachments that were refused, and similar events that playback
 * survives but that explain its behaviour on a device (a format that silently goes to a
 * platform decoder is usually a library that did not load for the ABI).
 *
 * Observers are called on the thread the event happened on; they must be quick and must not
 * throw (an exception is caught and ignored, so a misbehaving observer breaks nothing).
 *
 * ```
 * FfmpegDiagnostics.addObserver { kind, library, detail ->
 *     Log.i("FFMedia3", "$kind $library: $detail")
 * }
 * ```
 *
 * Which decoder a stream uses — platform or FFmpeg — is *not* reported here: Media3's own
 * `RendererEventListener.onDecoderEnabled`/`onDecoderInitialized` events carry it (the decoder
 * names of the FFmpeg renderers are `OMX.ffmedia3.<codec>`/`FFMedia3-<codec>` shapes, see
 * `FfmpegCodecInfo`).
 */
@UnstableApi
object FfmpegDiagnostics {

    /** What happened; [detail] carries the specifics. */
    @UnstableApi
    enum class Kind {
        /** A native library could not be loaded (missing for the device's ABI, or rejected). */
        NATIVE_LIBRARY_NOT_LOADED,

        /** An embedded font was refused by the subtitle renderer (libass could not use it). */
        FONT_REFUSED,

        /** An attachment of the container was not handed over (over the size limit, or damaged). */
        ATTACHMENT_REFUSED,
    }

    /** Receives one diagnostic event; see [FfmpegDiagnostics]. */
    @UnstableApi
    fun interface Observer {
        fun onEvent(kind: Kind, library: String, detail: String)
    }

    private val observers = CopyOnWriteArrayList<Observer>()

    /** Registers [observer]; it sees the events from now on. Returns the observer, for chaining. */
    @JvmStatic
    fun addObserver(observer: Observer): Observer {
        observers.add(observer)
        return observer
    }

    /** Removes [observer] (a no-op when it was not added). */
    @JvmStatic
    fun removeObserver(observer: Observer) {
        observers.remove(observer)
    }

    /** Reports one event to every observer; exceptions of an observer are swallowed. */
    @JvmStatic
    fun report(kind: Kind, library: String, detail: String) {
        for (observer in observers) {
            try {
                observer.onEvent(kind, library, detail)
            } catch (e: RuntimeException) {
                // A diagnostics observer must never take playback down with it.
            }
        }
    }
}
