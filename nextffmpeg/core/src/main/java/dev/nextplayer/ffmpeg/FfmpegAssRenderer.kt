package dev.nextplayer.ffmpeg

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.metadata.id3.BinaryFrame
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Lazily renders complete ASS/SSA scripts (sidecar files) with libass.
 *
 * Unlike [AssSubtitleParser], which rasterises every event interval up
 * front, this renderer keeps the script in libass and renders only the frame
 * for the current playback time. Memory use does not grow with the number of
 * events. It follows the real video output size reported by the player, so
 * libass uses the correct storage size and pixel aspect for any video shape.
 */
@UnstableApi
internal class FfmpegAssRenderer(
    private val output: TextOutput,
    outputLooper: Looper?,
) : BaseRenderer(C.TRACK_TYPE_TEXT) {

    private val handler = outputLooper?.let { Handler(it) }
    private val holder = FormatHolder()
    private val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    private var format: Format? = null
    private var scriptLoaded = false
    // True once the script sample stream has been read to its end. Like
    // Media3's TextRenderer, the renderer is ended then: the player still waits
    // for the period duration before it reports STATE_ENDED.
    private var outputStreamEnded = false
    private var handle = 0L
    private var lease: NativeHandleLease? = null
    private var width = DEFAULT_WIDTH
    private var height = DEFAULT_HEIGHT
    private var lastRenderTimeUs = Long.MIN_VALUE
    private var lastRenderRealtimeMs = 0L
    private var lastWidth = 0
    private var lastHeight = 0
    // libass hands back the same Bitmap object while the subtitle image is
    // unchanged. The cues are only rebuilt when the image or its bounds change.
    private var lastBitmap: Bitmap? = null
    private var lastBounds: IntArray? = null

    override fun getName(): String = TAG

    override fun isReady(): Boolean = true

    // A renderer that never ends keeps the player from reaching STATE_ENDED
    // while an ASS track is selected, so mirror TextRenderer here.
    override fun isEnded(): Boolean = outputStreamEnded

    override fun supportsFormat(format: Format): Int {
        val mime = format.sampleMimeType
        val supported = mime == MimeTypes.TEXT_SSA && format.initializationData.size < 2
        return RendererCapabilities.create(
            when {
                !supported -> if (MimeTypes.isText(mime)) C.FORMAT_UNSUPPORTED_SUBTYPE else C.FORMAT_UNSUPPORTED_TYPE
                format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
                !FfmpegAss.isAvailable() -> C.FORMAT_UNSUPPORTED_SUBTYPE
                else -> C.FORMAT_HANDLED
            },
        )
    }

    override fun onStreamChanged(
        formats: Array<Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        format = formats[0]
        resetDecoder()
        updateOutput(emptyList(), startPositionUs)
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        // Keep the loaded script. A seek only changes the render time, but the
        // sample stream restarts and must be read to its end again.
        input.clear()
        outputStreamEnded = false
        forceRenderNext()
        updateOutput(emptyList(), positionUs)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // Read the script and then the end of the stream. The stream must be
        // read to its end for isEnded(), even when the script is already loaded
        // because a seek restarted the stream.
        if (!outputStreamEnded) loadSample()
        val activeHandle = handle
        if (activeHandle == 0L) return

        val now = SystemClock.elapsedRealtime()
        // Bound bitmap allocations while still reacting to seeks and viewport changes.
        if (width == lastWidth && height == lastHeight &&
            lastRenderTimeUs != Long.MIN_VALUE && positionUs >= lastRenderTimeUs &&
            positionUs - lastRenderTimeUs < RENDER_INTERVAL_US && now - lastRenderRealtimeMs < RENDER_INTERVAL_MS
        ) {
            return
        }
        lastRenderTimeUs = positionUs
        lastRenderRealtimeMs = now
        lastWidth = width
        lastHeight = height

        val bounds = IntArray(6)
        val bitmap = FfmpegAssNative.nativeAssRender(activeHandle, positionUs / 1000L, width, height, bounds)
        if (bitmap === lastBitmap && (bitmap == null || bounds.contentEquals(lastBounds ?: EMPTY_BOUNDS))) {
            // Nothing changed since the cues that are already on screen.
            return
        }
        lastBitmap = bitmap
        lastBounds = bounds.copyOf()
        val cues = if (bitmap == null) emptyList() else listOf(assBitmapCue(bitmap, bounds))
        updateOutput(cues, positionUs)
    }

    private fun loadSample() {
        if (outputStreamEnded) return
        // A stream holds at most a format, the script sample and the end of
        // stream. Read them in one pass instead of one item per render cycle.
        repeat(MAX_STREAM_READS) {
            if (outputStreamEnded) return
            input.clear()
            when (readSource(holder, input, 0)) {
                C.RESULT_NOTHING_READ -> {
                    // BaseRenderer reports the end of a stream that is not the
                    // final one as RESULT_NOTHING_READ; the buffer still carries
                    // the end-of-stream flag, as in Media3's TextRenderer.
                    if (input.isEndOfStream) outputStreamEnded = true
                    return
                }
                C.RESULT_FORMAT_READ -> {
                    val next = holder.format
                    if (next != null) {
                        if (format != null && next != format) resetDecoder()
                        format = next
                    }
                }
                C.RESULT_BUFFER_READ -> {
                    if (input.isEndOfStream) {
                        outputStreamEnded = true
                        return
                    }
                    input.flip()
                    val data = input.data ?: return
                    val length = data.remaining()
                    // A seek restarts the stream and the extractor sends the same
                    // script again; keep the script that is already loaded.
                    if (!scriptLoaded && length in 1..MAX_SCRIPT_BYTES) {
                        val bytes = ByteArray(length)
                        data.get(bytes)
                        loadScript(bytes)
                    }
                }
            }
        }
    }

    private fun loadScript(bytes: ByteArray) {
        if (!ensureHandle()) return
        val normalized = normalizeText(bytes)
        if (FfmpegAssNative.nativeAssLoadScript(handle, normalized)) {
            scriptLoaded = true
            forceRenderNext()
            // Clear any stale cue from the previous script or state.
            updateOutput(emptyList(), lastRenderTimeUs.coerceAtLeast(0L))
        }
    }

    private fun ensureHandle(): Boolean {
        if (handle != 0L) return true
        if (!FfmpegAss.isAvailable()) return false
        val current = format ?: return false
        val fonts = collectFonts(current)
        val fontPaths = FfmpegFonts.systemFontFiles().toTypedArray()
        handle = FfmpegAssNative.nativeAssCreate(ByteArray(0), fonts, fontPaths)
        if (handle != 0L) {
            lease = NativeHandleReaper.register(this, handle, FfmpegAssNative::nativeAssRelease)
        }
        return handle != 0L
    }

    private fun resetDecoder() {
        lease?.release()
        lease = null
        handle = 0L
        scriptLoaded = false
        outputStreamEnded = false
        forceRenderNext()
    }

    private fun forceRenderNext() {
        lastRenderTimeUs = Long.MIN_VALUE
        lastWidth = 0
        lastHeight = 0
        lastBitmap = null
        lastBounds = null
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        when (messageType) {
            Renderer.MSG_SET_VIDEO_OUTPUT_RESOLUTION -> {
                val size = message as? Size ?: return
                setViewportSize(size.width, size.height)
            }
            else -> super.handleMessage(messageType, message)
        }
    }

    private fun setViewportSize(width: Int, height: Int) {
        // A bare or detached surface can report zeros; keep the last usable canvas.
        if (width <= 0 || height <= 0) return
        val scale = minOf(1.0, MAX_RENDER_WIDTH.toDouble() / width, MAX_RENDER_HEIGHT.toDouble() / height)
        val newWidth = maxOf(1, (width * scale).toInt())
        val newHeight = maxOf(1, (height * scale).toInt())
        if (newWidth == this.width && newHeight == this.height) return
        this.width = newWidth
        this.height = newHeight
        forceRenderNext()
    }

    private fun updateOutput(cues: List<Cue>, positionUs: Long) {
        val group = CueGroup(cues, positionUs)
        val update = Runnable {
            @Suppress("DEPRECATION")
            output.onCues(cues)
            output.onCues(group)
        }
        if (handler == null) {
            update.run()
        } else {
            // A slow UI must not deliver stale cues after a clear or seek.
            handler.removeCallbacksAndMessages(null)
            handler.post(update)
        }
    }

    override fun onDisabled() {
        resetDecoder()
        updateOutput(emptyList(), 0L)
        format = null
    }

    override fun onRelease() {
        resetDecoder()
        handler?.removeCallbacksAndMessages(null)
    }

    private fun normalizeText(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val charset: Charset? = when {
                b0 == 0xFF && b1 == 0xFE -> StandardCharsets.UTF_16LE
                b0 == 0xFE && b1 == 0xFF -> StandardCharsets.UTF_16BE
                else -> null
            }
            if (charset != null) return String(bytes, charset).toByteArray(StandardCharsets.UTF_8)
        }
        return bytes
    }

    private fun collectFonts(format: Format): Array<ByteArray> {
        val metadata = format.metadata ?: return emptyArray()
        val result = ArrayList<ByteArray>()
        for (i in 0 until metadata.length()) {
            val entry = metadata[i]
            if (entry is BinaryFrame && entry.id in FONT_METADATA_IDS) {
                result.add(entry.data)
            }
        }
        return result.toTypedArray()
    }

    private companion object {
        const val TAG = "FfmpegAssRenderer"
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val MAX_RENDER_WIDTH = 1920
        const val MAX_RENDER_HEIGHT = 1080
        const val MAX_SCRIPT_BYTES = 16 * 1024 * 1024
        const val RENDER_INTERVAL_US = 100_000L
        const val RENDER_INTERVAL_MS = 33L
        const val MAX_STREAM_READS = 8
        val EMPTY_BOUNDS = IntArray(6)
        val FONT_METADATA_IDS = setOf(
            "nextffmpeg/matroska-font",
            "matroska-font",
            "androidx.media3.extractor.text.ssa.font",
        )
    }
}
