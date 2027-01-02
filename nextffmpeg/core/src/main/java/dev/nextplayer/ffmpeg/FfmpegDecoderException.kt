package dev.nextplayer.ffmpeg

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException

/** A fatal FFmpeg audio or video decoding error. */
@UnstableApi
class FfmpegDecoderException : DecoderException {
    constructor(message: String) : super(message)
    constructor(message: String, cause: Throwable?) : super(message, cause)
}
