package io.ffmedia3.decoder

/**
 * Controls when FFmpeg decoders are used relative to the platform's hardware/software MediaCodec
 * decoders.
 */
enum class DecoderMode {
    /**
     * Use the platform's decoders when they can handle the format, and fall back to FFmpeg when
     * they cannot (or fail to initialise). This is the recommended mode: it keeps hardware
     * acceleration and battery efficiency for common formats such as H.264/AAC, while FFmpeg
     * covers the formats a given device lacks.
     */
    AUTO,

    /**
     * Use FFmpeg for every format it supports, even when a platform decoder exists. Useful for
     * consistency across devices or to work around broken device decoders, at the cost of higher
     * CPU usage (software video decoding).
     */
    PREFER_FFMPEG,

    /** Never use FFmpeg decoders. The library then only contributes its extractor and metadata. */
    OFF,
}
