package dev.nextplayer.ffmpeg

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Plays a generated audio file with a sidecar ASS subtitle through the FFmpeg
 * factories. The player must reach [Player.STATE_ENDED]: every enabled renderer
 * has to report that it has ended, including the ASS renderer that keeps the
 * whole script loaded.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AssSidecarPlaybackTest {

    @Test
    fun playerReachesStateEndedWithAssSidecar() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue("The native library is not in this test APK", FfmpegLibrary.isAvailable())

        val directory = File(context.cacheDir, "nextffmpeg-ass-test-${System.nanoTime()}").apply { mkdirs() }
        val audio = File(directory, "silence.wav").apply { writeBytes(silentWav(durationMs = 1_500)) }
        val script = File(directory, "subs.ass").apply { writeText(SIDECAR_SCRIPT) }

        val ended = CountDownLatch(1)
        val failure = AtomicReference<PlaybackException?>()
        val sawBitmapCue = AtomicBoolean(false)
        val player = AtomicReference<ExoPlayer>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val exoPlayer = ExoPlayer.Builder(context, FfmpegRenderersFactory(context))
                .setMediaSourceFactory(FfmpegMediaSourceFactory(context))
                .build()
            player.set(exoPlayer)
            exoPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) ended.countDown()
                }

                override fun onPlayerError(error: PlaybackException) {
                    failure.set(error)
                    ended.countDown()
                }

                override fun onCues(cueGroup: CueGroup) {
                    if (cueGroup.cues.any { it.bitmap != null }) sawBitmapCue.set(true)
                }
            })
            val trackSelector = exoPlayer.trackSelector as DefaultTrackSelector
            trackSelector.parameters = trackSelector.buildUponParameters().setPreferredTextLanguage("en").build()
            exoPlayer.setMediaItem(
                MediaItem.Builder()
                    .setUri(Uri.fromFile(audio))
                    .setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(script))
                                .setMimeType(MimeTypes.TEXT_SSA)
                                .setLanguage("en")
                                .setLabel("Sidecar")
                                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                .build(),
                        ),
                    )
                    .build(),
            )
            exoPlayer.prepare()
            exoPlayer.play()
        }
        try {
            val reachedEnd = ended.await(30, TimeUnit.SECONDS)
            assertNull("Playback failed: ${failure.get()}", failure.get())
            assertTrue("Playback did not reach STATE_ENDED with the ASS sidecar", reachedEnd)
            assertTrue("No bitmap cue was delivered for the ASS sidecar", sawBitmapCue.get())
        } finally {
            instrumentation.runOnMainSync { player.get().release() }
            directory.deleteRecursively()
        }
    }

    /** A 16-bit mono PCM WAV file with 44.1 kHz silence. */
    private fun silentWav(durationMs: Int): ByteArray {
        val sampleRate = 44_100
        val samples = sampleRate * durationMs / 1_000
        val dataLength = samples * 2
        val buffer = ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataLength)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1) // PCM
        buffer.putShort(1) // mono
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray())
        buffer.putInt(dataLength)
        return buffer.array()
    }

    private companion object {
        const val SIDECAR_SCRIPT = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 384
            PlayResY: 288

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,sans-serif,24,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,Hello
        """
    }
}
