package io.ffmedia3.common

import androidx.media3.common.util.UnstableApi

/** A text renderer factory that renders subtitles with fonts embedded in media files. */
@UnstableApi
interface EmbeddedFontConsumer {
    /**
     * Registers a font (the extractor hands the fonts of a container over while reading it, see
     * `io.ffmedia3.extractor.FfmpegExtractorsFactory.setAttachmentConsumer`) and returns false
     * when it was rejected.
     */
    fun addEmbeddedFont(name: String?, data: ByteArray): Boolean
}
