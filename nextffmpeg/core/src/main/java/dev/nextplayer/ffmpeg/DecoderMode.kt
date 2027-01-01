package dev.nextplayer.ffmpeg

/** Selects which decoder category is eligible for a video or audio track. */
enum class DecoderMode {
    /** Prefers hardware MediaCodec, then software MediaCodec, then bundled FFmpeg. */
    AUTO,

    /** Uses only MediaCodec decoders that Media3 identifies as hardware accelerated. */
    HARDWARE,

    /** Uses Android MediaCodec decoders, including software implementations. */
    SYSTEM,

    /** Uses only MediaCodec decoders that Media3 identifies as software-only. */
    SOFTWARE,

    /** Uses only the FFmpeg renderer from this library. */
    FFMPEG,
}
