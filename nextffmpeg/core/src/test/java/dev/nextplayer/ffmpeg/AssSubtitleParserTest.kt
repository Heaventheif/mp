package dev.nextplayer.ffmpeg

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parser's script size limit, which it shares with the sidecar extractor. */
@UnstableApi
class AssSubtitleParserTest {

    @Test
    fun scriptOverTheLimitIsIgnoredWithoutOutput() {
        val parser = AssSubtitleParser(assFormat(), emptyList())
        val outputs = ArrayList<CuesWithTiming>()
        val size = 16 * 1024 * 1024 + 1
        val oversized = ByteArray(size)
        "[Script Info]\n".toByteArray().copyInto(oversized)

        parser.parse(
            oversized,
            /* offset= */ 0,
            size,
            SubtitleParser.OutputOptions.allCues(),
        ) { cues -> outputs.add(cues) }

        assertTrue("An oversized script must not produce cues", outputs.isEmpty())
    }

    private fun assFormat(): Format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build()
}
