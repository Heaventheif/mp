package dev.nextplayer.ffmpeg

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.upstream.CmcdConfiguration
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.util.ReleasableExecutor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import com.google.common.base.Supplier

/**
 * Media source factory wired for FFmpeg subtitles and containers.
 *
 * It keeps Media3's normal media source behavior, and supplies
 * [FfmpegSubtitleParserFactory] so embedded ASS/SSA tracks and ASS/SSA sidecar
 * subtitles are rendered with libass. Other subtitle types keep Media3's
 * parser. Subtitle parsing during extraction is enabled, which is the path
 * that lets the parser factory apply to embedded tracks as well as sidecars.
 *
 * Progressive items are read by [FfmpegExtractorsFactory]: Media3's own
 * extractors try the file first, and a container none of them can read is
 * demuxed by the FFmpeg demuxers of the loaded pack (AIFF, CAF, ASF, NUT, raw
 * DTS, GSM, WavPack, TrueAudio, IVF, Y4M, MXF, raw H.264/H.265 and others).
 * Pass [extractorsFactory] to change or disable that fallback.
 *
 * Complete ASS/SSA sidecar files are sent to [FfmpegAssRenderer] as one raw
 * script. That renderer rasterises only the frame at the current playback
 * time, so a file with thousands of events uses a small, fixed amount of
 * memory. Pair this factory with [FfmpegRenderersFactory].
 *
 * Settings made on this factory, such as the DRM session manager provider and
 * the load error handling policy, apply to every media source it creates,
 * including the primary source of an item with ASS sidecars.
 *
 * ```kotlin
 * val player = ExoPlayer.Builder(context, FfmpegRenderersFactory(context))
 *     .setMediaSourceFactory(FfmpegMediaSourceFactory(context))
 *     .build()
 * ```
 */
@UnstableApi
class FfmpegMediaSourceFactory internal constructor(
    private val dataSourceFactory: DataSource.Factory,
    // The single delegate behind the MediaSource.Factory interface. Settings
    // made through the interface and createMediaSource() must reach the same
    // instance, or they would be silently ignored for some items.
    private val delegate: DefaultMediaSourceFactory,
) : MediaSource.Factory by delegate {

    @Volatile
    private var loadErrorHandlingPolicy: LoadErrorHandlingPolicy? = null

    /** Creates the factory with the given data sources and the default FFmpeg extractors and subtitle parser. */
    @JvmOverloads
    constructor(
        dataSourceFactory: DataSource.Factory,
        extractorsFactory: ExtractorsFactory = FfmpegExtractorsFactory(),
        subtitleParserFactory: SubtitleParser.Factory = FfmpegSubtitleParserFactory(),
    ) : this(dataSourceFactory, createDelegate(dataSourceFactory, subtitleParserFactory, extractorsFactory))

    /** Creates the factory with a `DefaultDataSource` for [context]. */
    @JvmOverloads
    constructor(
        context: Context,
        dataSourceFactory: DataSource.Factory = DefaultDataSource.Factory(context),
        subtitleParserFactory: SubtitleParser.Factory = FfmpegSubtitleParserFactory(),
        extractorsFactory: ExtractorsFactory = FfmpegExtractorsFactory(),
    ) : this(dataSourceFactory, createDelegate(dataSourceFactory, subtitleParserFactory, extractorsFactory))

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
    ): MediaSource.Factory = apply {
        this.loadErrorHandlingPolicy = loadErrorHandlingPolicy
        delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
    }

    // Abstract in the interface, but the forwarding generated for `by`
    // returns the delegate. Every setter must return this factory, or a
    // chained createMediaSource() call would skip the ASS sidecar handling.
    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider,
    ): MediaSource.Factory = apply { delegate.setDrmSessionManagerProvider(drmSessionManagerProvider) }

    // Kotlin's `by` delegation forwards only the abstract members of an
    // interface. The members below have default bodies in MediaSource.Factory,
    // so without these overrides a call on this factory would return without
    // reaching the delegate, and the setting would be silently dropped.
    override fun setCmcdConfigurationFactory(cmcdConfigurationFactory: CmcdConfiguration.Factory): MediaSource.Factory =
        apply { delegate.setCmcdConfigurationFactory(cmcdConfigurationFactory) }

    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean): MediaSource.Factory =
        apply { delegate.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction) }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): MediaSource.Factory =
        apply { delegate.setSubtitleParserFactory(subtitleParserFactory) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): MediaSource.Factory =
        apply { delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs) }

    override fun setDownloadExecutor(downloadExecutor: Supplier<ReleasableExecutor>): MediaSource.Factory =
        apply { delegate.setDownloadExecutor(downloadExecutor) }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val configurations = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty()
        val assSidecars = if (FfmpegAss.isAvailable()) {
            configurations.filter { it.mimeType == MimeTypes.TEXT_SSA && !it.uri.toString().isEmpty() }
        } else {
            emptyList()
        }
        if (assSidecars.isEmpty()) return delegate.createMediaSource(mediaItem)

        val hasClipping = mediaItem.clippingConfiguration != MediaItem.ClippingConfiguration.UNSET
        val primaryItem = mediaItem.buildUpon()
            .setSubtitleConfigurations(configurations - assSidecars.toSet())
            .apply { if (hasClipping) setClippingConfiguration(MediaItem.ClippingConfiguration.UNSET) }
            .build()
        val sources = ArrayList<MediaSource>(1 + assSidecars.size)
        sources.add(delegate.createMediaSource(primaryItem))
        for (configuration in assSidecars) {
            sources.add(createAssSidecarSource(configuration))
        }
        val merged = if (sources.size == 1) sources[0] else MergingMediaSource(*sources.toTypedArray())
        return if (hasClipping) {
            ClippingMediaSource.Builder(merged)
                .setClippingConfiguration(mediaItem.clippingConfiguration)
                .build()
        } else {
            merged
        }
    }

    private fun createAssSidecarSource(configuration: MediaItem.SubtitleConfiguration): MediaSource {
        val format = Format.Builder()
            .setId(configuration.id)
            .setSampleMimeType(configuration.mimeType)
            .setLanguage(configuration.language)
            .setLabel(configuration.label)
            .setSelectionFlags(configuration.selectionFlags)
            .setRoleFlags(configuration.roleFlags)
            .setSubsampleOffsetUs(0)
            .build()
        val extractors = ExtractorsFactory { arrayOf(AssFileExtractor(format)) }
        val factory = ProgressiveMediaSource.Factory(dataSourceFactory, extractors)
        loadErrorHandlingPolicy?.let(factory::setLoadErrorHandlingPolicy)
        return factory.createMediaSource(MediaItem.fromUri(configuration.uri as Uri))
    }
}

private fun createDelegate(
    dataSourceFactory: DataSource.Factory,
    subtitleParserFactory: SubtitleParser.Factory,
    extractorsFactory: ExtractorsFactory,
): DefaultMediaSourceFactory {
    return DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory, subtitleParserFactory)
        .experimentalParseSubtitlesDuringExtraction(true)
}
