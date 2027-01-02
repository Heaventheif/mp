package io.ffmedia3.video

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import io.ffmedia3.decoder.DecoderModes

/**
 * Asks [delegate] about decoders, with video formats following [DecoderModes.platformVideoMayClaim]:
 * in [DecoderMode.PREFER_FFMPEG] the platform video renderers are told that no decoder exists
 * for a format FFmpeg can decode, so the FFmpeg renderer gets it. [ffmpegDecodes] says whether
 * FFmpeg decodes a video MIME type (the video module answers with its native library).
 */
@OptIn(UnstableApi::class)
class DecoderModeMediaCodecSelector(
    private val delegate: MediaCodecSelector,
    private val modes: DecoderModes,
    private val ffmpegDecodes: (mimeType: String?) -> Boolean,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): MutableList<MediaCodecInfo> {
        if (MimeTypes.isVideo(mimeType) && !modes.platformVideoMayClaim(mimeType, if (ffmpegDecodes(mimeType)) "ffmpeg" else null)) {
            return mutableListOf()
        }
        return delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
    }
}
