package io.ffmedia3.decoder

import androidx.media3.common.util.UnstableApi

/**
 * The names FFmpeg decoders have in Media3's codec selection, in renderer logs and in
 * `Decoder.getName()`: `ffmedia3.ffmpeg.<decoder>`, with the decoder's FFmpeg name
 * (`ffmedia3.ffmpeg.flac`). Media3's own software decoders are named `c2.android.*`, so the
 * prefix tells the two apart wherever Media3 reports a codec.
 */
@UnstableApi
object FfmpegDecoderNames {
    const val PREFIX = "ffmedia3.ffmpeg."

    /** The codec name of the FFmpeg decoder [decoderName]. */
    @JvmStatic
    fun of(decoderName: String): String = PREFIX + decoderName

    /** The FFmpeg decoder a name built by [of] stands for; any other name is returned unchanged. */
    @JvmStatic
    fun decoderNameOf(codecName: String): String = codecName.removePrefix(PREFIX)
}
