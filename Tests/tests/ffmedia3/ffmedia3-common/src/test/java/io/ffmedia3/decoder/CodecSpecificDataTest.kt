package io.ffmedia3.decoder

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `CodecSpecificData.forAudio` turns Media3 initialisation data into FFmpeg extradata. */
class CodecSpecificDataTest {

    private fun withParams(vararg data: ByteArray): List<ByteArray> =
        data.toList() + CodecSpecificData.audioParams(blockAlign = 0x1234)

    @Test
    fun `FLAC with only decoder parameters yields no extradata instead of crashing`() {
        // The parameters entry is not codec data; with nothing else there is no extradata.
        assertNull(CodecSpecificData.forAudio(MimeTypes.AUDIO_FLAC, listOf(CodecSpecificData.audioParams(4))))
        assertNull(CodecSpecificData.forAudio(MimeTypes.AUDIO_FLAC, withParams()))
        // The parameters entry is skipped and the STREAMINFO marker is stripped.
        val streamInfo = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 1, 2, 3)
        assertArrayEquals(byteArrayOf(1, 2, 3), CodecSpecificData.forAudio(MimeTypes.AUDIO_FLAC, withParams(streamInfo)))
    }

    @Test
    fun `block alignment is read back from the parameters entry`() {
        assertEquals(0x1234, CodecSpecificData.blockAlignFrom(withParams()))
        assertEquals(0, CodecSpecificData.blockAlignFrom(emptyList()))
    }

    @Test
    fun `unknown codecs use the first real entry`() {
        val data = byteArrayOf(9, 8, 7)
        assertArrayEquals(data, CodecSpecificData.forAudio(MimeTypes.AUDIO_AAC, withParams(data)))
    }

    // --- Vorbis ------------------------------------------------------------------------------------------

    /** A Vorbis header packet of [size] bytes: `[type]vorbis` followed by filler. */
    private fun vorbisHeader(type: Int, size: Int, filler: Int = 0x55) =
        byteArrayOf(type.toByte(), 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte()) + ByteArray(size - 7) { filler.toByte() }

    @Test
    fun `vorbis headers are xiph laced whatever their size`() {
        // Real sizes: the identification header is always 30 bytes, the comment and setup
        // headers are usually far larger than 255.
        val identification = vorbisHeader(1, 30)
        val comment = vorbisHeader(3, 400)
        val setup = vorbisHeader(5, 3500)
        val extradata = CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(identification, comment, setup))!!
        // 0x02, then the first two lengths laced in 255-byte steps (400 = 255 + 145), then the
        // three headers in order; the setup header's length is implicit.
        val expected = byteArrayOf(2, 30, 255.toByte(), 145.toByte()) + identification + comment + setup
        assertArrayEquals(expected, extradata)
    }

    @Test
    fun `vorbis without a comment header gets a minimal one`() {
        val identification = vorbisHeader(1, 30)
        val setup = vorbisHeader(5, 3000)
        val extradata = CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(identification, setup))!!
        // The synthesised comment header is 16 bytes: 0x05 "vorbis", vendor length 0, no comments, framing bit.
        val expected = byteArrayOf(2, 30, 16) + identification + byteArrayOf(5) + "vorbis".toByteArray() +
            ByteArray(8) + byteArrayOf(1) + setup
        assertArrayEquals(expected, extradata)
    }

    @Test
    fun `vorbis data already laced is passed through`() {
        val laced = byteArrayOf(2, 30, 15, 1) + ByteArray(40)
        assertArrayEquals(laced, CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(laced)))
    }

    @Test
    fun `vorbis headers that are not headers yield nothing`() {
        assertNull(CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(ByteArray(30), vorbisHeader(5, 3000))))
        assertNull(CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(vorbisHeader(1, 30), ByteArray(3000))))
        assertNull(CodecSpecificData.forAudio(MimeTypes.AUDIO_VORBIS, listOf(vorbisHeader(1, 30))))
    }
}
