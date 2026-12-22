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

    @Volatile
    private var targetPitch = 1f

    @Volatile
    private var voiceParams: VoiceParams? = null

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

    val active: Boolean
        get() = handle != 0L && bytesPerFrame > 0

    val fallback: String?
        get() = fallbackReason

    @Volatile
    internal var onPitchOwnerChanged: ((nativeOwnsPitch: Boolean) -> Unit)? = null

    fun setPitch(pitch: Float) {
        targetPitch = if (pitch.isFinite() && pitch > 0f) pitch else 1f
    }

    fun setVoiceParams(params: VoiceParams?) {
        voiceParams = params
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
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
            onPitchOwnerChanged?.invoke(false)
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (handle == 0L ||
            handleChannels != inputAudioFormat.channelCount ||
            handleRate != inputAudioFormat.sampleRate
        ) {
            destroyHandle()
            val newHandle = PitchShiftNative.nativeCreate(inputAudioFormat.channelCount, inputAudioFormat.sampleRate)
            if (newHandle == 0L) {

                fallbackReason = "native"

                bytesPerFrame = 0
                shifting = false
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
        onPitchOwnerChanged?.invoke(true)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inBytes = inputBuffer.remaining()
        if (bytesPerFrame <= 0) {
            // Unconfigured: discard so the sink cannot spin on unread input.
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val frames = inBytes / bytesPerFrame
        if (frames == 0) {
            // Less than one frame cannot be processed; drop it so the sink always makes progress.
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val pitch = targetPitch
        val voice = voiceParams
        val wantShift = handle != 0L && shouldShift(pitch, voice != null)

        if (!wantShift) {

            val tailFrames = if (shifting) sanitizeTailFrames(
                PitchShiftNative.nativeFlushFrames(handle), handleRate
            ) else 0
            val tailBytes = tailFrames * bytesPerFrame
            val out = replaceOutputBuffer(tailBytes + inBytes)
            var wroteTail = 0
            if (tailBytes > 0 && PitchShiftNative.nativeFlush(handle, out, 0, tailFrames)) {
                wroteTail = tailBytes
            }
            shifting = false
            out.position(wroteTail)
            putBounded(out, inputBuffer, "passthrough")
            out.flip()
            return
        }

        if (!shifting) {
            PitchShiftNative.nativeReset(handle)
            shifting = true
        }

        if (voice != appliedVoice) {
            pushVoice(handle, voice)
            appliedVoice = voice
        }
        if (pitch != appliedPitch) {
            PitchShiftNative.nativeSetPitch(handle, pitch)
            appliedPitch = pitch
        }

        val usedBytes = frames * bytesPerFrame

        val savedLimit = inputBuffer.limit()
        val startPos = inputBuffer.position()
        inputBuffer.limit(startPos + usedBytes)
        val out = replaceOutputBuffer(usedBytes)
        val ok = PitchShiftNative.nativeProcess(handle, inputBuffer, startPos, out, 0, frames)
        inputBuffer.limit(savedLimit)
        if (ok) {
            out.position(usedBytes)
        } else {

            inputBuffer.position(startPos)
            putBounded(out, inputBuffer, "process-fallback")
        }
        // Consume a trailing partial frame too (inBytes % bytesPerFrame).
        inputBuffer.position(savedLimit)
        out.flip()
    }

    override fun onQueueEndOfStream() {
        if (!shifting || handle == 0L) return

        val pending: ByteArray? = if (hasPendingOutput()) {
            val p = getOutput()
            ByteArray(p.remaining()).also { p.get(it) }
        } else null

        val tailFrames = sanitizeTailFrames(PitchShiftNative.nativeFlushFrames(handle), handleRate)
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

        val ok = tailBytes > 0 && PitchShiftNative.nativeFlush(handle, out, pendingBytes, tailFrames)
        out.position(pendingBytes + if (ok) tailBytes else 0)
        out.flip()
        shifting = false
    }

    override fun onFlush() {
        shifting = false
        if (handle != 0L) PitchShiftNative.nativeReset(handle)
    }

    override fun onReset() {
        destroyHandle()
        bytesPerFrame = 0
        shifting = false
    }

    private fun destroyHandle() {
        if (handle != 0L) PitchShiftNative.nativeDestroy(handle)
        handle = 0L

        bytesPerFrame = 0
        handleChannels = 0
        handleRate = 0
        appliedPitch = Float.NaN
        appliedVoice = null
    }

    private fun pushVoice(handle: Long, voice: VoiceParams?) {
        if (voice == null) {
            PitchShiftNative.nativeSetVoice(handle, 0f, 0f, 0f, FloatArray(0))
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
        PitchShiftNative.nativeSetVoice(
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

    companion object {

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

    init {
        shifter.onPitchOwnerChanged = owner@{ nativeOwnsPitch ->
            val speed: Float
            val wanted: Float
            synchronized(paramLock) {
                wanted = if (nativeOwnsPitch) 1f else requestedPitch
                if (wanted == sonicPitch) return@owner
                speed = requestedSpeed
                sonicPitch = wanted
            }
            super.applyPlaybackParameters(PlaybackParameters(speed, wanted))
        }
    }

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        val speed = playbackParameters.speed
        val pitch = playbackParameters.pitch
        val nativeExpected = PitchShiftNative.available && shifter.fallback == null
        val targetSonicPitch = if (nativeExpected) 1f else pitch
        synchronized(paramLock) {
            requestedSpeed = speed
            requestedPitch = pitch
            sonicPitch = targetSonicPitch
        }
        shifter.setPitch(pitch)
        val result = super.applyPlaybackParameters(PlaybackParameters(speed, targetSonicPitch))
        return PlaybackParameters(result.speed, pitch)
    }
}
