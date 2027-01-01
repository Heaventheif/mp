package app.player.media.subtitle

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.SubtitleParser.OutputOptions
import androidx.media3.extractor.text.CuesWithTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each re-created text parser replaces the previous cue store. */
class OffsetSubtitleParserFactoryTest {

    private val noop = object : SubtitleParser {
        override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_MERGE
        override fun parse(
            data: ByteArray, offset: Int, length: Int,
            outputOptions: OutputOptions, output: Consumer<CuesWithTiming>
        ) = Unit
        override fun reset() = Unit
    }

    private val delegate = object : SubtitleParser.Factory {
        override fun supportsFormat(format: Format): Boolean = true
        override fun getCueReplacementBehavior(format: Format): Int = Format.CUE_REPLACEMENT_BEHAVIOR_MERGE
        override fun create(format: Format): SubtitleParser = noop
    }

    private fun format(mime: String): Format = Format.Builder().setSampleMimeType(mime).build()

    @Test
    fun `re-created text parsers keep one store`() {
        val factory = OffsetSubtitleParserFactory(delegate)
        repeat(5) { factory.create(format(MimeTypes.APPLICATION_SUBRIP)) }
        assertEquals(1, factory.textParserCount)
        assertTrue(factory.hasTextParsers)
        factory.resetCueStore()
        assertEquals(0, factory.textParserCount)
    }

    @Test
    fun `bitmap parsers never join the text store`() {
        val factory = OffsetSubtitleParserFactory(delegate)
        factory.create(format(MimeTypes.APPLICATION_PGS))
        assertEquals(0, factory.textParserCount)
        assertFalse(factory.hasTextParsers)
    }
}
