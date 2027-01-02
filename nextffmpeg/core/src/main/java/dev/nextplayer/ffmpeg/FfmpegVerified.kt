package dev.nextplayer.ffmpeg

import androidx.media3.common.util.UnstableApi

/**
 * Access to the formal-verified bitstream parsers.
 *
 * The parsers are written in Lean 4 and proven memory-safe with Lean's theorem
 * prover. Lean generates the C code, which is linked into `libnextffmpeg.so`
 * and called through JNI. Each parser returns `null` for invalid or truncated
 * input. Every successful result has field values inside the H.264 / ADTS
 * specification ranges.
 *
 * These functions are not used by playback. They are for apps that need to
 * inspect H.264 or AAC headers, for example media probes or validation tools.
 */
@UnstableApi
object FfmpegVerified {
    /** H.264 NAL unit header. `forbiddenZeroBit` is always false here. */
    data class H264NalHeader(
        val nalRefIdc: Int,
        val nalUnitType: Int,
    )

    /** Fixed SPS header fields from an H.264 sequence parameter set (RBSP). */
    data class H264SpsHeader(
        val profileIdc: Int,
        val constraintFlags: Int,
        val levelIdc: Int,
        val spsId: Long,
        val bitsConsumed: Int,
    )

    /** Fixed header fields of an AAC ADTS frame. */
    data class AacAdtsHeader(
        val mpegVersion: Int,
        val protectionAbsent: Boolean,
        val profile: Int,
        val samplingFrequencyIndex: Int,
        val channelConfiguration: Int,
        val frameLength: Int,
        val headerSize: Int,
        val numRawDataBlocks: Int,
    )

    /** Parses the first byte of an H.264 NAL unit. */
    @JvmStatic
    fun parseH264NalHeader(data: ByteArray): H264NalHeader? =
        unpackH264NalHeader(nativeCall { FfmpegNative.nativeH264ParseNalHeader(data) } ?: 0L)

    /** Parses the leading fields of an H.264 SPS RBSP (without NAL header). */
    @JvmStatic
    fun parseH264SpsHeader(data: ByteArray): H264SpsHeader? =
        unpackH264SpsHeader(nativeCall { FfmpegNative.nativeH264ParseSpsHeader(data) } ?: 0L)

    /** Parses an AAC ADTS header. The declared frame must fit in [data]. */
    @JvmStatic
    fun parseAacAdtsHeader(data: ByteArray): AacAdtsHeader? =
        unpackAacAdtsHeader(nativeCall { FfmpegNative.nativeAacParseAdtsHeader(data) } ?: 0L)

    /** Removes H.264 emulation-prevention bytes (`0x03` after two zero bytes). */
    @JvmStatic
    fun unescapeH264Rbsp(data: ByteArray): ByteArray? =
        nativeCall { FfmpegNative.nativeH264UnescapeRbsp(data) }

    /**
     * Returns null when the native library is missing or was built without
     * the verified parsers, instead of throwing UnsatisfiedLinkError.
     */
    private inline fun <T> nativeCall(block: () -> T): T? {
        if (!FfmpegLibrary.isAvailable()) return null
        return try {
            block()
        } catch (e: UnsatisfiedLinkError) {
            null
        }
    }

    // Unpacking helpers use only the packed 64-bit field layout documented in
    // verification/lean/NextFfmpegVerified/Export.lean. They are unit-tested on
    // the JVM without loading the native library.

    internal fun unpackH264NalHeader(packed: Long): H264NalHeader? {
        if (packed == 0L) return null
        return H264NalHeader(
            nalRefIdc = ((packed ushr 6) and 0x3L).toInt(),
            nalUnitType = ((packed ushr 1) and 0x1FL).toInt(),
        )
    }

    internal fun unpackH264SpsHeader(packed: Long): H264SpsHeader? {
        if (packed == 0L) return null
        return H264SpsHeader(
            profileIdc = ((packed ushr 1) and 0xFFL).toInt(),
            constraintFlags = ((packed ushr 9) and 0xFFL).toInt(),
            levelIdc = ((packed ushr 17) and 0xFFL).toInt(),
            spsId = (packed ushr 25) and 0xFFFFFFFFL,
            bitsConsumed = ((packed ushr 57) and 0x7FL).toInt(),
        )
    }

    internal fun unpackAacAdtsHeader(packed: Long): AacAdtsHeader? {
        if (packed == 0L) return null
        return AacAdtsHeader(
            mpegVersion = ((packed ushr 24) and 0x1L).toInt(),
            protectionAbsent = ((packed ushr 23) and 0x1L) != 0L,
            profile = ((packed ushr 21) and 0x3L).toInt(),
            samplingFrequencyIndex = ((packed ushr 14) and 0xFL).toInt(),
            channelConfiguration = ((packed ushr 18) and 0x7L).toInt(),
            frameLength = ((packed ushr 1) and 0x1FFFL).toInt(),
            headerSize = ((packed ushr 27) and 0x7FL).toInt(),
            numRawDataBlocks = ((packed ushr 25) and 0x3L).toInt(),
        )
    }
}
