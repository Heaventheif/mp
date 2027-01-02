package io.ffmedia3.decoder

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi

/** Converts Media3 codec-specific data into the `extradata` layout FFmpeg expects. */
@UnstableApi
object CodecSpecificData {
    // Shared by the extractor, the audio decoders and the video decoders, so it lives in the
    // module they all depend on.
    private val FLAC_MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    private val OPUS_HEAD = "OpusHead".toByteArray(Charsets.US_ASCII)

    @OptIn(UnstableApi::class)
    fun forAudio(mimeType: String?, initializationData: List<ByteArray>): ByteArray? {
        if (initializationData.isEmpty()) return null
        // Entries that only carry FFmpeg decoder parameters are not codec data.
        val data = initializationData.filter { !it.startsWithMagic(AUDIO_PARAMS_MAGIC) }
        return when (mimeType) {
            androidx.media3.common.MimeTypes.AUDIO_VORBIS -> vorbisExtradata(data)
            // The list can be empty when the format carried nothing but decoder parameters.
            androidx.media3.common.MimeTypes.AUDIO_FLAC -> data.firstOrNull()?.let(::flacExtradata)
            androidx.media3.common.MimeTypes.AUDIO_OPUS -> opusExtradata(data)
            else -> data.firstOrNull { it.isNotEmpty() }
        }
    }

    private fun ByteArray.startsWithMagic(magic: String): Boolean {
        val bytes = magic.toByteArray(Charsets.US_ASCII)
        return size >= bytes.size && copyOfRange(0, bytes.size).contentEquals(bytes)
    }

    /**
     * FFmpeg-only decoder parameters that Media3's `Format` has no field for, serialised as an
     * extra `initializationData` entry: `"ffm3par1"` followed by a little-endian int32 block
     * alignment (required by the WMA decoders). Platform decoders ignore unknown entries.
     */
    const val AUDIO_PARAMS_MAGIC = "ffm3par1"

    fun audioParams(blockAlign: Int): ByteArray =
        AUDIO_PARAMS_MAGIC.toByteArray(Charsets.US_ASCII) +
            byteArrayOf(
                (blockAlign and 0xff).toByte(),
                ((blockAlign shr 8) and 0xff).toByte(),
                ((blockAlign shr 16) and 0xff).toByte(),
                ((blockAlign shr 24) and 0xff).toByte(),
            )

    fun blockAlignFrom(initializationData: List<ByteArray>): Int {
        val magic = AUDIO_PARAMS_MAGIC.toByteArray(Charsets.US_ASCII)
        val params = initializationData.firstOrNull { it.size == magic.size + 4 && it.copyOfRange(0, magic.size).contentEquals(magic) }
            ?: return 0
        return (params[8].toInt() and 0xff) or
            ((params[9].toInt() and 0xff) shl 8) or
            ((params[10].toInt() and 0xff) shl 16) or
            ((params[11].toInt() and 0xff) shl 24)
    }

    /**
     * Media3 extractors hand out Vorbis as `[identification header, setup header]` (Matroska) or
     * as the three raw header packets (Ogg). FFmpeg wants the Xiph "lacing" layout with all three
     * headers, so a minimal comment header is synthesised when the extractor omitted it.
     *
     * The layout (what `avpriv_split_xiph_headers` in libavcodec/xiph.c reads) is:
     *
     * ```
     * 0x02 | length(identification) | length(comment) | identification | comment | setup
     * ```
     *
     * where the two lengths are Xiph laced (whole bytes of 255 followed by the remainder) because
     * the comment header is often longer than 255 bytes, and the setup header's length is not
     * stored at all: it is whatever follows.
     */
    private fun vorbisExtradata(initializationData: List<ByteArray>): ByteArray? {
        val headers = initializationData.filter { it.isNotEmpty() }
        if (headers.isEmpty()) return null
        if (headers.size == 1 && headers[0].isNotEmpty() && headers[0][0] == 0x02.toByte()) {
            return headers[0] // Already in Xiph extradata layout (e.g. from the FFmpeg extractor).
        }
        val identification = headers[0]
        val comment: ByteArray
        val setup: ByteArray
        when {
            headers.size >= 3 -> {
                comment = headers[1]
                setup = headers[2]
            }
            headers.size == 2 -> {
                comment = MINIMAL_VORBIS_COMMENT_HEADER
                setup = headers[1]
            }
            else -> return null
        }
        // Only a real identification and setup header make a decodable stream; anything else is
        // left to FFmpeg, which reports the problem.
        if (!identification.hasVorbisMagic(1) || !setup.hasVorbisMagic(5)) return null
        val out = java.io.ByteArrayOutputStream(2 + identification.size + comment.size + setup.size)
        out.write(0x02)
        lace(out, identification.size)
        lace(out, comment.size)
        out.write(identification, 0, identification.size)
        out.write(comment, 0, comment.size)
        out.write(setup, 0, setup.size)
        return out.toByteArray()
    }

    /** Writes [length] in Xiph lacing: `length / 255` bytes of 255, then `length % 255`. */
    private fun lace(out: java.io.ByteArrayOutputStream, length: Int) {
        var remaining = length
        while (remaining >= 255) {
            out.write(255)
            remaining -= 255
        }
        out.write(remaining)
    }

    /** Whether a Vorbis header packet starts with `[packetType]vorbis`. */
    private fun ByteArray.hasVorbisMagic(packetType: Int): Boolean {
        val magic = "vorbis".toByteArray(Charsets.US_ASCII)
        return size > magic.size && this[0] == packetType.toByte() &&
            copyOfRange(1, 1 + magic.size).contentEquals(magic)
    }

    /** Media3 prefixes FLAC `STREAMINFO` with the `fLaC` stream marker; FFmpeg wants it without. */
    private fun flacExtradata(data: ByteArray): ByteArray {
        if (data.size > 4 && data.copyOfRange(0, 4).contentEquals(FLAC_MAGIC)) {
            return data.copyOfRange(4, data.size)
        }
        return data
    }

    /** The first `OpusHead` packet is the decoder configuration; later packets are comments. */
    private fun opusExtradata(initializationData: List<ByteArray>): ByteArray? {
        return initializationData.firstOrNull { it.size >= 8 && it.copyOfRange(0, 8).contentEquals(OPUS_HEAD) }
    }

    /**
     * Builds the decoder configuration for a video stream. H.264/HEVC data coming from MP4-style
     * extractors consists of bare NAL units (one per entry); FFmpeg wants Annex-B start codes or a
     * complete `avcC`/`hvcC` record, so bare units are prefixed with a start code.
     */
    fun forVideo(format: Format): ByteArray? {
        val chunks = format.initializationData.filter { it.isNotEmpty() }
        if (chunks.isEmpty()) return null
        val mimeType = format.sampleMimeType
        val needsStartCodes = mimeType == androidx.media3.common.MimeTypes.VIDEO_H264 || mimeType == androidx.media3.common.MimeTypes.VIDEO_H265
        if (!needsStartCodes) return join(chunks)
        val first = chunks[0]
        // A complete avcC/hvcC record starts with configuration version 1.
        if (chunks.size == 1 && first[0] == 1.toByte()) return first
        val output = java.io.ByteArrayOutputStream()
        for (chunk in chunks) {
            if (!hasStartCode(chunk)) output.write(ANNEXB_START_CODE)
            output.write(chunk, 0, chunk.size)
        }
        return output.toByteArray()
    }

    private fun hasStartCode(data: ByteArray): Boolean {
        val three = data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()
        val four = data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() && data[3] == 1.toByte()
        return three || four
    }

    private fun join(chunks: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (chunk in chunks) out.write(chunk, 0, chunk.size)
        return out.toByteArray()
    }

    private val ANNEXB_START_CODE = byteArrayOf(0, 0, 0, 1)

    // "\x05vorbis" + vendor length 0 + comment count 0 + framing bit.
    private val MINIMAL_VORBIS_COMMENT_HEADER = byteArrayOf(
        0x05, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(),
        'i'.code.toByte(), 's'.code.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1,
    )
}
