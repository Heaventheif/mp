package io.ffmedia3.extractor

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegSubtitleParserTest {

    private fun text(name: String): Cue = Cue.Builder().setText(name).build()

    private fun times(groups: List<CuesWithTiming>): List<Long> = groups.map { it.startTimeUs }

    private fun names(group: CuesWithTiming): List<String> = group.cues.map { it.text.toString() }

    @Test
    fun `pictures that start together form one group lasting until the last ends`() {
        val groups = assemble(listOf(TimedCue(1_000_000L, 3_000_000L, text("a")), TimedCue(1_000_000L, 2_000_000L, text("b"))))
        assertEquals(listOf(1_000_000L), times(groups))
        assertEquals(listOf("a", "b"), names(groups[0]))
        assertEquals(2_000_000L, groups[0].durationUs)
    }

    @Test
    fun `each picture is shown from its start for as long as the stream says`() {
        val groups =
            assemble(
                listOf(
                    TimedCue(0L, 1_000_000L, text("first")),
                    TimedCue(2_000_000L, 5_000_000L, text("second")),
                ),
            )
        assertEquals(listOf(0L, 2_000_000L), times(groups))
        assertEquals(listOf(1_000_000L, 3_000_000L), groups.map { it.durationUs })
        assertEquals(listOf("first", "second"), groups.map { names(it).single() })
    }

    @Test
    fun `a picture the stream never ends has no duration`() {
        val groups = assemble(listOf(TimedCue(0L, -1L, text("first")), TimedCue(4_000_000L, -1L, text("second"))))
        assertEquals(listOf(0L, 4_000_000L), times(groups))
        assertEquals(C.TIME_UNSET, groups[0].durationUs)
        assertEquals(C.TIME_UNSET, groups[1].durationUs)
    }

    @Test
    fun `pictures out of order are grouped in time order`() {
        val groups = assemble(listOf(TimedCue(9_000_000L, -1L, text("late")), TimedCue(1_000_000L, -1L, text("early"))))
        assertEquals(listOf("early"), names(groups[0]))
        assertEquals(listOf("late"), names(groups[1]))
    }

    @Test
    fun `nothing decoded is nothing output`() {
        assertTrue(assemble(emptyList()).isEmpty())
    }

    private fun group(startUs: Long): CuesWithTiming = CuesWithTiming(emptyList(), startUs, C.TIME_UNSET)

    @Test
    fun `all cues come in time order`() {
        val groups = listOf(group(0L), group(5L), group(9L))
        assertEquals(times(groups), times(inOutputOrder(groups, SubtitleParser.OutputOptions.allCues())))
    }

    @Test
    fun `after a seek the cues from the target time come first`() {
        val groups = listOf(group(0L), group(4L), group(8L))
        assertEquals(
            listOf(8L, 0L, 4L),
            times(inOutputOrder(groups, SubtitleParser.OutputOptions.onlyCuesAfter(5L))),
        )
    }

    @Test
    fun `a picture is placed by fractions of the frame`() {
        val place = bitmapGeometry(/* x= */ 180, /* y= */ 144, /* width= */ 360, /* height= */ 72, /* canvasWidth= */ 720, /* canvasHeight= */ 576)
        assertEquals(0.25f, place.position, 1e-6f)
        assertEquals(0.25f, place.line, 1e-6f)
        assertEquals(0.5f, place.size, 1e-6f)
        assertEquals(0.125f, place.bitmapHeight, 1e-6f)
    }

    @Test
    fun `a frame of unknown size is a PAL DVD frame`() {
        val place = bitmapGeometry(/* x= */ 0, /* y= */ 0, /* width= */ 720, /* height= */ 576, /* canvasWidth= */ 0, /* canvasHeight= */ -1)
        assertEquals(1f, place.size, 1e-6f)
        assertEquals(1f, place.bitmapHeight, 1e-6f)
    }

    @Test
    fun `XSUB is FFmpeg's and VobSub is Media3's while it has a palette`() {
        assertEquals("xsub", FfmpegSubtitleParserFactory.decoderNameFor(MIME_TEXT_XSUB, hasInitializationData = false, decodeVobsubWithFfmpeg = false))
        assertNull(FfmpegSubtitleParserFactory.decoderNameFor(MimeTypes.APPLICATION_VOBSUB, hasInitializationData = true, decodeVobsubWithFfmpeg = false))
        assertNull(FfmpegSubtitleParserFactory.decoderNameFor(MimeTypes.APPLICATION_PGS, hasInitializationData = true, decodeVobsubWithFfmpeg = false))
        assertNull(FfmpegSubtitleParserFactory.decoderNameFor(null, hasInitializationData = true, decodeVobsubWithFfmpeg = true))
    }

    @Test
    fun `VobSub without a palette is FFmpeg's, and always when asked for`() {
        assertEquals("dvdsub", FfmpegSubtitleParserFactory.decoderNameFor(MimeTypes.APPLICATION_VOBSUB, false, false))
        assertEquals("dvdsub", FfmpegSubtitleParserFactory.decoderNameFor(MimeTypes.APPLICATION_VOBSUB, true, true))
    }

    @Test
    fun `without the native library every format is the delegate's`() {
        val factory = FfmpegSubtitleParserFactory()
        val xsub = Format.Builder().setSampleMimeType(MIME_TEXT_XSUB).build()
        val vobsub = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_VOBSUB).build()
        // No native library loads in this test; Media3's own parsers stay in charge.
        assertTrue(factory.supportsFormat(vobsub))
        assertEquals(Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE, factory.getCueReplacementBehavior(vobsub))
    }
}
