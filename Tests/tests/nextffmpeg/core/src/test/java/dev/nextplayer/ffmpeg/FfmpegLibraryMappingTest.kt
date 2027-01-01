package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegLibraryMappingTest {

    @Test
    fun mapsRequestedAudioFormatsToFfmpegDecoders() {
        assertEquals("vorbis", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_VORBIS))
        assertEquals("opus", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_OPUS))
        assertEquals("flac", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_FLAC))
        assertEquals("mp3", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG))
        assertEquals("mp1", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG_L1))
        assertEquals("mp2", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG_L2))

        assertEquals("aac", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_AAC))
        assertEquals("ac3", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_AC3))
        assertEquals("eac3", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_E_AC3))
        assertEquals("eac3", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_E_AC3_JOC))
        assertEquals("truehd", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_TRUEHD))
        assertEquals("dca", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_DTS))
        assertEquals("alac", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_ALAC))
    }

    @Test
    fun mapsRequestedVideoFormatsToFfmpegDecoders() {
        assertEquals("h264", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H264))
        assertEquals("hevc", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H265))
        assertEquals("vp8", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_VP8))
        assertEquals("vp9", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_VP9))
        assertEquals("av1", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_AV1))
    }

    @Test
    fun identifiesHdr10ColorInfo() {
        val hdr10 = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build()
        assertTrue(hasHdr10ColorInfo(hdr10))
        assertFalse(hasHdr10ColorInfo(hdr10.buildUpon().setColorRange(C.COLOR_RANGE_FULL).build()))
        assertFalse(hasHdr10ColorInfo(hdr10.buildUpon().setColorTransfer(C.COLOR_TRANSFER_HLG).build()))
        assertFalse(hasHdr10ColorInfo(null))
    }

    @Test
    fun decodesDolbyVisionProfile7Hdr10AsHevcBaseLayer() {
        val hdr10 = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build()
        val profile7 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .setColorInfo(hdr10)
            .build()
        assertEquals(MimeTypes.VIDEO_H265, resolveDecoderMimeType(profile7))

        val hevc = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs("hvc1.2.4.L120.B0")
            .setColorInfo(hdr10)
            .build()
        assertEquals(MimeTypes.VIDEO_H265, resolveDecoderMimeType(hevc))

        val otherProfile = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.06")
            .setColorInfo(hdr10)
            .build()
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, resolveDecoderMimeType(otherProfile))

        val noHdr = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .build()
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, resolveDecoderMimeType(noHdr))
    }

    @Test
    fun unmappedMimeTypesReturnNull() {
        assertNull(FfmpegLibrary.getCodecName(MimeTypes.TEXT_VTT))
        assertNull(FfmpegLibrary.getCodecName("application/unknown"))
    }

    @Test
    fun mediaInfoSplitsStreamsByType() {
        val video = VideoStream(
            index = 0,
            codecName = "h264",
            codecLongName = "H.264",
            profile = "High",
            language = null,
            title = null,
            bitRate = 1_000_000,
            disposition = 1,
            width = 1920,
            height = 1080,
            rotationDegrees = 0,
            frameRate = 30.0,
            pixelFormat = "yuv420p",
        )
        val audio = AudioStream(
            index = 1,
            codecName = "eac3",
            codecLongName = "E-AC-3",
            profile = null,
            language = "en",
            title = "English",
            bitRate = 384_000,
            disposition = 0,
            sampleRate = 48_000,
            channels = 6,
            channelLayout = "5.1(side)",
            sampleFormat = "fltp",
        )
        val subtitle = SubtitleStream(
            index = 2,
            codecName = "hdmv_pgs_subtitle",
            codecLongName = "HDMV Presentation Graphic Stream subtitles",
            profile = null,
            language = "en",
            title = null,
            bitRate = 0,
            disposition = 0,
            isBitmapSubtitle = true,
        )
        val info = FfmpegMediaInfo(
            formatName = "matroska,webm",
            formatLongName = "Matroska / WebM",
            durationMs = 90_000,
            bitRate = 1_500_000,
            sizeBytes = 17_000_000,
            streams = listOf(video, audio, subtitle),
            chapters = listOf(Chapter(1, 0, 90_000, "Main")),
            metadata = mapOf("title" to "Test"),
        )

        assertEquals(listOf(video), info.videoStreams)
        assertEquals(listOf(audio), info.audioStreams)
        assertEquals(listOf(subtitle), info.subtitleStreams)
        assertEquals(video, info.primaryVideoStream)
        assertEquals(audio, info.primaryAudioStream)
        assertEquals(true, video.isDefault)
        assertEquals(false, audio.isDefault)
        assertEquals(true, subtitle.isBitmapSubtitle)
    }
}
