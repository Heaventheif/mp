package io.ffmedia3.extractor

import android.net.Uri
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import io.ffmedia3.extractor.internal.ExtractorNative

/**
 * Media3's [DefaultExtractorsFactory] followed by an [FfmpegExtractor] fallback.
 *
 * Media3's extractors get first refusal on every input, so MP4, Matroska, MPEG-TS, FLV, Ogg, AVI
 * and the rest keep using Media3's optimised extractors (and its subtitle parsers for PGS, VobSub,
 * DVB and text), while FFmpeg only takes over for containers Media3 cannot sniff.
 *
 * Subtitles Media3 cannot parse itself are parsed by FFmpeg while the file is read (see
 * [FfmpegSubtitleParserFactory]): the bitmap subtitles of DivX files (XSUB), and VobSub whose
 * track carries no palette. This needs the native library; without it Media3's parsers alone are
 * used.
 */
@UnstableApi
class FfmpegExtractorsFactory @JvmOverloads constructor(
    private val delegate: DefaultExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory {

    // Lazy: constructing the factory loads no native library (an app may build its player setup
    // on the main thread). The load happens on Media3's loading thread, at the first extractor;
    // it is synchronised, and a failure is remembered (FfmpegExtractors.native then answers
    // null and playback goes on with Media3's own extractors).
    private val native: ExtractorNative? by lazy { FfmpegExtractors.native() }
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var renderSsaAtDisplayTime: Boolean = false
    private var decodeVobsubWithFfmpeg: Boolean = false
    private var attachmentConsumer: AttachmentConsumer? = null

    init {
        applySubtitleParserFactory()
    }

    /**
     * Receives the files attached to containers read by the FFmpeg extractor (fonts embedded in
     * Matroska files, for instance). Attachments are delivered while the extractor reads, so a
     * consumer should be prepared for calls from the loading thread. Containers handled by
     * Media3's own extractors (Matroska among them) do not pass through here; read their fonts
     * with `MediaInfoReader.readEmbeddedFonts` instead.
     */
    fun setAttachmentConsumer(consumer: AttachmentConsumer?): FfmpegExtractorsFactory = apply { attachmentConsumer = consumer }

    /**
     * When enabled, ASS/SSA subtitles are not parsed during extraction and are instead handed to
     * the text renderer as raw samples. Use this together with a renderer that decodes SSA while
     * rendering, such as `LibassTextRendererFactory` from the `ffmedia3-ass` module. Disabled by
     * default, which leaves ASS/SSA to Media3's built-in parser.
     */
    fun setRenderSsaAtDisplayTime(enabled: Boolean): FfmpegExtractorsFactory = apply {
        renderSsaAtDisplayTime = enabled
        applySubtitleParserFactory()
    }

    /**
     * Decodes VobSub subtitles with FFmpeg even when their track carries the palette of an index
     * file, which Media3's own VobSub parser needs (and otherwise uses). VobSub tracks without a
     * palette are always FFmpeg's, as nothing else can show them. Disabled by default.
     */
    fun setDecodeVobsubWithFfmpeg(enabled: Boolean): FfmpegExtractorsFactory = apply {
        decodeVobsubWithFfmpeg = enabled
        applySubtitleParserFactory()
    }

    /** See [DefaultExtractorsFactory.setSubtitleParserFactory]. SSA and FFmpeg-decoded subtitles are routed as described above. */
    override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): FfmpegExtractorsFactory = apply {
        subtitleParserFactory = factory
        applySubtitleParserFactory()
    }

    private fun applySubtitleParserFactory() {
        // SSA is the renderer's when it decodes while displaying; the rest goes to FFmpeg first and
        // then to the parser factory of the player.
        delegate.setSubtitleParserFactory(
            FfmpegSubtitleParserFactory(
                if (renderSsaAtDisplayTime) SsaExcludingSubtitleParserFactory(subtitleParserFactory) else subtitleParserFactory,
                decodeVobsubWithFfmpeg,
            ),
        )
    }

    private fun ffmpegExtractor(native: ExtractorNative): Extractor =
        // A Media3 text renderer parses raw samples with Media3's parsers only, so the subtitles
        // FFmpeg decodes are turned into cues while they are read. Every other subtitle stays a
        // raw sample for the renderer, as before.
        FfmpegExtractor(native, attachmentConsumer, FfmpegSubtitleParserFactory(NoSubtitleParserFactory, decodeVobsubWithFfmpeg))

    override fun createExtractors(): Array<Extractor> {
        val media3Extractors = delegate.createExtractors()
        val ffmpegNative = native ?: return media3Extractors
        return media3Extractors + ffmpegExtractor(ffmpegNative)
    }

    override fun createExtractors(uri: Uri, responseHeaders: MutableMap<String, MutableList<String>>): Array<Extractor> {
        val media3Extractors = delegate.createExtractors(uri, responseHeaders)
        val ffmpegNative = native ?: return media3Extractors
        return media3Extractors + ffmpegExtractor(ffmpegNative)
    }

}

/** A [SubtitleParser.Factory] that parses nothing: every format stays a raw sample. */
private object NoSubtitleParserFactory : SubtitleParser.Factory {
    override fun supportsFormat(format: Format): Boolean = false

    override fun getCueReplacementBehavior(format: Format): Int = Format.CUE_REPLACEMENT_BEHAVIOR_MERGE

    override fun create(format: Format): SubtitleParser = throw IllegalStateException("No parser for ${format.sampleMimeType}")
}

/**
 * A [SubtitleParser.Factory] that behaves like [delegate] except that it does not claim ASS/SSA,
 * so those streams are passed through as raw samples for display-time rendering.
 */
@UnstableApi
class SsaExcludingSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory {

    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType != MimeTypes.TEXT_SSA && delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int = delegate.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser = delegate.create(format)
}
