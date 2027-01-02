package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.common.text.CueGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives the ASS renderer with a script sample stream. The native library is
 * not loaded here, so no script is parsed; the test is about reading the
 * stream to its end, which is what lets the player reach STATE_ENDED.
 */
@UnstableApi
class FfmpegAssRendererTest {

    @Test
    fun rendererEndsAfterReadingTheScriptStreamToItsEnd() {
        val stream = ScriptStream(assFormat(), "[Script Info]\n".toByteArray())
        val renderer = FfmpegAssRenderer(CollectingOutput(), /* outputLooper= */ null)
        renderer.enable(RendererConfiguration.DEFAULT, arrayOf(assFormat()), stream, /* positionUs= */ 0L,
            /* joining= */ false, /* mayRenderStartOfStream= */ true, /* startPositionUs= */ 0L,
            /* offsetUs= */ 0L, MediaSource.MediaPeriodId(Any()))

        assertFalse("The stream has not been read yet", renderer.isEnded)
        renderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L)

        assertEquals("Format, sample and end of stream are read in one render call", 3, stream.reads)
        assertTrue("The renderer must report that it ended once its stream ended", renderer.isEnded)
        assertTrue(renderer.isReady)
    }

    @Test
    fun seekRestartsTheStreamAndTheRendererEndsAgain() {
        val stream = ScriptStream(assFormat(), "[Script Info]\n".toByteArray())
        val renderer = FfmpegAssRenderer(CollectingOutput(), /* outputLooper= */ null)
        renderer.enable(RendererConfiguration.DEFAULT, arrayOf(assFormat()), stream, /* positionUs= */ 0L,
            /* joining= */ false, /* mayRenderStartOfStream= */ true, /* startPositionUs= */ 0L,
            /* offsetUs= */ 0L, MediaSource.MediaPeriodId(Any()))
        renderer.render(0L, 0L)
        assertTrue(renderer.isEnded)

        stream.restart()
        renderer.resetPosition(/* positionUs= */ 5_000_000L, /* joining= */ false)
        assertFalse("After a seek the restarted stream has not been read yet", renderer.isEnded)
        renderer.render(5_000_000L, 0L)
        assertTrue(renderer.isEnded)
        assertEquals(6, stream.reads)
    }

    private fun assFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.TEXT_SSA)
        .setLanguage("en")
        .build()

    private class ScriptStream(private val format: Format, private val sample: ByteArray) : SampleStream {
        private var stage = 0
        var reads = 0

        fun restart() {
            stage = 0
        }

        override fun isReady(): Boolean = true

        override fun maybeThrowError() = Unit

        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            reads++
            return when (stage) {
                0 -> {
                    formatHolder.format = format
                    stage = 1
                    C.RESULT_FORMAT_READ
                }
                1 -> {
                    buffer.clear()
                    buffer.timeUs = 0L
                    buffer.addFlag(C.BUFFER_FLAG_KEY_FRAME)
                    buffer.ensureSpaceForWrite(sample.size)
                    buffer.data!!.put(sample)
                    buffer.flip()
                    stage = 2
                    C.RESULT_BUFFER_READ
                }
                else -> {
                    buffer.clear()
                    buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                    C.RESULT_BUFFER_READ
                }
            }
        }

        override fun skipData(positionUs: Long): Int = 0
    }

    private class CollectingOutput : TextOutput {
        val groups = ArrayList<CueGroup>()
        override fun onCues(cueGroup: CueGroup) {
            groups.add(cueGroup)
        }
    }
}
