package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.CmcdConfiguration
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.util.ReleasableExecutor
import androidx.media3.extractor.text.SubtitleParser
import com.google.common.base.Supplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.Collections

/**
 * Kotlin's `Interface by delegate` forwards only the abstract members of the
 * interface. Members with a default body keep running on the wrapper. These
 * tests pin the forwarding that the library needs on top of that.
 */
@UnstableApi
class DelegationForwardingTest {

    /** Records every call and answers with zero values. */
    private class RecordingProxy<T>(interfaceClass: Class<T>) {
        val calls = Collections.synchronizedList(ArrayList<String>())
        val instance: T = Proxy.newProxyInstance(interfaceClass.classLoader, arrayOf(interfaceClass)) { _, method, _ ->
            if (method.name != "toString" && method.name != "hashCode") {
                calls.add(method.name)
            }
            when (method.returnType.name) {
                "boolean" -> true
                "int" -> 1
                "long" -> 1L
                "float" -> 1f
                else -> null
            }
        } as T

        fun received(name: String): Boolean = calls.contains(name)
    }

    // ------------------------------------------------------------------
    // ShapeAwareAudioSink: AudioSink.configure recursion crashed the player
    // with a StackOverflowError on the first FFmpeg audio buffer.
    // ------------------------------------------------------------------

    @Test
    fun audioSinkConfigureReachesTheDelegateInsteadOfRecursing() {
        val delegate = RecordingProxy(AudioSink::class.java)
        val sink = ShapeAwareAudioSink(delegate.instance)
        val format = Format.Builder().setSampleMimeType("audio/raw").setChannelCount(2).setSampleRate(48_000).build()

        sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        assertTrue(delegate.received("configure"))

        // The deprecated overload converts to an AudioSinkConfig. Inherited
        // as an interface default, the two overloads called each other.
        sink.configure(format, 0, null)
        assertEquals(2, delegate.calls.count { it == "configure" })
    }

    @Test
    fun audioSinkDefaultMethodsReachTheDelegate() {
        val delegate = RecordingProxy(AudioSink::class.java)
        val sink = ShapeAwareAudioSink(delegate.instance)

        sink.setPlayerId(null)
        sink.setClock(Clock.DEFAULT)
        sink.setOutputStreamOffsetUs(1234L)
        sink.setPreferredDevice(null)
        sink.setVirtualDeviceId(7)
        sink.getFormatOffloadSupport(Format.Builder().build())
        sink.getAudioCapabilities()
        // Without forwarding, the AudioTrack of the real sink was never released.
        sink.release()

        for (name in listOf(
            "setPlayerId", "setClock", "setOutputStreamOffsetUs", "setPreferredDevice", "setVirtualDeviceId",
            "getFormatOffloadSupport", "getAudioCapabilities", "release",
        )) {
            assertTrue("$name did not reach the delegate", delegate.received(name))
        }
    }

    @Test
    fun noAudioSinkMethodRunsAnInterfaceDefaultBodyOnTheWrapper() {
        // Every method declared by AudioSink must resolve to a class override
        // on ShapeAwareAudioSink, never to AudioSink's own default body. A
        // Media3 upgrade that adds a new default method fails here.
        val wrapperClass = ShapeAwareAudioSink(RecordingProxy(AudioSink::class.java).instance).javaClass
        for (method in AudioSink::class.java.declaredMethods) {
            if (method.isSynthetic) continue
            val resolved = wrapperClass.getMethod(method.name, *method.parameterTypes)
            assertNotEquals(
                "${method.name} is inherited from the AudioSink interface",
                AudioSink::class.java,
                resolved.declaringClass,
            )
        }
    }

    @Test
    fun audioSinkHandleBufferNotifiesBeforeTheDelegateWrites() {
        val delegate = RecordingProxy(AudioSink::class.java)
        val sink = ShapeAwareAudioSink(delegate.instance)
        val order = ArrayList<String>()
        sink.onBeforeHandleBuffer = { order.add("hook") }

        sink.handleBuffer(ByteBuffer.allocate(8), 0, 1)

        assertEquals(listOf("hook"), order)
        assertTrue(delegate.received("handleBuffer"))
    }

    // ------------------------------------------------------------------
    // FfmpegMediaSourceFactory: MediaSource.Factory default methods were
    // silently dropped (subtitle parser factory, CMCD, download executor).
    // ------------------------------------------------------------------

    @Test
    fun mediaSourceFactoryDeclaresEveryInterfaceMethodItself() {
        // Every method of MediaSource.Factory must resolve to an override on
        // FfmpegMediaSourceFactory, never to the interface's default body,
        // which would return without reaching the delegate.
        val wrapperClass = FfmpegMediaSourceFactory(FakeDataSourceFactory()).javaClass
        for (method in MediaSource.Factory::class.java.declaredMethods) {
            if (method.isSynthetic) continue
            val resolved = wrapperClass.getMethod(method.name, *method.parameterTypes)
            assertNotEquals(
                "${method.name} is inherited from the MediaSource.Factory interface",
                MediaSource.Factory::class.java,
                resolved.declaringClass,
            )
        }
    }

    @Test
    fun mediaSourceFactorySettingsReturnTheFactoryItself() {
        val factory = FfmpegMediaSourceFactory(FakeDataSourceFactory())
        val returned = factory
            .setSubtitleParserFactory(SubtitleParser.Factory.UNSUPPORTED)
            .experimentalParseSubtitlesDuringExtraction(false)
            .experimentalSetCodecsToParseWithinGopSampleDependencies(0)
            .setDownloadExecutor(Supplier { FakeReleasableExecutor() })
            .setCmcdConfigurationFactory { CmcdConfiguration("session", null, object : CmcdConfiguration.RequestConfig {}) }
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy())
            .setDrmSessionManagerProvider(FakeDrmSessionManagerProvider())
        assertSame(factory, returned)
    }

    // ------------------------------------------------------------------
    // ModeAwareRenderer: the track selector's capability listener was set on
    // the wrapper and never on the renderer.
    // ------------------------------------------------------------------

    @Test
    fun modeAwareRendererForwardsCapabilityListenerToTheRenderer() {
        val capabilities = RecordingProxy(RendererCapabilities::class.java)
        val wrapped = ModeAwareRenderer(rendererWith(capabilities)) { true }

        wrapped.capabilities.setListener(RendererCapabilities.Listener { })
        wrapped.capabilities.clearListener()

        assertEquals(listOf("setListener", "clearListener"), capabilities.calls)
    }

    @Test
    fun modeAwareRendererStillReportsUnsupportedWhileDisabled() {
        val capabilities = RecordingProxy(RendererCapabilities::class.java)
        var enabled = false
        val wrapped = ModeAwareRenderer(rendererWith(capabilities)) { enabled }
        val format = Format.Builder().build()

        assertEquals(
            C.FORMAT_UNSUPPORTED_TYPE,
            RendererCapabilities.getFormatSupport(wrapped.capabilities.supportsFormat(format)),
        )
        assertFalse(capabilities.received("supportsFormat"))

        enabled = true
        wrapped.capabilities.supportsFormat(format)
        assertTrue(capabilities.received("supportsFormat"))
    }

    // ------------------------------------------------------------------

    private fun rendererWith(capabilities: RecordingProxy<RendererCapabilities>): Renderer =
        object : ForwardingRenderer(FakeVideoRenderer()) {
            override fun getCapabilities(): RendererCapabilities = capabilities.instance
        }

    private class FakeVideoRenderer : BaseRenderer(C.TRACK_TYPE_VIDEO) {
        override fun getName(): String = "FakeVideoRenderer"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun isReady(): Boolean = true
        override fun isEnded(): Boolean = true
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
    }

    private class FakeDataSourceFactory : DataSource.Factory {
        override fun createDataSource(): DataSource = throw UnsupportedOperationException("not used")
    }

    private class FakeReleasableExecutor : ReleasableExecutor {
        override fun execute(command: Runnable) = Unit
        override fun release() = Unit
    }

    private class FakeDrmSessionManagerProvider : DrmSessionManagerProvider {
        override fun get(mediaItem: MediaItem): DrmSessionManager = throw UnsupportedOperationException("not used")
    }
}
