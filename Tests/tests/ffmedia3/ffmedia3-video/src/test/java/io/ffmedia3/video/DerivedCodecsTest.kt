package io.ffmedia3.video

import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The derived codec strings must lead Media3's profile/level parser to exactly the conclusion it
 * draws from the string a container would have carried — that is the whole point of deriving them
 * (DecoderMode.AUTO relies on it to hand a 10-bit stream to software when hardware cannot decode
 * it). Each HEVC case therefore compares against [CodecSpecificDataUtil.buildHevcCodecString],
 * which is what Media3's own extractors put into `Format.codecs`.
 */
class DerivedCodecsTest {

    private fun derived(mime: String, initializationData: List<ByteArray>, codecs: String? = null): String? =
        DerivedCodecs.codecsOf(
            Format.Builder()
                .setSampleMimeType(mime)
                .setInitializationData(initializationData)
                .apply { codecs?.let { setCodecs(it) } }
                .build(),
        )

    private fun profileAndLevel(mime: String, codecs: String): CodecSpecificDataUtil.MediaCodecProfileAndLevel? =
        CodecSpecificDataUtil.getMediaCodecProfileAndLevel(
            Format.Builder().setSampleMimeType(mime).setCodecs(codecs).build(),
        )

    // --- HEVC ---------------------------------------------------------------------------------------------

    /** hvcC header: version 1, profileSpace 0, tier 0, Main10, compat flags 6, level 120. */
    private fun hvcC(profileIdc: Int, tier: Boolean, compat: Int, level: Int): ByteArray = byteArrayOf(
        1, (profileIdc or (if (tier) 0x20 else 0)).toByte(),
        (compat shr 24).toByte(), (compat shr 16).toByte(), (compat shr 8).toByte(), compat.toByte(),
        0, 0, 0, 0, 0, 0, level.toByte(),
    )

    @Test
    fun hevcMain10ProfileAndLevelMatchMedia3String() {
        val derived = derived(MimeTypes.VIDEO_H265, listOf(hvcC(profileIdc = 2, tier = false, compat = 6, level = 120)))
        assertNotNull(derived)
        val media3String = CodecSpecificDataUtil.buildHevcCodecString(0, false, 2, 6, IntArray(6), 120)
        val fromDerived = profileAndLevel(MimeTypes.VIDEO_H265, derived!!)
        val fromMedia3 = profileAndLevel(MimeTypes.VIDEO_H265, media3String)
        assertNotNull(fromDerived)
        assertEquals(fromMedia3!!.profile, fromDerived!!.profile)
        assertEquals(fromMedia3.level, fromDerived.level)
        assertEquals(CodecProfileLevel.HEVCProfileMain10, fromDerived.profile)
        assertEquals(CodecProfileLevel.HEVCMainTierLevel4, fromDerived.level)
    }

    @Test
    fun hevcMain10HighTier() {
        val derived = derived(MimeTypes.VIDEO_H265, listOf(hvcC(profileIdc = 2, tier = true, compat = 6, level = 153)))
        assertNotNull(derived)
        val parsed = profileAndLevel(MimeTypes.VIDEO_H265, derived!!)
        assertEquals(CodecProfileLevel.HEVCProfileMain10, parsed!!.profile)
        assertEquals(CodecProfileLevel.HEVCHighTierLevel51, parsed.level)
    }

    @Test
    fun hevcMain8Bit() {
        val derived = derived(MimeTypes.VIDEO_H265, listOf(hvcC(profileIdc = 1, tier = false, compat = 6, level = 93)))
        assertNotNull(derived)
        val parsed = profileAndLevel(MimeTypes.VIDEO_H265, derived!!)
        assertEquals(CodecProfileLevel.HEVCProfileMain, parsed!!.profile)
        assertEquals(CodecProfileLevel.HEVCMainTierLevel31, parsed.level)
    }

    @Test
    fun hevcRejectsProfileSpace() {
        // profileSpace 1 cannot be written as "hvc1.<digits>"; no derivation.
        assertNull(derived(MimeTypes.VIDEO_H265, listOf(hvcC(profileIdc = 0x42, tier = false, compat = 6, level = 120))))
    }

    @Test
    fun hevcRejectsBadVersionAndShortData() {
        assertNull(derived(MimeTypes.VIDEO_H265, listOf(byteArrayOf(2, 2, 0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 120))))
        assertNull(derived(MimeTypes.VIDEO_H265, listOf(byteArrayOf(1, 2, 0, 0, 0, 6, 0, 0, 0, 0, 0, 0))))
        assertNull(derived(MimeTypes.VIDEO_H265, listOf(byteArrayOf(1, 0, 0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 120)))) // profile 0
    }

    // --- H.264 --------------------------------------------------------------------------------------------

    @Test
    fun avcHighProfileLevel51() {
        // avcC: version 1, profile 0x64, constraints 0x00, level 0x33.
        val derived = derived(MimeTypes.VIDEO_H264, listOf(byteArrayOf(1, 0x64, 0x00, 0x33)))
        assertEquals("avc1.640033", derived)
        val parsed = profileAndLevel(MimeTypes.VIDEO_H264, derived!!)
        assertEquals(CodecProfileLevel.AVCProfileHigh, parsed!!.profile)
        assertEquals(CodecProfileLevel.AVCLevel51, parsed.level)
    }

    @Test
    fun avcBaselineKeepsLeadingZeroes() {
        // Each of profile, constraints and level must render as exactly two hex digits:
        // 0x42/0xc0/0x1e -> "42c01e", and a value below 0x10 must keep its leading zero.
        val derived = derived(MimeTypes.VIDEO_H264, listOf(byteArrayOf(1, 0x42, 0xc0.toByte(), 0x1e)))
        assertEquals("avc1.42c01e", derived)
        assertNotNull(profileAndLevel(MimeTypes.VIDEO_H264, derived!!))
    }

    // --- VP9 ----------------------------------------------------------------------------------------------

    @Test
    fun vp9WebMCodecPrivateIsTagLengthValue() {
        // WebM CodecPrivate: 01 01 profile | 02 01 level | 03 01 bitDepth (| 04 01 chromaSubsampling).
        val derived = derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 1, 2, 2, 1, 31, 3, 1, 10, 4, 1, 0)))
        assertEquals("vp09.02.31.10", derived)
        val parsed = profileAndLevel(MimeTypes.VIDEO_VP9, derived!!)
        assertEquals(CodecProfileLevel.VP9Profile2, parsed!!.profile)
        assertEquals(CodecProfileLevel.VP9Level31, parsed.level)
    }

    @Test
    fun vp9VpcCBodyAndBox() {
        // vpcC version 1, three flag bytes, profile 0, level 10, bit depth 8 in the high nibble.
        assertEquals("vp09.00.10.08", derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 0, 0, 0, 0, 10, 0x80.toByte()))))
        // The same record wrapped in its box header (size + 'vpcC').
        val box = byteArrayOf(0, 0, 0, 15, 'v'.code.toByte(), 'p'.code.toByte(), 'c'.code.toByte(), 'C'.code.toByte()) +
            byteArrayOf(1, 0, 0, 0, 3, 62, 0xC0.toByte())
        assertEquals("vp09.03.62.12", derived(MimeTypes.VIDEO_VP9, listOf(box)))
    }

    @Test
    fun vp9RejectsWhatItCannotState() {
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 1, 7, 2, 1, 31, 3, 1, 10))))   // profile 7
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 1, 0, 2, 1, 31, 3, 1, 16))))  // 16-bit depth
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 1, 0, 2, 1, 31))))            // no bit depth
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(2, 0, 0, 0, 0, 10, 0x80.toByte()))))  // vpcC version 2
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 1, 0))))                       // truncated value
        assertNull(derived(MimeTypes.VIDEO_VP9, listOf(byteArrayOf(1, 0, 0, 0, 0, 10))))             // vpcC too short
    }

    // --- General ------------------------------------------------------------------------------------------

    @Test
    fun existingCodecsStringIsPassedThrough() {
        assertSame("hvc1.2.4.L93.B0", derived(MimeTypes.VIDEO_H265, listOf(hvcC(2, false, 4, 93)), codecs = "hvc1.2.4.L93.B0"))
    }

    @Test
    fun noInitializationDataYieldsNothing() {
        assertNull(derived(MimeTypes.VIDEO_H265, listOf(byteArrayOf())))
        assertNull(derived(MimeTypes.VIDEO_H265, emptyList()))
    }

    @Test
    fun unknownMimeTypeYieldsNothing() {
        assertNull(derived(MimeTypes.VIDEO_MPEG, listOf(byteArrayOf(1, 2, 3, 4, 5))))
        assertNull(derived(MimeTypes.AUDIO_AAC, listOf(byteArrayOf(0x81.toByte(), 0, 0, 0))))
    }

    // --- AV1 ----------------------------------------------------------------------------------------------

    /** av1C record: marker|version 0x81, profile|level, tier/depth/monochrome flags, delay byte. */
    private fun av1C(profile: Int, level: Int, flags: Int): ByteArray =
        byteArrayOf(0x81.toByte(), ((profile shl 5) or level).toByte(), flags.toByte(), 0)

    /**
     * Byte 3 of an av1C record for 8/10/12-bit colour video (4:2:0), most significant bit first:
     * seq_tier_0 (0x80), high_bitdepth (0x40), twelve_bit (0x20), then monochrome and the chroma
     * bits (0x0C for 4:2:0). The values are the ones muxers write, e.g. 0x4C for 10-bit Main.
     */
    private fun av1Flags(bitDepth: Int, highTier: Boolean = false): Int {
        val depth = when (bitDepth) {
            8 -> 0
            10 -> 0x40
            12 -> 0x60
            else -> throw IllegalArgumentException()
        }
        return depth or (if (highTier) 0x80 else 0) or 0x0C
    }

    @Test
    fun av1MainProfile8Bit() {
        // Level index 0 is level 2.0. The record muxers write for an 8-bit Main file is 81 00 0C 00.
        assertEquals("av01.0.00M.08", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x00, 0x0C, 0x00))))
        assertEquals("av01.0.00M.08", derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 0, level = 0, flags = av1Flags(8)))))
        val parsed = profileAndLevel(MimeTypes.VIDEO_AV1, "av01.0.00M.08")
        // Media3 derives the profile from the bit depth in the string ("Main 8").
        assertEquals(CodecProfileLevel.AV1ProfileMain8, parsed!!.profile)
        assertEquals(CodecProfileLevel.AV1Level2, parsed.level)
    }

    @Test
    fun av1TenBitIsReadFromHighBitdepth() {
        // 0x4C = high_bitdepth | 4:2:0: the record of every 10-bit Main-tier file.
        assertEquals("av01.0.11M.10", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x0B, 0x4C, 0x00))))
        val derived = derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 0, level = 11, flags = av1Flags(10))))
        assertEquals("av01.0.11M.10", derived)
        // Media3 reaches the same conclusion from the derived string as from the string a
        // container would have carried (compared field by field: the holder has no equals()).
        val fromDerived = profileAndLevel(MimeTypes.VIDEO_AV1, derived!!)!!
        val fromContainer = profileAndLevel(MimeTypes.VIDEO_AV1, "av01.0.11M.10")!!
        assertEquals(fromContainer.profile, fromDerived.profile)
        assertEquals(fromContainer.level, fromDerived.level)
        assertEquals(CodecProfileLevel.AV1ProfileMain10, fromDerived.profile)
        // Level 5.1. The literal is the value Media3 inlines from the Android constants; the
        // names of those constants were renumbered in newer SDK stubs, so they are not used here.
        assertEquals(0x800, fromDerived.level)
    }

    /** True when Media3 reports [codecs] as a stream no platform decoder is known to handle. */
    private fun unsupportable(codecs: String): Boolean {
        val parsed = profileAndLevel(MimeTypes.VIDEO_AV1, codecs) ?: return false
        return !parsed.isSupportableByMediaCodec()
    }

    @Test
    fun av1TwelveBitAndHighTier() {
        // 0x6C = high_bitdepth | twelve_bit | 4:2:0.
        assertEquals("av01.0.10M.12", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x0A, 0x6C, 0x00))))
        // seq_tier_0 is the top bit: a high-tier stream must not be taken for a 10-bit one, nor
        // its tier for the depth.
        assertEquals("av01.0.14H.08", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x0E, 0x8C.toByte(), 0x00))))
        assertEquals("av01.0.14H.10", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x0E, 0xCC.toByte(), 0x00))))
        assertEquals("av01.0.14H.12", derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 0, level = 14, flags = av1Flags(12, highTier = true)))))
        // Media3 knows no platform decoder for 12-bit AV1 and says so. Without the string the
        // stream would have no known profile and hardware would be assumed capable.
        assertTrue(unsupportable("av01.0.14H.12"))
    }

    @Test
    fun av1MonochromeDoesNotChangeTheDepth() {
        // monochrome (0x10) sits between twelve_bit and the chroma bits.
        assertEquals("av01.0.00M.12", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x00, 0x7C, 0x00))))
        assertEquals("av01.0.00M.08", derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x81.toByte(), 0x00, 0x1C, 0x00))))
    }

    @Test
    fun av1ProfessionalAndHighProfiles() {
        assertEquals("av01.2.05M.10", derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 2, level = 5, flags = av1Flags(10)))))
        assertTrue(unsupportable("av01.2.05M.10"))  // platform decoders handle the Main profile only
        assertEquals("av01.1.08M.08", derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 1, level = 8, flags = av1Flags(8)))))
        assertTrue(unsupportable("av01.1.08M.08"))
    }

    @Test
    fun av1InsideACompleteBoxIsReadPastTheHeader() {
        val record = av1C(profile = 0, level = 11, flags = av1Flags(10))
        val box = byteArrayOf(0, 0, 0, 12, 'a'.code.toByte(), 'v'.code.toByte(), '1'.code.toByte(), 'C'.code.toByte()) + record
        assertEquals("av01.0.11M.10", derived(MimeTypes.VIDEO_AV1, listOf(box)))
    }

    @Test
    fun av1RecordMayCarryConfigObus() {
        val withObus = av1C(profile = 0, level = 9, flags = av1Flags(8)) + byteArrayOf(0x0A, 0x0A, 0, 0, 0, 0x30, 0, 0, 0, 0, 0x30, 0)
        assertEquals("av01.0.09M.08", derived(MimeTypes.VIDEO_AV1, listOf(withObus)))
    }

    @Test
    fun av1RejectsOtherVersionsProfilesAndLevels() {
        // Marker 0 (an OBU header, not an av1C record), version 2, reserved profile 3 and the
        // unspecified level indices 24..31 derive nothing.
        assertNull(derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x0A, 0x0A, 0, 0, 0, 0, 0, 0))))
        assertNull(derived(MimeTypes.VIDEO_AV1, listOf(byteArrayOf(0x82.toByte(), 0, 0, 0))))
        assertNull(derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 3, level = 0, flags = av1Flags(8)))))
        assertNull(derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 0, level = 24, flags = av1Flags(8)))))
        assertNull(derived(MimeTypes.VIDEO_AV1, listOf(av1C(profile = 0, level = 0, flags = av1Flags(8)).copyOf(3))))
    }
}
