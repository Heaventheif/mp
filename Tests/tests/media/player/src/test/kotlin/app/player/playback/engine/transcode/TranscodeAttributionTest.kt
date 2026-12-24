package app.player.playback.engine.transcode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §6 regression tests for transcode failure attribution: when
 * rendererFormat?.sampleMimeType is null, the renderer NAME must distinguish
 * audio and video renderer failures so a video decoder failure is never
 * classified (and treated) as an audio failure.
 */
class TranscodeAttributionTest {

    // ---- isVideoDecoderErrorAttribution ----

    @Test
    fun `video mime classifies as video`() {
        assertTrue(isVideoDecoderErrorAttribution("video/hevc", null, null))
        assertTrue(isVideoDecoderErrorAttribution("video/avc", "MediaCodecVideoRenderer", "x"))
    }

    @Test
    fun `audio mime never classifies as video`() {
        assertFalse(isVideoDecoderErrorAttribution("audio/eac3", "MediaCodecAudioRenderer", null))
    }

    @Test
    fun `null mime falls back to renderer name`() {
        assertTrue(isVideoDecoderErrorAttribution(null, "MediaCodecVideoRenderer", null))
        assertTrue(isVideoDecoderErrorAttribution(null, "FfmpegVideoRenderer", null))
        assertFalse(isVideoDecoderErrorAttribution(null, "MediaCodecAudioRenderer", null))
        assertFalse(isVideoDecoderErrorAttribution(null, null, null))
    }

    @Test
    fun `null mime falls back to the message`() {
        assertTrue(isVideoDecoderErrorAttribution(null, null, "VideoRenderer init failed"))
        assertFalse(isVideoDecoderErrorAttribution(null, null, "AudioSink write failed"))
    }

    // ---- isAudioRelatedAttribution (the §6 fix) ----

    @Test
    fun `audio mime classifies as audio`() {
        assertTrue(isAudioRelatedAttribution("audio/eac3", null))
        assertTrue(isAudioRelatedAttribution("audio/flac", "MediaCodecAudioRenderer"))
    }

    @Test
    fun `video mime never classifies as audio`() {
        assertFalse(isAudioRelatedAttribution("video/hevc", "MediaCodecVideoRenderer"))
        assertFalse(isAudioRelatedAttribution("video/avc", null))
    }

    @Test
    fun `null mime with video renderer name is NOT audio - the fixed case`() {
        // Regression: rendererFormat can be null for decoder-init failures; a
        // video renderer failure must not be classified as an audio failure.
        assertFalse(isAudioRelatedAttribution(null, "MediaCodecVideoRenderer"))
        assertFalse(isAudioRelatedAttribution(null, "FfmpegVideoRenderer"))
    }

    @Test
    fun `null mime with text renderer is NOT audio`() {
        // A corrupt subtitle producing a decoder error must not start a video transcode.
        assertFalse(isAudioRelatedAttribution(null, "TextRenderer"))
        assertFalse(isAudioRelatedAttribution(null, "LegacySubtitleRenderer"))
    }

    @Test
    fun `null mime with audio or unknown renderer keeps the established audio treatment`() {
        assertTrue(isAudioRelatedAttribution(null, "MediaCodecAudioRenderer"))
        assertTrue(isAudioRelatedAttribution(null, "FfmpegAudioRenderer"))
        // Fully unknown: preserved legacy behavior (escalate to the audio path).
        assertTrue(isAudioRelatedAttribution(null, null))
    }
}
