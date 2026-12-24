package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.decoder.av1.Libdav1dVideoRenderer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DEBT-6 CORRECTION (Phase 5): the original Phase 0 finding claimed
 * libdav1dJNI.so was "packaged but never loaded" because no project code
 * references Libdav1dVideoRenderer. That grep missed Media3 itself:
 * DefaultRenderersFactory.buildVideoRenderers registers
 * androidx.media3.decoder.av1.Libdav1dVideoRenderer via Class.forName
 * reflection whenever extensionRendererMode != OFF and the decoder-av1 AAR is
 * on the classpath — and :app has that dependency. So AV1 software decoding
 * was already active on arm64-v8a (where libdav1dJNI.so exists).
 *
 * These tests lock that behaviour in: registration, EXTENSION_RENDERER_MODE_ON
 * ordering (hardware MediaCodec AV1 preferred, dav1d as software fallback),
 * non-duplication, and renderer-name compatibility with the Phase 3 transcode
 * attribution (names containing "Video").
 *
 * On real devices: renderer construction and ordering are exercised here
 * (L2/Robolectric); actual AV1 decode via libdav1dJNI.so is NOT TESTED
 * (no device/emulator in this environment).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Dav1dRegistrationTest {

    /** No-op listener: the interface is a Java multi-method interface, so a dynamic proxy avoids stubbing ~25 methods. */
    @Suppress("UNCHECKED_CAST")
    private val noopListener: VideoRendererEventListener =
        java.lang.reflect.Proxy.newProxyInstance(
            VideoRendererEventListener::class.java.classLoader,
            arrayOf(VideoRendererEventListener::class.java)
        ) { _, _, _ -> null } as VideoRendererEventListener

    private fun buildVideoRenderers(extensionRendererMode: Int): ArrayList<Renderer> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val factory = PitchRenderersFactory(context, pitchProcessor = app.player.media.dsp.PitchShiftAudioProcessor())
        val out = ArrayList<Renderer>()
        factory.buildVideoRenderers(
            context,
            extensionRendererMode,
            MediaCodecSelector.DEFAULT,
            /* enableDecoderFallback = */ true,
            Handler(Looper.getMainLooper()),
            noopListener,
            /* allowedVideoJoiningTimeMs = */ 5000L,
            out
        )
        return out
    }

    @Test
    fun `extension mode ON - exactly one dav1d renderer registered reflectively`() {
        val out = buildVideoRenderers(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val dav1d = out.filterIsInstance<Libdav1dVideoRenderer>()
        assertEquals(
            "Media3 must register dav1d exactly once (no duplicate manual registration)",
            1,
            dav1d.size
        )
    }

    @Test
    fun `extension mode ON - dav1d ordered after all media codec video renderers`() {
        val out = buildVideoRenderers(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val dav1d = out.filterIsInstance<Libdav1dVideoRenderer>()
        assertTrue("dav1d renderer expected", dav1d.isNotEmpty())
        val lastCodecIndex = out.indexOfLast { it is MediaCodecVideoRenderer }
        val dav1dIndex = out.indexOf(dav1d[0])
        assertTrue(
            "EXTENSION_RENDERER_MODE_ON ordering: dav1d must come after all MediaCodec renderers " +
                "(lastCodec=$lastCodecIndex dav1d=$dav1dIndex)",
            dav1dIndex > lastCodecIndex && lastCodecIndex >= 0
        )
    }

    @Test
    fun `extension mode ON - media codec video renderers still built`() {
        val out = buildVideoRenderers(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        assertTrue(
            "default MediaCodec video renderers must remain",
            out.any { it is MediaCodecVideoRenderer }
        )
    }

    @Test
    fun `extension mode OFF - no dav1d renderer registered`() {
        val out = buildVideoRenderers(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        assertTrue(
            "EXTENSION_RENDERER_MODE_OFF must not register dav1d",
            out.none { it is Libdav1dVideoRenderer }
        )
    }

    @Test
    fun `dav1d renderer name is attribution compatible`() {
        // Phase 3 transcode attribution classifies renderer names containing
        // "Video" as video-renderer failures; the dav1d name must not regress it.
        val out = buildVideoRenderers(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val dav1d = out.filterIsInstance<Libdav1dVideoRenderer>().single()
        assertEquals("Libdav1dVideoRenderer", dav1d.name)
    }
}
