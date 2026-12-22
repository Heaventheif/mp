package app.player.playback.engine

import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream

@UnstableApi
internal class OffsetTextRenderer(
    private val inner: Renderer,

    private val offsetProvider: () -> Long
) : Renderer {

    private val offsetUs: Long get() = offsetProvider()

    private fun forwarded(positionUs: Long): Long = positionUs - offsetUs

    override fun getName(): String = inner.name

    override fun getTrackType(): Int = inner.trackType

    override fun getCapabilities(): RendererCapabilities = inner.capabilities

    override fun init(index: Int, playerId: PlayerId, clock: Clock) =
        inner.init(index, playerId, clock)

    override fun getMediaClock(): MediaClock? = inner.mediaClock

    override fun getState(): Int = inner.state

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        streamResetPositionUs: Long,
        joining: Boolean,
        selecting: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) = inner.enable(
        configuration, formats, stream, streamResetPositionUs, joining,
        selecting, startPositionUs, offsetUs, mediaPeriodId
    )

    override fun start() = inner.start()

    override fun replaceStream(
        formats: Array<Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) = inner.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)

    override fun getStream(): SampleStream? = inner.stream

    override fun hasReadStreamToEnd(): Boolean = inner.hasReadStreamToEnd()

    override fun getReadingPositionUs(): Long = inner.readingPositionUs

    override fun setCurrentStreamFinal() = inner.setCurrentStreamFinal()

    override fun isCurrentStreamFinal(): Boolean = inner.isCurrentStreamFinal

    override fun maybeThrowStreamError() = inner.maybeThrowStreamError()

    override fun resetPosition(positionUs: Long, joining: Boolean) =
        inner.resetPosition(positionUs, joining)

    override fun setTimeline(timeline: Timeline) = inner.setTimeline(timeline)

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        inner.render(forwarded(positionUs), elapsedRealtimeUs)

    override fun isReady(): Boolean = inner.isReady

    override fun isEnded(): Boolean = inner.isEnded

    override fun stop() = inner.stop()

    override fun disable() = inner.disable()

    override fun reset() = inner.reset()

    override fun release() = inner.release()

    override fun handleMessage(what: Int, payload: Any?) = inner.handleMessage(what, payload)
}
