package io.ffmedia3.video

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import java.util.Locale

/**
 * Derives an RFC 6381 codec string from a format's codec-specific data when the container did not
 * carry one.
 *
 * Media3's platform-decoder support check ([MediaCodecInfo.isFormatSupported]) *assumes* a decoder
 * supports a format when the profile cannot be determined — which is the case for any format whose
 * `codecs` string is null. Matroska is the notable container that omits the string for some codecs
 * (VP9, older H.264 muxers), so [io.ffmedia3.decoder.DecoderMode.AUTO] used to hand 10-bit VP9 profile-2
 * streams to hardware decoders that cannot decode them. The strings built here are exactly what the
 * container would have carried, so the platform check behaves as it already does for MP4 and
 * MPEG-TS. Parsing is deliberately strict: anything unexpected returns `null` and leaves the
 * previous behaviour in place.
 */
@UnstableApi
internal object DerivedCodecs {

    /** Returns [format]'s codecs string, derived from its initialization data when missing. */
    fun codecsOf(format: Format): String? {
        format.codecs?.let { return it }
        val data = format.initializationData.firstOrNull { it.isNotEmpty() } ?: return null
        return when (format.sampleMimeType) {
            MimeTypes.VIDEO_H265 -> hevc(data)
            MimeTypes.VIDEO_H264 -> avc(data)
            MimeTypes.VIDEO_VP9 -> vp9(data)
            MimeTypes.VIDEO_AV1 -> av1(data)
            else -> null
        }
    }

    /**
     * HEVCDecoderConfigurationRecord (hvcC), ISO/IEC 14496-15. The general profile, compatibility
     * flags, tier and level sit in the first 13 bytes:
     *
     * `01 <space|tier|idc> <compat flags ×4> <constraint flags ×6> <level_idc>`.
     */
    private fun hevc(data: ByteArray): String? {
        if (data.size < 13 || data[0] != 1.toByte()) return null
        val profileSpace = (data[1].toInt() shr 6) and 0x3
        if (profileSpace != 0) return null  // cannot be written as "hvc1.<digits>"
        val tierFlag = (data[1].toInt() shr 5) and 0x1
        val profileIdc = data[1].toInt() and 0x1F
        if (profileIdc == 0) return null
        val compatFlags = ((data[2].toLong() and 0xff) shl 24) or
            ((data[3].toLong() and 0xff) shl 16) or
            ((data[4].toLong() and 0xff) shl 8) or
            (data[5].toLong() and 0xff)
        val levelIdc = data[12].toInt() and 0xff
        val tier = if (tierFlag == 1) 'H' else 'L'
        return "hvc1.$profileIdc.${java.lang.Long.toHexString(compatFlags)}.$tier$levelIdc.B0"
    }

    /** AVCDecoderConfigurationRecord (avcC): profile, constraint flags and level are bytes 1..3. */
    private fun avc(data: ByteArray): String? {
        if (data.size < 4 || data[0] != 1.toByte()) return null
        val profileIdc = data[1].toInt() and 0xff
        val constraintFlags = data[2].toInt() and 0xff
        val levelIdc = data[3].toInt() and 0xff
        return "avc1.%02x%02x%02x".format(java.util.Locale.US, profileIdc, constraintFlags, levelIdc)
    }

    /**
     * VP9 has no decoder configuration record that Media3 hands out, so the three values the codec
     * string needs are read from the two layouts that carry them:
     *
     *  - WebM / Matroska `CodecPrivate`: little-endian tag/length/value fields
     *    `01 01 profile | 02 01 level | 03 01 bitDepth | ...` (WebM codec mapping);
     *  - the body of a `VPCodecConfigurationBox` (vpcC), `version(1) flags(3) profile level
     *    bitDepth:4 chromaSubsampling:3 fullRange:1 ...` (VP codec ISOBMFF binding), which some
     *    muxers hand out still wrapped in its 8-byte box header.
     *
     * Both layouts start with `0x01`; they are told apart by the second byte, which is the length
     * of the first value in WebM and the first of three zero flag bytes in vpcC.
     *
     * The string is `vp09.PP.LL.DD` with two digits each.
     */
    private fun vp9(box: ByteArray): String? {
        val data = if (hasBoxHeader(box, 'v', 'p', 'c', 'C')) box.copyOfRange(8, box.size) else box
        if (data.size < 2) return null
        val profile: Int
        val level: Int
        val bitDepth: Int
        if (data[0] == 1.toByte() && data[1] == 1.toByte()) {
            // WebM tag/length/value list; only the one-byte values the string needs are read,
            // fields of any other length are skipped.
            var p = -1
            var l = -1
            var d = -1
            var position = 0
            while (position + 1 < data.size) {
                val tag = data[position].toInt() and 0xff
                val length = data[position + 1].toInt() and 0xff
                if (position + 2 + length > data.size) return null  // truncated value
                if (length == 1) {
                    val value = data[position + 2].toInt() and 0xff
                    when (tag) {
                        1 -> p = value
                        2 -> l = value
                        3 -> d = value
                        else -> Unit
                    }
                }
                position += 2 + length
            }
            if (p < 0 || l < 0 || d < 0) return null
            profile = p
            level = l
            bitDepth = d
        } else {
            if (data[0] != 1.toByte() || data.size < 7) return null  // vpcC version 1
            profile = data[4].toInt() and 0xff
            level = data[5].toInt() and 0xff
            bitDepth = (data[6].toInt() shr 4) and 0xf
        }
        if (profile > 3 || bitDepth !in 8..12) return null
        return "vp09.${LEVEL_DIGITS[profile]}.${LEVEL_DIGITS[level]}.${LEVEL_DIGITS[bitDepth]}"
    }

    /** Whether [box] starts with an 8-byte box header of the given type (size + four characters). */
    private fun hasBoxHeader(box: ByteArray, a: Char, b: Char, c: Char, d: Char): Boolean =
        box.size >= 8 && box[4] == a.code.toByte() && box[5] == b.code.toByte() && box[6] == c.code.toByte() &&
            box[7] == d.code.toByte()

    /**
     * AV1CodecConfigurationRecord (av1C, AV1 ISO media file binding, section 2.1):
     *
     * `1|version(7) | profile(3)|level(5) | seq_tier_0 | high_bitdepth | twelve_bit | monochrome |
     * chroma ...`
     *
     * Matroska stores the record as the track's codec private; some muxers put the whole `av1C`
     * box (a 4-byte size and the type) around it, which is skipped. The string is
     * `av01.P.LLT.DD`: profile, level index as two digits, `M` for the main tier or `H` for the
     * high tier, and the bit depth. Media3 compares profile and level with what platform
     * decoders advertise, and treats everything but 8- and 10-bit Main as beyond them; without
     * the string the profile is unknown and any AV1 stream would be handed to hardware.
     */
    private fun av1(box: ByteArray): String? {
        val offset = if (hasBoxHeader(box, 'a', 'v', '1', 'C')) 8 else 0
        if (box.size < offset + 4) return null
        val markerAndVersion = box[offset].toInt() and 0xff
        if (markerAndVersion != 0x81) return null  // marker 1, version 1
        val profile = (box[offset + 1].toInt() shr 5) and 0x7
        val level = box[offset + 1].toInt() and 0x1f
        val flags = box[offset + 2].toInt() and 0xff
        if (profile > 2 || level > 23) return null  // reserved profile or unspecified level
        // Byte 3, most significant bit first: seq_tier_0, high_bitdepth, twelve_bit, monochrome.
        val highTier = flags and 0x80 != 0
        val bitDepth = when {
            flags and 0x40 == 0 -> 8
            flags and 0x20 != 0 -> 12
            else -> 10
        }
        return "av01.$profile.${LEVEL_DIGITS[level]}${if (highTier) 'H' else 'M'}.${LEVEL_DIGITS[bitDepth]}"
    }

    /** Two-digit decimal, for level indices and bit depths (0..99). */
    private val LEVEL_DIGITS: Array<String> = (0..99).map { "%02d".format(Locale.US, it) }.toTypedArray()
}
