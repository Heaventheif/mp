package dev.nextplayer.ffmpeg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegVerifiedTest {
    @Test
    fun nalHeaderUnpack() {
        // 0x67 = forbidden 0, nal_ref_idc 3, type 7 (SPS).
        val header = FfmpegVerified.unpackH264NalHeader(0xCF)
        assertEquals(3, header?.nalRefIdc)
        assertEquals(7, header?.nalUnitType)
        assertNull(FfmpegVerified.unpackH264NalHeader(0))
    }

    @Test
    fun spsHeaderUnpack() {
        val packed = 1L or
            (0x42L shl 1) or (0xC0L shl 9) or (0x1FL shl 17) or
            (1L shl 25) or (27L shl 57)
        val header = FfmpegVerified.unpackH264SpsHeader(packed)
        assertEquals(0x42, header?.profileIdc)
        assertEquals(0xC0, header?.constraintFlags)
        assertEquals(0x1F, header?.levelIdc)
        assertEquals(1L, header?.spsId)
        assertEquals(27, header?.bitsConsumed)
        assertNull(FfmpegVerified.unpackH264SpsHeader(0))
    }

    @Test
    fun adtsHeaderUnpack() {
        val packed = 1L or
            (100L shl 1) or (4L shl 14) or (2L shl 18) or
            (1L shl 21) or (1L shl 23) or (7L shl 27)
        val header = FfmpegVerified.unpackAacAdtsHeader(packed)
        assertEquals(0, header?.mpegVersion)
        assertTrue(header?.protectionAbsent == true)
        assertEquals(1, header?.profile)
        assertEquals(4, header?.samplingFrequencyIndex)
        assertEquals(2, header?.channelConfiguration)
        assertEquals(100, header?.frameLength)
        assertEquals(7, header?.headerSize)
        assertEquals(0, header?.numRawDataBlocks)
        assertNull(FfmpegVerified.unpackAacAdtsHeader(0))
        assertFalse(FfmpegVerified.unpackAacAdtsHeader(0) != null)
    }
}
