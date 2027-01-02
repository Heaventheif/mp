package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrainingDecoderTest {

    /** Leaks one delayed frame per input and emits it while draining. */
    private class FakeDecoder(
        numBuffers: Int = 2,
        threadName: String = "NextFFmpeg-test-decoder",
        private val throwOnDecode: Boolean = false,
    ) : DrainingDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException>(
        arrayOfNulls(numBuffers),
        arrayOfNulls(numBuffers),
        threadName,
    ) {
        private var pending = 0
        var releasedOutputs = 0
        var outputTimeUs = 0L

        override fun releaseOutputBuffer(outputBuffer: SimpleDecoderOutputBuffer) {
            releasedOutputs++
            super.releaseOutputBuffer(outputBuffer)
        }

        override fun getName(): String = "fake"

        override fun createInputBuffer(): DecoderInputBuffer =
            DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

        override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
            SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

        override fun createUnexpectedDecodeException(error: Throwable): FfmpegDecoderException =
            FfmpegDecoderException("Unexpected error", error)

        override fun onFlush() {
            pending = 0
        }

        override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: SimpleDecoderOutputBuffer): DecodeResult {
            if (throwOnDecode) throw IllegalStateException("decode failed")
            if (inputBuffer.isEndOfStream) {
                if (pending == 0) return DecodeResult.END_OF_STREAM
                pending--
                outputBuffer.init(outputTimeUs, 4)
                return DecodeResult.OUTPUT
            }
            pending += 2
            pending--
            outputBuffer.init(outputTimeUs, 4)
            return DecodeResult.OUTPUT
        }
    }

    private fun queueInput(decoder: FakeDecoder, endOfStream: Boolean = false, firstSample: Boolean = false) {
        val input = checkNotNull(decoder.dequeueInputBuffer())
        if (endOfStream) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
        if (firstSample) input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE)
        decoder.queueInputBuffer(input)
    }

    private fun awaitOutput(decoder: FakeDecoder): SimpleDecoderOutputBuffer? {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            decoder.dequeueOutputBuffer()?.let { return it }
            Thread.sleep(2)
        }
        return null
    }

    @Test
    fun emitsDelayedFramesBeforeEndOfStreamMarker() {
        val decoder = FakeDecoder()
        try {
            queueInput(decoder)
            val immediate = awaitOutput(decoder)
            assertNotNull(immediate)
            assertFalse(immediate!!.isEndOfStream)
            immediate.release()

            // One EOS input must emit the delayed frame, then the EOS marker.
            queueInput(decoder, endOfStream = true)
            val delayed = awaitOutput(decoder)
            assertNotNull("Delayed frame must be emitted at end of stream", delayed)
            assertFalse(delayed!!.isEndOfStream)
            delayed.release()

            val marker = awaitOutput(decoder)
            assertNotNull("End-of-stream marker must be emitted", marker)
            assertTrue(marker!!.isEndOfStream)
            marker.release()
        } finally {
            decoder.release()
        }
    }

    @Test
    fun flushClearsQueuedOutput() {
        val decoder = FakeDecoder()
        try {
            queueInput(decoder)
            Thread.sleep(50)
            decoder.flush()
            assertNull(decoder.dequeueOutputBuffer())
            queueInput(decoder)
            val output = awaitOutput(decoder)
            assertNotNull("Decoder must work after flush", output)
            output!!.release()
        } finally {
            decoder.release()
        }
    }

    @Test
    fun drainWakesWhenHeldOutputBufferIsReleased() {
        // One output buffer: while draining end of stream the decode thread has
        // no free output buffer and the input queue is empty. Releasing the
        // held buffer must wake it, or the drain hangs forever.
        val decoder = FakeDecoder(numBuffers = 1)
        try {
            queueInput(decoder)
            val first = awaitOutput(decoder)
            assertNotNull("First frame must be emitted", first)

            queueInput(decoder, endOfStream = true)
            Thread.sleep(100)
            first!!.release()

            val delayed = awaitOutput(decoder)
            assertNotNull("Drain must resume after an output buffer is released", delayed)
            assertFalse(delayed!!.isEndOfStream)
            delayed.release()

            val marker = awaitOutput(decoder)
            assertNotNull("End-of-stream marker must be emitted", marker)
            assertTrue(marker!!.isEndOfStream)
            marker.release()
        } finally {
            decoder.release()
        }
    }

    @Test
    fun firstDeliveredFrameKeepsFirstSampleFlagAfterStartTimeSkip() {
        val decoder = FakeDecoder()
        try {
            decoder.setOutputStartTimeUs(100)
            queueInput(decoder, firstSample = true)
            val deadline = System.nanoTime() + 2_000_000_000L
            while (decoder.releasedOutputs == 0 && System.nanoTime() < deadline) Thread.sleep(2)
            assertNull(decoder.dequeueOutputBuffer())

            decoder.outputTimeUs = 100
            queueInput(decoder)
            val output = awaitOutput(decoder)
            assertNotNull("Frame at the start time must be delivered", output)
            assertTrue(
                "The first delivered frame must carry FIRST_SAMPLE",
                output!!.isFirstSample,
            )
            output.release()
        } finally {
            decoder.release()
        }
    }

    @Test
    fun decodeExceptionWakesCallbacks() {
        val threadName = "NextFFmpeg-test-error"
        val decoder = FakeDecoder(threadName = threadName, throwOnDecode = true)
        try {
            var notifications = 0
            val lock = Object()
            decoder.setCallback(object : androidx.media3.decoder.Decoder.Callback {
                override fun onInputBufferAvailable() {
                    synchronized(lock) { notifications++; lock.notifyAll() }
                }

                override fun onOutputBufferAvailable() {
                    synchronized(lock) { notifications++; lock.notifyAll() }
                }
            }, Runnable::run)
            queueInput(decoder)
            val deadline = System.nanoTime() + 2_000_000_000L
            synchronized(lock) {
                while (notifications == 0 && System.nanoTime() < deadline) lock.wait(50)
            }
            assertTrue("An error must wake the renderer callback", notifications > 0)
        } finally {
            decoder.release()
        }
    }

    @Test
    fun failedSubclassConstructorStopsDecodeThread() {
        val threadName = "NextFFmpeg-test-failing-ctor"
        try {
            object : DrainingDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException>(
                arrayOfNulls<DecoderInputBuffer>(1),
                arrayOfNulls<SimpleDecoderOutputBuffer>(1),
                threadName,
            ) {
                init {
                    throw FfmpegDecoderException("init failed")
                }

                override fun getName(): String = "failing"
                override fun createInputBuffer(): DecoderInputBuffer =
                    DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

                override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
                    SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

                override fun createUnexpectedDecodeException(error: Throwable): FfmpegDecoderException =
                    FfmpegDecoderException("Unexpected error", error)

                override fun decode(
                    inputBuffer: DecoderInputBuffer,
                    outputBuffer: SimpleDecoderOutputBuffer,
                ): DecodeResult = DecodeResult.NO_OUTPUT
            }
        } catch (_: FfmpegDecoderException) {
            // Expected.
        }
        val leaked = Thread.getAllStackTraces().keys.any { it.name == threadName && it.isAlive }
        assertFalse("A failed subclass constructor must not leave the decode thread running", leaked)
    }

    @Test
    fun outputBeforeStartTimeGoesThroughReleaseHook() {
        val decoder = FakeDecoder()
        try {
            decoder.setOutputStartTimeUs(100)
            queueInput(decoder)
            val deadline = System.nanoTime() + 2_000_000_000L
            while (decoder.releasedOutputs == 0 && System.nanoTime() < deadline) {
                Thread.sleep(2)
            }
            assertNull(decoder.dequeueOutputBuffer())
            assertTrue("Discarded output must use the release hook", decoder.releasedOutputs > 0)
        } finally {
            decoder.release()
        }
    }
}
