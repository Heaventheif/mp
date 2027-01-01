package dev.nextplayer.ffmpeg

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.File

/**
 * Subtitle parser factory for Media3.
 *
 * ASS and SSA are rendered with libass into bitmap cues. Every other format
 * that Media3 supports (SubRip, WebVTT, TTML, TX3G, PGS, VobSub and DVB) is
 * delegated to [DefaultSubtitleParserFactory], so ordinary text and bitmap
 * subtitles keep the stock Media3 behavior. If the native library is not
 * available, ASS/SSA also falls back to Media3's text parser.
 *
 * Family names are matched from fonts added in memory. The default font list
 * contains Android's system fonts so missing ASS fonts fall back to Roboto or
 * Noto. Embedded fonts in the script's `[Fonts]` section are handled by libass.
 */
@UnstableApi
class FfmpegSubtitleParserFactory @JvmOverloads constructor(
    private val fontPaths: List<String>? = null,
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory {

    private fun usesLibass(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.TEXT_SSA && FfmpegAss.isAvailable()

    override fun supportsFormat(format: Format): Boolean = usesLibass(format) || delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int =
        if (usesLibass(format)) Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE else delegate.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser =
        if (usesLibass(format)) {
            // The font scan reads the filesystem. Do it when a parser is
            // created on the loading thread, not when the factory is built
            // on the main thread.
            AssSubtitleParser(format, fontPaths ?: FfmpegFonts.systemFontFiles())
        } else {
            delegate.create(format)
        }
}

/** Finds the system font files that libass can use as fallback fonts. */
internal object FfmpegFonts {
    private const val MAX_FONT_BYTES = 64L * 1024 * 1024

    @Volatile private var cached: List<String>? = null

    fun systemFontFiles(): List<String> {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: scan().also { cached = it }
        }
    }

    private fun scan(): List<String> {
        val candidates = ArrayList<File>()
        for (directory in SYSTEM_FONT_DIRECTORIES) {
            val files = File(directory).listFiles() ?: continue
            for (file in files) {
                if (!file.isFile) continue
                val name = file.name.lowercase()
                if (name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc")) {
                    candidates.add(file)
                }
            }
        }
        val ordered = candidates.distinctBy { it.absolutePath }.sortedWith(
            compareBy<File>({ fontPriority(it.name) }, { it.length() }, { it.name }),
        )
        val selected = ArrayList<String>()
        var total = 0L
        for (file in ordered) {
            val size = file.length()
            if (size <= 0 || total + size > MAX_FONT_BYTES) continue
            selected.add(file.absolutePath)
            total += size
        }
        return selected
    }

    private fun fontPriority(name: String): Int = when {
        name.startsWith("Roboto-", ignoreCase = true) -> 0
        name.startsWith("Roboto", ignoreCase = true) -> 1
        name.startsWith("NotoSans", ignoreCase = true) -> 2
        name.startsWith("NotoSerif", ignoreCase = true) -> 3
        name.startsWith("DroidSansFallback", ignoreCase = true) -> 4
        name.startsWith("Noto", ignoreCase = true) -> 5
        else -> 6
    }

    private val SYSTEM_FONT_DIRECTORIES = listOf("/system/fonts", "/product/fonts", "/system_ext/fonts")
}
