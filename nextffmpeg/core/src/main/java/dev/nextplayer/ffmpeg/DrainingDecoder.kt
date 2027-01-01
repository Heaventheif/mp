package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.DecoderOutputBuffer
import java.util.ArrayDeque
import java.util.concurrent.Executor

/**
 * Fixed-size buffer pool for decoders whose input can produce zero, one or
 * several output buffers, such as video codecs with frame threading.
 *
 * It follows Media3's `SimpleDecoder` design (bounded input and output
 * arrays, flush by reset, output start time check). In addition, an
 * end-of-stream input is decoded repeatedly until the decoder reports
 * [DecodeResult.END_OF_STREAM], so frames still held by the codec are emitted
 * before the end-of-stream marker. Media3's `SimpleDecoder` decodes an
 * end-of-stream input only once and would drop those delayed frames.
 *
 * [createInputBuffer] and [createOutputBuffer] run from the base constructor.
 * They must not read subclass fields.
 */
@UnstableApi
abstract class DrainingDecoder<
    I : DecoderInputBuffer,
    O : DecoderOutputBuffer,
    E : DecoderException,
    >(
    inputBuffers: Array<I?>,
    outputBuffers: Array<O?>,
    threadName: String = "NextFFmpeg-decoder",
) : Decoder<I, O, E> {

    protected enum class DecodeResult {
        /** [decode] filled the output buffer with a frame. */
        OUTPUT,
        /** No output is ready yet (delayed frame, skipped packet or drain retry). */
        NO_OUTPUT,
        /** The decoder drained all frames after end of stream. */
        END_OF_STREAM,
    }

    private val lock = Object()
    private val queuedInputBuffers = ArrayDeque<I>()
    private val queuedOutputBuffers = ArrayDeque<O>()
    private val availableInputBuffers = inputBuffers
    private val availableOutputBuffers = outputBuffers
    private var availableInputBufferCount = inputBuffers.size
    private var availableOutputBufferCount = outputBuffers.size
    private var dequeuedInputBuffer: I? = null
    private var exception: E? = null
    private var flushed = false
    private var released = false
    private var firstSamplePending = false
    private var skippedOutputBufferCount = 0
    private var outputStartTimeUs = C.TIME_UNSET
    private var executor: Executor? = null
    private var onOutputBufferAvailable: Runnable? = null
    private var onInputBufferAvailable: Runnable? = null
    private val threadName: String = threadName
    private var decodeThread: Thread? = null

    init {
        for (i in 0 until availableInputBufferCount) {
            availableInputBuffers[i] = createInputBuffer()
        }
        for (i in 0 until availableOutputBufferCount) {
            availableOutputBuffers[i] = createOutputBuffer()
        }
    }

    /**
     * Starts the decode thread on first use. A subclass constructor that
     * throws before any buffer is queued never starts a thread, so no thread
     * can leak when the caller never gets an instance to release.
     */
    private fun ensureDecodeThreadLocked() {
        if (decodeThread != null || released) return
        decodeThread = Thread({ decodeLoop() }, threadName).apply {
            isDaemon = true
            start()
        }
    }

    protected abstract fun createInputBuffer(): I

    protected abstract fun createOutputBuffer(): O

    protected abstract fun createUnexpectedDecodeException(error: Throwable): E

    /**
     * Tries to produce one output for [inputBuffer]. The output buffer is
     * owned by the caller. [inputBuffer] stays valid until [decode] returns,
     * except for repeated calls with the same end-of-stream buffer.
     */
    protected abstract fun decode(inputBuffer: I, outputBuffer: O): DecodeResult

    /** Called on the decode thread after [flush], before any new input. */
    protected open fun onFlush() {}

    /** Sizes every input buffer before the first queued buffer is written. */
    protected fun setInitialInputBufferSize(size: Int) {
        for (buffer in availableInputBuffers) {
            buffer?.ensureSpaceForWrite(size)
        }
    }

    protected fun isAtLeastOutputStartTimeUs(timeUs: Long): Boolean =
        synchronized(lock) { outputStartTimeUs == C.TIME_UNSET || timeUs >= outputStartTimeUs }

    /** Current output start time, or [C.TIME_UNSET] when no start time is set. */
    protected fun getOutputStartTimeUs(): Long = synchronized(lock) { outputStartTimeUs }

    override fun setCallback(callback: Decoder.Callback, executor: Executor) {
        synchronized(lock) {
            this.executor = executor
            onOutputBufferAvailable = if (callback != null) Runnable { callback.onOutputBufferAvailable() } else null
            onInputBufferAvailable = if (callback != null) Runnable { callback.onInputBufferAvailable() } else null
        }
    }

    override fun setOutputStartTimeUs(outputStartTimeUs: Long) {
        synchronized(lock) {
            check(availableInputBufferCount == availableInputBuffers.size || flushed) {
                "setOutputStartTimeUs must be called before queuing input buffers"
            }
            this.outputStartTimeUs = outputStartTimeUs
        }
    }

    override fun dequeueInputBuffer(): I? {
        synchronized(lock) {
            maybeThrowException()
            check(dequeuedInputBuffer == null || flushed) { "dequeueInputBuffer called twice" }
            dequeuedInputBuffer = if (availableInputBufferCount == 0) {
                null
            } else {
                availableInputBuffers[--availableInputBufferCount]
            }
            return dequeuedInputBuffer
        }
    }

    override fun queueInputBuffer(inputBuffer: I) {
        synchronized(lock) {
            maybeThrowException()
            check(inputBuffer === dequeuedInputBuffer) { "Input buffer was not dequeued from this decoder" }
            queuedInputBuffers.addLast(inputBuffer)
            ensureDecodeThreadLocked()
            maybeNotifyDecodeLoop()
            dequeuedInputBuffer = null
        }
    }

    override fun dequeueOutputBuffer(): O? {
        val outputBuffer = synchronized(lock) {
            maybeThrowException()
            if (queuedOutputBuffers.isEmpty()) null else queuedOutputBuffers.removeFirst()
        } ?: return null
        onOutputBufferDequeued(outputBuffer)
        return outputBuffer
    }

    /**
     * Called on the caller's thread right after [dequeueOutputBuffer] handed
     * out [outputBuffer]. Decoders use it to remember per-buffer state that the
     * renderer asks for while it holds the buffer.
     */
    protected open fun onOutputBufferDequeued(outputBuffer: O) {}

    /**
     * Returns an output buffer to the pool. Subclasses can release native
     * state first. Also called for buffers discarded after flush or before the
     * output start time, so native state is never leaked.
     */
    protected open fun releaseOutputBuffer(outputBuffer: O) {
        synchronized(lock) {
            releaseOutputBufferInternal(outputBuffer)
            maybeNotifyDecodeLoop()
        }
    }

    override fun flush() {
        val toRelease = ArrayList<O>()
        synchronized(lock) {
            flushed = true
            firstSamplePending = false
            skippedOutputBufferCount = 0
            dequeuedInputBuffer?.let { releaseInputBufferInternal(it) }
            dequeuedInputBuffer = null
            while (queuedInputBuffers.isNotEmpty()) {
                releaseInputBufferInternal(queuedInputBuffers.removeFirst())
            }
            while (queuedOutputBuffers.isNotEmpty()) {
                toRelease.add(queuedOutputBuffers.removeFirst())
            }
            lock.notifyAll()
        }
        // Release outside the lock: the subclass release callback can take
        // native locks, and the decode thread may hold those before lock.
        for (buffer in toRelease) buffer.release()
    }

    override fun release() {
        val thread: Thread?
        synchronized(lock) {
            released = true
            thread = decodeThread
            lock.notifyAll()
        }
        try {
            thread?.join()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val toRelease = ArrayList<O>()
        synchronized(lock) {
            while (queuedOutputBuffers.isNotEmpty()) {
                toRelease.add(queuedOutputBuffers.removeFirst())
            }
        }
        for (buffer in toRelease) buffer.release()
    }

    private fun decodeLoop() {
        try {
            while (true) {
                var inputBuffer: I? = null
                var handleFlush = false
                synchronized(lock) {
                    while (!released && !flushed && !canDecodeLocked()) {
                        lock.wait()
                    }
                    if (released) return
                    if (flushed) {
                        flushed = false
                        handleFlush = true
                        lock.notifyAll()
                    } else {
                        inputBuffer = queuedInputBuffers.removeFirst()
                    }
                }
                if (handleFlush) {
                    onFlush()
                    continue
                }
                val input = checkNotNull(inputBuffer)
                if (input.isFirstSample && !input.isEndOfStream) {
                    synchronized(lock) { firstSamplePending = true }
                }
                try {
                    if (input.isEndOfStream) {
                        decodeEndOfStream(input)
                    } else {
                        decodeOne(input)
                    }
                } finally {
                    releaseInputBuffer(input)
                }
            }
        } catch (e: Throwable) {
            @Suppress("UNCHECKED_CAST")
            val failure = when (e) {
                is DecoderException -> e as E
                else -> createUnexpectedDecodeException(e)
            }
            var notifyOutput: Runnable? = null
            var notifyInput: Runnable? = null
            synchronized(lock) {
                exception = failure
                lock.notifyAll()
                notifyOutput = notificationLocked(onOutputBufferAvailable)
                notifyInput = notificationLocked(onInputBufferAvailable)
            }
            // Wake a renderer waiting for a callback so it can observe the error.
            runCatching { notifyOutput?.run() }
            runCatching { notifyInput?.run() }
        }
    }

    private fun canDecodeLocked(): Boolean =
        queuedInputBuffers.isNotEmpty() && availableOutputBufferCount > 0

    private fun decodeOne(inputBuffer: I) {
        val outputBuffer = awaitOutputBuffer() ?: return
        val result = try {
            decode(inputBuffer, outputBuffer)
        } catch (e: Throwable) {
            releaseOutputBufferUnderLock(outputBuffer)
            throw e
        }
        when (result) {
            DecodeResult.OUTPUT -> publishOutputBuffer(outputBuffer)
            DecodeResult.NO_OUTPUT -> releaseOutputBufferUnderLock(outputBuffer)
            DecodeResult.END_OF_STREAM -> {
                releaseOutputBufferUnderLock(outputBuffer)
                throw createUnexpectedDecodeException(IllegalStateException("Unexpected end of stream"))
            }
        }
    }

    private fun decodeEndOfStream(inputBuffer: I) {
        while (true) {
            val outputBuffer = awaitOutputBuffer() ?: return
            val result = try {
                decode(inputBuffer, outputBuffer)
            } catch (e: Throwable) {
                releaseOutputBufferUnderLock(outputBuffer)
                throw e
            }
            when (result) {
                DecodeResult.OUTPUT -> publishOutputBuffer(outputBuffer)
                DecodeResult.NO_OUTPUT -> {
                    releaseOutputBufferUnderLock(outputBuffer)
                    // Avoid a tight loop while draining end of stream.
                    try {
                        Thread.sleep(1)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                }
                DecodeResult.END_OF_STREAM -> {
                    releaseOutputBufferUnderLock(outputBuffer)
                    val marker = awaitOutputBuffer() ?: return
                    marker.clear()
                    marker.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                    marker.timeUs = C.TIME_UNSET
                    publishOutputBuffer(marker, isEndOfStream = true)
                    return
                }
            }
        }
    }

    /** Blocks until an output buffer is free or the decoder is flushed/released. */
    private fun awaitOutputBuffer(): O? {
        synchronized(lock) {
            while (!released && !flushed && availableOutputBufferCount == 0) {
                lock.wait()
            }
            if (released || flushed || availableOutputBufferCount == 0) return null
            return availableOutputBuffers[--availableOutputBufferCount]
        }
    }

    private fun publishOutputBuffer(outputBuffer: O, isEndOfStream: Boolean = false) {
        var discard = false
        var notification: Runnable? = null
        synchronized(lock) {
            if (released || flushed) {
                discard = true
            } else {
                if (!isEndOfStream && outputBuffer.timeUs != C.TIME_UNSET &&
                    !isAtLeastOutputStartTimeUsLocked(outputBuffer.timeUs)
                ) {
                    skippedOutputBufferCount++
                    discard = true
                } else {
                    if (firstSamplePending && !isEndOfStream) {
                        outputBuffer.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE)
                        firstSamplePending = false
                    }
                    outputBuffer.skippedOutputBufferCount = skippedOutputBufferCount
                    skippedOutputBufferCount = 0
                    queuedOutputBuffers.addLast(outputBuffer)
                    notification = notificationLocked(onOutputBufferAvailable)
                }
            }
        }
        // Run the callback and release outside the lock to avoid lock-order
        // inversions with subclass release callbacks and direct executors.
        if (discard) {
            releaseOutputBuffer(outputBuffer)
        } else {
            notification?.run()
        }
    }

    private fun notificationLocked(callback: Runnable?): Runnable? {
        val targetExecutor = executor ?: return null
        val runnable = callback ?: return null
        return Runnable { targetExecutor.execute(runnable) }
    }

    private fun isAtLeastOutputStartTimeUsLocked(timeUs: Long): Boolean =
        outputStartTimeUs == C.TIME_UNSET || timeUs >= outputStartTimeUs

    private fun releaseInputBuffer(inputBuffer: I) {
        var notification: Runnable? = null
        synchronized(lock) {
            releaseInputBufferInternal(inputBuffer)
            notification = notificationLocked(onInputBufferAvailable)
            maybeNotifyDecodeLoop()
        }
        notification?.run()
    }

    private fun releaseInputBufferInternal(inputBuffer: I) {
        inputBuffer.clear()
        availableInputBuffers[availableInputBufferCount++] = inputBuffer
    }

    private fun releaseOutputBufferUnderLock(outputBuffer: O) {
        synchronized(lock) {
            releaseOutputBufferInternal(outputBuffer)
        }
    }

    private fun releaseOutputBufferInternal(outputBuffer: O) {
        outputBuffer.clear()
        availableOutputBuffers[availableOutputBufferCount++] = outputBuffer
    }

    /**
     * Wakes the decode thread after shared state changed. The waiters re-check
     * their conditions themselves. An unconditional wake is needed because the
     * decode thread can also wait for a free output buffer while draining end
     * of stream, when the input queue is empty.
     */
    private fun maybeNotifyDecodeLoop() {
        lock.notifyAll()
    }

    private fun maybeThrowException() {
        exception?.let { throw it }
    }
}
