package app.player.media.subtitle

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import app.player.core.model.CharsetDetector
import app.player.core.model.SubtitleEncoding
import java.util.concurrent.CopyOnWriteArrayList

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OffsetSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory,

    private val charsetDetector: CharsetDetector? = null
) : SubtitleParser.Factory {

    private val parserStores = CopyOnWriteArrayList<EmbeddedCueStore>()

    val cueStore: EmbeddedCueStore
        get() = MergedCueStore(parserStores.toList())

    val hasTextParsers: Boolean get() = !parserStores.isEmpty()

    fun resetCueStore() {
        parserStores.clear()
    }

    override fun supportsFormat(format: Format): Boolean = delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int =
        delegate.getCueReplacementBehavior(format)

    /** Text parsers whose cues the merged store currently consults (test seam). */
    internal val textParserCount: Int get() = parserStores.size

    override fun create(format: Format): SubtitleParser {
        val store = EmbeddedCueStore()
        if (!isBitmapFormat(format)) {
            // Only one text renderer is active per item; a re-created parser
            // replaces the previous store instead of accumulating cues.
            parserStores.clear()
            parserStores.add(store)
        }
        return OffsetParser(delegate.create(format), isTextFormat(format), store)
    }

    private fun isBitmapFormat(f: Format): Boolean = isBitmapMime(f.sampleMimeType)

    private fun isTextFormat(f: Format): Boolean = when (f.sampleMimeType) {
        MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_VTT,
        MimeTypes.TEXT_SSA, MimeTypes.APPLICATION_TTML -> true
        else -> false
    }

    companion object {
        fun isBitmapMime(mime: String?): Boolean = when (mime) {
            MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_DVBSUBS,
            MimeTypes.APPLICATION_VOBSUB -> true
            else -> false
        }
    }

    inner class OffsetParser(
        private val inner: SubtitleParser,
        private val convertText: Boolean,
        private val store: EmbeddedCueStore
    ) : SubtitleParser {

        override fun getCueReplacementBehavior(): Int = inner.cueReplacementBehavior

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            outputOptions: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>
        ) {

            val converted = if (convertText) SubtitleEncoding.convertEncoding(data, offset, length, charsetDetector)
            else data.copyOfRange(offset, offset + length)

            inner.parse(converted, 0, converted.size, outputOptions, Consumer { cwt ->
                store.record(cwt)
                output.accept(cwt)
            })
        }

        override fun reset() {
            inner.reset()
            store.clear()
        }
    }

    private class MergedCueStore(
        private val stores: List<EmbeddedCueStore>
    ) : EmbeddedCueStore() {
        override val hasTextCues: Boolean get() = stores.any { it.hasTextCues }
        override fun covers(positionUs: Long): Boolean =
            stores.any { it.hasTextCues && it.covers(positionUs) }
        override fun clear() {
            stores.forEach { it.clear() }
        }
    }

}
