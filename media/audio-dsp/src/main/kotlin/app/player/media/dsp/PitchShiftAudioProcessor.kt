package app.player.media.dsp

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.audio.DefaultAudioSink
import app.player.core.model.VoiceParams
import app.player.core.log.AppLogger
import java.nio.ByteBuffer

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PitchShiftAudioProcessor(
    private val log: AppLogger = app.player.core.log.NoopAppLogger
) : BaseAudioProcessor() {

    private data class VoicePitch(val voice: VoiceParams?, val pitch: Float)

    // Voice parameters and pitch live in one snapshot so a preset change takes
    // effect atomically on the playback thread (M2).
    private val voicePitch = java.util.concurrent.atomic.AtomicReference(VoicePitch(null, 1f))

    @Volatile
    private var fallbackReason: String? = null

    @Volatile
    private var handle = 0L
    private var handleChannels = 0
    private var handleRate = 0
    @Volatile
    private var bytesPerFrame = 0
    private var appliedPitch = Float.NaN
    private var appliedVoice: VoiceParams? = null
    private var shifting = false

    // Set by onConfigure when the chain must reset Sonic first (posted to the
    // playback looper); native pitch stays bypassed until the chain confirms.
    @Volatile
    private var nativePitchPending = false

    // Carry buffer for a split PCM frame (1..bytesPerFrame-1 trailing bytes) so
    // a decoder that splits a 16-bit stereo frame across buffers never shifts
    // left/right channels. Max frame size is 4 bytes (PCM16 stereo).
    private val carry = ByteArray(4)
    private var carrySize = 0
    private var scratch: ByteBuffer? = null

    val active: Boolean
        get() = handle != 0L && bytesPerFrame > 0

    /** True while the native engine actually applies pitch and voice processing. */
    internal val shiftingPitchNow: Boolean
        get() = active && !nativePitchPending

    /** Called by the chain once Sonic's pitch reset was applied. */
    internal fun confirmNativePitch() {
        nativePitchPending = false
    }

    val fallback: String?
        get() = fallbackReason

    /** Clears a stale "native" fallback after a successful runtime reload. */
    fun clearStaleFallback() {
        if (fallbackReason == "native" && PitchShiftNative.available) fallbackReason = null
    }

    @Volatile
    internal var onPitchOwnerChanged: ((nativeOwnsPitch: Boolean) -> Unit)? = null

    fun setPitch(pitch: Float) {
        val clean = sanitizePitch(pitch)
        voicePitch.updateAndGet { it.copy(pitch = clean) }
    }

    /** Applies a voice preset and its pitch in one write (see M2). */
    fun setVoiceAndPitch(params: VoiceParams?, pitch: Float) {
        voicePitch.set(VoicePitch(params, sanitizePitch(pitch)))
    }

    private fun sanitizePitch(pitch: Float): Float =
        if (pitch.isFinite() && pitch > 0f) pitch else 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Runs on the playback thread: wait here, not on Main, for a load that is
        // still in flight, so the first configuration sees its final result.
        PitchShiftNative.awaitPendingLoad()
        if (rejectsFormat(
                PitchShiftNative.available,
                inputAudioFormat.encoding,
                inputAudioFormat.channelCount
            )
        ) {

            fallbackReason = if (PitchShiftNative.available) "format" else "native"
            destroyHandle()
            bytesPerFrame = 0
            shifting = false
            nativePitchPending = false
            onPitchOwnerChanged?.invoke(false)
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (handle == 0L ||
            handleChannels != inputAudioFormat.channelCount ||
            handleRate != inputAudioFormat.sampleRate
        ) {
            destroyHandle()
            val newHandle = nativeOps.create(inputAudioFormat.channelCount, inputAudioFormat.sampleRate)
            if (newHandle == 0L) {

                fallbackReason = "native"

                bytesPerFrame = 0
                shifting = false
                nativePitchPending = false
                onPitchOwnerChanged?.invoke(false)
                return AudioProcessor.AudioFormat.NOT_SET
            }
            handleChannels = inputAudioFormat.channelCount
            handleRate = inputAudioFormat.sampleRate
            appliedPitch = Float.NaN
            appliedVoice = null

            fallbackReason = null
            bytesPerFrame = 2 * inputAudioFormat.channelCount
            handle = newHandle
        } else {

            if (handle != 0L) {
                sameFormatReset(handle)
            }
            fallbackReason = null
            bytesPerFrame = 2 * inputAudioFormat.channelCount
        }
        shifting = false
        // With a chain attached, Sonic may still hold the old pitch until the
        // posted ownership reset runs: keep native pitch off until then.
        nativePitchPending = onPitchOwnerChanged != null
        onPitchOwnerChanged?.invoke(true)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inStart = inputBuffer.position()
        val inBytes = inputBuffer.remaining()
        if (bytesPerFrame <= 0) {
            // Unconfigured: discard so the sink cannot spin on unread input.
            carrySize = 0
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val oldCarry = carrySize
        val totalBytes = oldCarry + inBytes
        val frames = totalBytes / bytesPerFrame
        if (frames == 0) {
            // Still less than one frame: keep the bytes for the next buffer so a
            // split sample frame never loses its channels.
            val keep = minOf(inBytes, carry.size - oldCarry)
            if (keep > 0) {
                inputBuffer.get(carry, oldCarry, keep)
                carrySize = oldCarry + keep
            }
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val usedBytes = frames * bytesPerFrame
        val trailing = totalBytes - usedBytes
        val fromInput = usedBytes - oldCarry

        // A partial frame left over from the previous buffer must be prepended
        // to the input of this one; JNI needs one contiguous direct buffer.
        val src: ByteBuffer
        val startPos: Int
        if (oldCarry == 0 && trailing == 0 && inputBuffer.isDirect && (inStart and 1) == 0) {
            // Use a view, not inputBuffer itself: consuming inputBuffer below
            // must not hide these samples from putBounded().
            startPos = inStart
            src = inputBuffer.duplicate().also {
                it.limit(inStart + usedBytes)
                it.position(inStart)
            }
        } else {
            val scratchBuf = scratchFor(usedBytes)
            scratchBuf.clear()
            if (oldCarry > 0) scratchBuf.put(carry, 0, oldCarry)
            val savedLimit = inputBuffer.limit()
            inputBuffer.limit(inStart + fromInput)
            scratchBuf.put(inputBuffer)
            inputBuffer.limit(savedLimit)
            scratchBuf.flip()
            src = scratchBuf
            startPos = 0
        }

        // Park the trailing partial frame for the next buffer. Its offset is
        // fixed: the scratch copy above moved inputBuffer.position().
        if (trailing > 0) {
            inputBuffer.position(inStart + fromInput)
            inputBuffer.get(carry, 0, trailing)
            carrySize = trailing
        } else {
            carrySize = 0
        }
        // The sink requires every input byte to be consumed, even bytes parked in carry.
        inputBuffer.position(inputBuffer.limit())

        val snapshot = voicePitch.get()
        val pitch = snapshot.pitch
        val voice = snapshot.voice
        val wantShift = handle != 0L && !nativePitchPending && shouldShift(pitch, voice != null)

        if (!wantShift) {

            val tailFrames = if (shifting) sanitizeTailFrames(
                nativeOps.flushFrames(handle), handleRate
            ) else 0
            val tailBytes = tailFrames * bytesPerFrame
            val out = replaceOutputBuffer(tailBytes + usedBytes)
            var wroteTail = 0
            if (tailBytes > 0 && nativeOps.flush(handle, out, 0, tailFrames)) {
                wroteTail = tailBytes
            }
            shifting = false
            out.position(wroteTail)
            putBounded(out, src, "passthrough")
            out.flip()
            return
        }

        if (!shifting) {
            nativeOps.reset(handle)
            shifting = true
        }

        if (voice != appliedVoice) {
            pushVoice(handle, voice)
            appliedVoice = voice
        }
        if (pitch != appliedPitch) {
            nativeOps.setPitch(handle, pitch)
            appliedPitch = pitch
        }

        val out = replaceOutputBuffer(usedBytes)
        val ok = nativeOps.process(handle, src, startPos, out, 0, frames)
        if (ok) {
            out.position(usedBytes)
        } else {
            putBounded(out, src, "process-fallback")
        }
        out.flip()
    }

    private fun scratchFor(size: Int): ByteBuffer {
        val cur = scratch
        if (cur != null && cur.isDirect && cur.capacity() >= size) {
            cur.clear()
            return cur
        }
        val next = ByteBuffer.allocateDirect(size)
        scratch = next
        return next
    }

    override fun onQueueEndOfStream() {
        // Drop any parked partial frame: the next stream must not inherit stale bytes.
        carrySize = 0
        if (!shifting || handle == 0L) return

        val pending: ByteArray? = if (hasPendingOutput()) {
            val p = getOutput()
            ByteArray(p.remaining()).also { p.get(it) }
        } else null

        val tailFrames = sanitizeTailFrames(nativeOps.flushFrames(handle), handleRate)
        val tailBytes = tailFrames * bytesPerFrame
        val pendingBytes = pending?.size ?: 0
        val out = replaceOutputBuffer(pendingBytes + tailBytes)

        if (pending != null) {
            val n = minOf(pending.size, out.remaining())
            if (n != pending.size) {
                log.warn(
                    "PitchShift",
                    "EOS pending copy clamped: pending=" + pending.size + " remaining=" + out.remaining()
                )
            }
            if (n > 0) out.put(pending, 0, n)
        }

        val ok = tailBytes > 0 && nativeOps.flush(handle, out, pendingBytes, tailFrames)
        out.position(pendingBytes + if (ok) tailBytes else 0)
        out.flip()
        shifting = false
    }

    override fun onFlush() {
        shifting = false
        carrySize = 0
        if (handle != 0L) nativeOps.reset(handle)
    }

    override fun onReset() {
        destroyHandle()
        bytesPerFrame = 0
        shifting = false
        carrySize = 0
    }

    private fun destroyHandle() {
        if (handle != 0L) nativeOps.destroy(handle)
        handle = 0L
        carrySize = 0
        bytesPerFrame = 0
        handleChannels = 0
        handleRate = 0
        appliedPitch = Float.NaN
        appliedVoice = null
    }

    private fun pushVoice(handle: Long, voice: VoiceParams?) {
        if (voice == null) {
            nativeOps.setVoice(handle, 0f, 0f, 0f, FloatArray(0))
            return
        }
        val eq = FloatArray(voice.bands.size * 4)
        voice.bands.forEachIndexed { i, band ->
            val base = i * 4
            eq[base] = band.freqHz
            eq[base + 1] = band.gainDb
            eq[base + 2] = band.q
            eq[base + 3] = band.type.toFloat()
        }
        nativeOps.setVoice(
            handle, voice.formantSemitones, voice.tonalityHz, voice.gainDb, eq
        )
    }

    private fun putBounded(out: ByteBuffer, src: ByteBuffer, where: String) {
        val n = minOf(src.remaining(), out.remaining())
        if (n != src.remaining()) {
            log.warn("PitchShift", "copy clamped in " + where + ": src=" + src.remaining() + " remaining=" + out.remaining())
        }
        if (n > 0) {
            val savedLimit = src.limit()
            src.limit(src.position() + n)
            out.put(src)
            src.limit(savedLimit)
        }
    }

    internal interface PitchNativeOps {
        fun create(channels: Int, sampleRate: Int): Long
        fun destroy(handle: Long)
        fun setPitch(handle: Long, pitch: Float)
        fun setVoice(handle: Long, formantSemitones: Float, tonalityHz: Float, gainDb: Float, eq: FloatArray)
        fun reset(handle: Long)
        fun flushFrames(handle: Long): Int
        fun process(handle: Long, input: ByteBuffer, inOffset: Int, output: ByteBuffer, outOffset: Int, frames: Int): Boolean
        fun flush(handle: Long, output: ByteBuffer, outOffset: Int, frames: Int): Boolean
    }

    private object DefaultPitchNativeOps : PitchNativeOps {
        override fun create(channels: Int, sampleRate: Int) =
            PitchShiftNative.nativeCreate(channels, sampleRate)
        override fun destroy(handle: Long) = PitchShiftNative.nativeDestroy(handle)
        override fun setPitch(handle: Long, pitch: Float) = PitchShiftNative.nativeSetPitch(handle, pitch)
        override fun setVoice(handle: Long, formantSemitones: Float, tonalityHz: Float, gainDb: Float, eq: FloatArray) =
            PitchShiftNative.nativeSetVoice(handle, formantSemitones, tonalityHz, gainDb, eq)
        override fun reset(handle: Long) = PitchShiftNative.nativeReset(handle)
        override fun flushFrames(handle: Long) = PitchShiftNative.nativeFlushFrames(handle)
        override fun process(handle: Long, input: ByteBuffer, inOffset: Int, output: ByteBuffer, outOffset: Int, frames: Int) =
            PitchShiftNative.nativeProcess(handle, input, inOffset, output, outOffset, frames)
        override fun flush(handle: Long, output: ByteBuffer, outOffset: Int, frames: Int) =
            PitchShiftNative.nativeFlush(handle, output, outOffset, frames)
    }

    companion object {

        internal var nativeOps: PitchNativeOps = DefaultPitchNativeOps

        internal fun shouldShift(pitch: Float, hasVoice: Boolean): Boolean =
            hasVoice || kotlin.math.abs(pitch - 1f) > 0.001f

        internal var sameFormatReset: (Long) -> Unit =
            { handle -> PitchShiftNative.nativeReset(handle) }

        internal fun sanitizeTailFrames(frames: Int, sampleRate: Int): Int {
            val cap = if (sampleRate > 0) sampleRate / 4 else 12_000
            return frames.coerceIn(0, cap)
        }

        internal fun rejectsFormat(
            nativeAvailable: Boolean,
            encoding: Int,
            channelCount: Int
        ): Boolean =
            !nativeAvailable ||
                encoding != C.ENCODING_PCM_16BIT ||
                channelCount !in 1..2
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PitchAudioProcessorChain(
    private val shifter: PitchShiftAudioProcessor
) : DefaultAudioSink.DefaultAudioProcessorChain(shifter) {

    private val paramLock = Any()
    private var requestedSpeed = 1f
    private var requestedPitch = 1f
    private var sonicPitch = 1f
    // True while a posted ownership change has not reached Sonic yet.
    private var ownershipPostPending = false

    // Monotonic generation: bumped on EVERY parameter or ownership change. A
    // posted ownership runnable carries its generation; if anything newer
    // happened before the runnable runs, it is dropped — a stale runnable can
    // never revert speed or pitch (the old pitch-only check missed speed).
    private var paramGeneration = 0L

    // The sink's playback-thread looper, captured the first time
    // applyPlaybackParameters runs on that thread. super.applyPlaybackParameters
    // must run THERE, not on Main: it mutates SonicAudioProcessor state that the
    // sink also touches from the playback thread.
    private var applyHandler: android.os.Handler? = null

    // Test seams for the posted-ownership path (BaseAudioProcessor exposes no
    // observable state): counts posts that ran vs. posts dropped as stale.
    // Not read by production code.
    @Volatile internal var postedOwnershipApplied = 0
        private set
    @Volatile internal var postedOwnershipDropped = 0
        private set

    init {
        shifter.onPitchOwnerChanged = owner@{ nativeOwnsPitch ->
            val speed: Float
            val wanted: Float
            val generation: Long
            val handler: android.os.Handler?
            val previous: Float
            synchronized(paramLock) {
                wanted = if (nativeOwnsPitch) 1f else requestedPitch
                if (wanted == sonicPitch) {
                    // Sonic is already neutral and nothing is queued: no post will
                    // ever confirm native ownership, so confirm it here.
                    if (nativeOwnsPitch && !ownershipPostPending) shifter.confirmNativePitch()
                    return@owner
                }
                speed = requestedSpeed
                previous = sonicPitch
                handler = applyHandler
                // Before the first applyPlaybackParameters the looper is unknown;
                // do not claim Sonic's pitch changed when nothing can be posted.
                if (handler == null) return@owner
                sonicPitch = wanted
                paramGeneration++
                generation = paramGeneration
                ownershipPostPending = true
            }
            // H8-3: onConfigure() runs while DefaultAudioSink is configuring this
            // chain; re-entering applyPlaybackParameters() synchronously from
            // inside it is unsafe. Post out of band on the playback thread.
            val posted = handler!!.post { applyPosted(PlaybackParameters(speed, wanted), generation) }
            if (!posted) {
                synchronized(paramLock) {
                    // Handler looper quit: roll back the claim so a later identical
                    // request is not short-circuited by a false sonicPitch value.
                    if (paramGeneration == generation) {
                        sonicPitch = previous
                        ownershipPostPending = false
                    }
                }
            }
        }
    }

    private fun applyPosted(params: PlaybackParameters, generation: Long) {
        synchronized(paramLock) {
            // Stale decision: a newer parameters change superseded it.
            if (generation != paramGeneration) {
                postedOwnershipDropped++
                return
            }
            ownershipPostPending = false
        }
        postedOwnershipApplied++
        super.applyPlaybackParameters(params)
        // Sonic no longer applies pitch: native processing may start.
        shifter.confirmNativePitch()
    }

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        val speed = playbackParameters.speed
        val pitch = playbackParameters.pitch
        // Native pitch is only safe when the native engine is actually configured on
        // the current audio path: after a runtime reload succeeded while the path is
        // still unconfigured, Sonic must keep owning pitch until onConfigure() runs.
        val nativeExpected = PitchShiftNative.available && shifter.fallback == null && shifter.active
        val targetSonicPitch = if (nativeExpected) 1f else pitch
        synchronized(paramLock) {
            // Capture the playback thread's looper once; used for posted
            // ownership changes so they run on this exact thread.
            if (applyHandler == null) {
                android.os.Looper.myLooper()?.let {
                    applyHandler = android.os.Handler(it)
                }
            }
            requestedSpeed = speed
            requestedPitch = pitch
            sonicPitch = targetSonicPitch
            ownershipPostPending = false
            paramGeneration++
        }
        shifter.setPitch(pitch)
        // Sonic is reset synchronously here, so native ownership is safe now.
        if (nativeExpected) shifter.confirmNativePitch()
        val result = super.applyPlaybackParameters(PlaybackParameters(speed, targetSonicPitch))
        return PlaybackParameters(result.speed, pitch)
    }
}
