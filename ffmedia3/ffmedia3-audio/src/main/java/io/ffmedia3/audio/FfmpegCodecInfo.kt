package io.ffmedia3.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import io.ffmedia3.decoder.FfmpegDecoderNames

/**
 * The synthetic [MediaCodecInfo] instances that represent FFmpeg decoders inside Media3's codec
 * selection, so that an FFmpeg decoder is one more candidate next to the platform's. Their names
 * are `ffmedia3.ffmpeg.<decoder>` (see [FfmpegDecoderNames]).
 */
@UnstableApi
internal object FfmpegCodecInfo {
    fun codecName(decoderName: String): String = FfmpegDecoderNames.of(decoderName)

    fun decoderName(codecName: String): String = FfmpegDecoderNames.decoderNameOf(codecName)

    fun isFfmpegCodec(codecInfo: MediaCodecInfo): Boolean = codecInfo.name.startsWith(FfmpegDecoderNames.PREFIX)

    @OptIn(UnstableApi::class)
    fun create(mimeType: String, decoderName: String): MediaCodecInfo = MediaCodecInfo.newInstance(
        codecName(decoderName),
        mimeType,
        mimeType,
        /* capabilities= */ null,
        /* hardwareAccelerated= */ false,
        /* softwareOnly= */ true,
        /* vendor= */ false,
        /* forceDisableAdaptive= */ true,
        /* forceSecure= */ false,
    )
}
