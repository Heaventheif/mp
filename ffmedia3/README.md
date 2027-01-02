# FFMedia3

**FFmpeg codecs for [Media3](https://developer.android.com/media/media3) / ExoPlayer on Android.**

FFMedia3 plugs FFmpeg's software decoders and demuxers into Media3 and renders ASS/SSA subtitles
with libass, so an existing player plays many more video, audio and subtitle formats without
changing how it is driven. It is designed as a drop-in for apps such as
[Next Player](https://github.com/anilbeesetti/nextplayer): swap the renderers factory and the media
source factory, keep everything else.

The library is split into modules, each with its own native library or none at all, so that a
project ships only what it uses (see [Modules](#modules)):

| Module | Artifact | Native library | What it adds |
| --- | --- | --- | --- |
| `ffmedia3-all` (aggregate) | `io.ffmedia3:ffmedia3` | the four below | everything of the modules below; the usual choice |
| `ffmedia3-common` | `io.ffmedia3:ffmedia3-common` | — | `DecoderMode`/`DecoderModes`, codec-specific data conversion, the shared FFmpeg error constants and the native library loader |
| `ffmedia3-text` | `io.ffmedia3:ffmedia3-text` | — | the text renderer interfaces (`TextRendererFactory`, `SsaTextRenderer`), `SubtitleTiming` |
| `ffmedia3-extractor` | `io.ffmedia3:ffmedia3-extractor` | `libffmedia3_extractor.so` | containers Media3 does not read (demuxers, parsers, the bitmap subtitle decoders), the `Demuxer` API |
| `ffmedia3-media` | `io.ffmedia3:ffmedia3-media` | — | `MediaInfoReader`: information, attachments, cover art |
| `ffmedia3-thumbnail` | `io.ffmedia3:ffmedia3-thumbnail` | — | frames as bitmaps (`thumbnail`, `thumbnails`); brings the extractor and the video decoders |
| `ffmedia3-audio` | `io.ffmedia3:ffmedia3-audio` | `libffmedia3_audio.so` | FFmpeg audio decoders behind a Media3 renderer |
| `ffmedia3-video` | `io.ffmedia3:ffmedia3-video` | `libffmedia3_video.so` | FFmpeg video decoders behind a Media3 renderer (OpenGL ES), one-shot frame decoding |
| `ffmedia3-ass` | `io.ffmedia3:ffmedia3-ass` | `libffmedia3_ass.so` | libass rendering of ASS/SSA with fonts, colours, outlines, positioning, karaoke |

## Quick start

```kotlin
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import io.ffmedia3.FfmpegMediaSources
import io.ffmedia3.FfmpegRenderersFactory
import io.ffmedia3.ass.useLibassSubtitles
import io.ffmedia3.decoder.DecoderMode

@OptIn(UnstableApi::class)
fun createPlayer(context: Context): ExoPlayer {
    // Renderers: platform decoders first, FFmpeg fills the gaps; libass draws ASS/SSA.
    val renderersFactory = FfmpegRenderersFactory(context)
        .setAudioDecoderMode(DecoderMode.AUTO)
        .setVideoDecoderMode(DecoderMode.AUTO)
        .useLibassSubtitles(context)

    // Media sources: Media3's extractors first, FFmpeg's for containers they do not know.
    val mediaSourceFactory = FfmpegMediaSources.mediaSourceFactory(
        context,
        dataSourceFactory = DefaultDataSource.Factory(context),
        renderSsaAtDisplayTime = true, // required for libass
    )

    return ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(mediaSourceFactory)
        .build()
}
```

Or in one call:

```kotlin
import io.ffmedia3.ass.LibassTextRendererFactory

val player = FfmpegMediaSources.exoPlayerBuilder(
    context,
    dataSourceFactory = DefaultDataSource.Factory(context),
    textRendererFactory = LibassTextRendererFactory(context),
).build()
```

Playing an item is unchanged: `player.setMediaItem(MediaItem.fromUri(uri)); player.prepare()`.

### Next Player

Next Player builds its `ExoPlayer` with `DefaultRenderersFactory` and a
`DefaultMediaSourceFactory`. Replace both:

```kotlin
val renderersFactory = FfmpegRenderersFactory(context)
    .setAudioDecoderMode(DecoderMode.AUTO)
    .setVideoDecoderMode(DecoderMode.AUTO)
    .useLibassSubtitles(context)

val mediaSourceFactory = FfmpegMediaSources.mediaSourceFactory(
    context, dataSourceFactory, renderSsaAtDisplayTime = true,
)

val player = ExoPlayer.Builder(context, renderersFactory)
    .setMediaSourceFactory(mediaSourceFactory)
    .build()
```

The player's track selection, `MediaItem` handling, session and UI code stay as they are. FFmpeg
decoders appear to Media3 like any other decoder, so track selection and `DecoderCounters` work
as usual; software-decoded video is drawn to the player's `Surface` through an OpenGL ES 3 path.

## Modules

Each feature is a Gradle module that ships its own native library, or none:

```
io.ffmedia3:ffmedia3  (the aggregate: all of the modules below)
      │
      ├── ffmedia3-ass ────────────────┐
      ├── ffmedia3-audio ──┐           ├── ffmedia3-text ──┐
      ├── ffmedia3-video ──┤           │                   ├── ffmedia3-common (no native code, no ExoPlayer)
      │                    └───────────┼───────────────────┘
      └── ffmedia3-thumbnail ── ffmedia3-media ── ffmedia3-extractor ──┘
```

| Dependency on | brings |
| --- | --- |
| `ffmedia3-common` | Media3's `media3-common` only: no player, no native code |
| `ffmedia3-text` | `ffmedia3-common` + ExoPlayer (the text renderers are its renderers) |
| `ffmedia3-extractor` | `ffmedia3-common`, Media3's extractor and data source + `libffmedia3_extractor.so` (FFmpeg: demuxers, parsers, bitstream filters, `dvdsub`, `xsub`) |
| `ffmedia3-media` | the extractor module (it reads files through the `Demuxer`) |
| `ffmedia3-thumbnail` | the extractor, media and video modules |
| `ffmedia3-audio` | `ffmedia3-common`, ExoPlayer + `libffmedia3_audio.so` (FFmpeg: audio decoders, swresample) |
| `ffmedia3-video` | `ffmedia3-common`, ExoPlayer + `libffmedia3_video.so` (FFmpeg: video decoders, swscale) |
| `ffmedia3-ass` | `ffmedia3-common`, `ffmedia3-text` + `libffmedia3_ass.so` (libass; no FFmpeg library at all) |

A project that plays audio through FFmpeg only, for instance, depends on
`io.ffmedia3:ffmedia3-audio` and ships `libffmedia3_audio.so` with FFmpeg's audio decoders — no
video decoder, no demuxer, no libass. Each library is loaded lazily and on its own: one that is
not packaged for the device's ABI (or fails to load) makes its feature report nothing as
supported, and the player goes on with Media3's own decoders and extractors.

### Using the modules separately

The aggregate's `FfmpegRenderersFactory` composes the feature modules; a project that takes a
subset composes them the same way in its own renderers factory:

```kotlin
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import io.ffmedia3.audio.FfmpegAudioRenderers
import io.ffmedia3.decoder.DecoderMode

val renderersFactory = object : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
        eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        FfmpegAudioRenderers.build(
            context, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
            mode = DecoderMode.AUTO,
        ) { platformRenderers ->
            super.buildAudioRenderers(
                context, extensionRendererMode, platformRenderers, enableDecoderFallback,
                audioSink, eventHandler, eventListener, out,
            )
        }
    }
}

// Media sources with the FFmpeg extractor alone:
val mediaSourceFactory = FfmpegExtractorsFactory().let { extractors ->
    DefaultMediaSourceFactory(context, extractors)
}
// Media information without any player:
val info = MediaInfoReader.open(context, uri).use { it.info }
// Thumbnails need the video decoders as well:
val frame = MediaInfoReader.open(context, uri).use { it.thumbnail(30_000) }
```

`FfmpegVideoRenderers.build` is the video counterpart (it also places the software renderer
before or after the platform ones according to the decoder mode). The query objects
`FfmpegExtractors`, `FfmpegAudio` and `FfmpegVideo` report what a build contains
(`isAvailable`, `availableAudioDecoders`, `ffmpegVersion`, ...); `FfmpegMedia3` in the aggregate
reports on all of them.

### Migrating from 0.1.x (the single `ffmedia3-core` module)

The aggregate keeps its artifact (`io.ffmedia3:ffmedia3`) and its entry points
(`FfmpegRenderersFactory`, `FfmpegMediaSources`, `FfmpegMedia3`, `useLibassSubtitles`). What
moved:

| Before | Now |
| --- | --- |
| `io.ffmedia3.DecoderMode`, `io.ffmedia3.DecoderModes` | `io.ffmedia3.decoder.DecoderMode`, `io.ffmedia3.decoder.DecoderModes` |
| `io.ffmedia3.CodecSpecificData` | `io.ffmedia3.decoder.CodecSpecificData` |
| `io.ffmedia3.text.*` | same package, now in its own module `ffmedia3-text` (`ffmedia3-common` no longer pulls in ExoPlayer) |
| `io.ffmedia3.decoder.DecoderModeMediaCodecSelector` | `io.ffmedia3.video.DecoderModeMediaCodecSelector` |
| `io.ffmedia3.extractor.EmbeddedFontConsumer` | `io.ffmedia3.common.EmbeddedFontConsumer` |
| `LibassSubtitleDecoderFactory.addEmbeddedFonts(context, uri)`, `LibassTextRendererFactory.addEmbeddedFonts` | extension functions `io.ffmedia3.addEmbeddedFonts` of the aggregate module (`io.ffmedia3:ffmedia3`); the libass module itself no longer depends on the extractor and media modules |
| `io.ffmedia3.extractor.*` | unchanged, now in `ffmedia3-extractor` |
| `io.ffmedia3.media.*` | unchanged, now in `ffmedia3-media` |
| `io.ffmedia3.decoder.FfmpegAudioRenderer`, `FfmpegAudioDecoder` | `io.ffmedia3.audio.*` |
| `io.ffmedia3.decoder.FfmpegVideoRenderer`, `FfmpegVideoDecoder` | `io.ffmedia3.video.*` |
| `io.ffmedia3.internal.FfmpegNative` | gone: each feature loads its own library (`FfmpegExtractors`, `FfmpegAudio`, `FfmpegVideo`) |
| `MediaInfoReader.thumbnail` / `thumbnails` (+ suspending) | same names, extensions in `io.ffmedia3.thumbnail` (module `ffmedia3-thumbnail`) |
| `MediaInfoReader.readEmbeddedFonts` | unchanged |

## What it supports

### Audio (software, through Media3's `AudioSink`)

Vorbis, Opus, FLAC, MP1/MP2/MP3, AAC and AAC-LATM, AC-3, E-AC-3, ALAC, WMA v1/v2/Pro, DTS,
TrueHD, MLP, AMR-NB/WB, GSM, Speex, Nellymoser, TwinVQ, Shorten, WavPack, Monkey's Audio, TAK,
Cook, RealAudio (Sipro, RA144), ATRAC1/3, QDM2, all common PCM variants and the usual ADPCM
codecs. (AC-4 files are demuxed, but FFmpeg has no AC-4 decoder: they play through a platform
decoder where the device has one.) Decoded to 16-bit PCM with FFmpeg's resampler; channel count and sample rate of the
input are preserved. `FfmpegRenderersFactory.setAudioPcmEncoding(C.ENCODING_PCM_FLOAT)` decodes to
32-bit float instead, which keeps the resolution of 24-bit and 32-bit sources (FLAC, TrueHD,
high-resolution PCM); the renderer only routes a format to FFmpeg when the device's audio sink
plays float output.

### Video (software, rendered through OpenGL ES to the player's surface)

H.264, HEVC (including Main 10 / 10-bit), VP8, VP9, AV1, MPEG-1/2/4, MSMPEG-4 v1–3, H.263,
FLV1/Sorenson Spark, Theora, WMV1/2/3, VC-1, RealVideo 1–4, MJPEG, DV, Indeo 3, Sorenson Video
1/3, VP3, HuffYUV, QuickTime RLE, Cinepak, H.266/VVC, PNG.

10-bit HEVC keeps its precision end to end: decoded frames never leave native memory, 8-bit
frames are uploaded to the GPU as `R8`/`RG8` textures and 9–16-bit frames as 16-bit textures,
and the fragment shader converts YUV to RGB with the frame's colour matrix, range and rotation.
HDR10 (PQ) and HLG are tone-mapped to SDR BT.709 on the GPU, with the BT.2020 gamut mapped to
BT.709. 8-bit 4:2:2 / 4:4:4 and other pixel formats are swizzled with FFmpeg's swscale before
upload.

The decoder accepts both H.264/HEVC packet flavours a Media3 player produces: Annex B
(MPEG-TS) and length-prefixed NAL units (MP4, Matroska), regardless of which flavour the
initialization data uses. Media3's Matroska extractor, for instance, hands out Annex B
initialization data with length-prefixed samples; the packet format is detected once per stream
and normalised before the data reaches FFmpeg (proved with CBMC and regression-tested for
HEVC 10-bit, HEVC 8-bit and H.264 — see `docs/verification.md`).

`DecoderMode.AUTO` decides hardware vs software from the stream's profile and level, which the
FFmpeg extractor reports (`hvc1.2.4.L120.B0` for HEVC Main 10, for example). Media3's own
extractors carry the same string for MP4/MKV/TS, and when a container omits it the renderer
derives it from the codec-specific data (hvcC/avcC/vpcC) so the platform decoder is only
preferred when it really supports the profile. Devices that still claim a profile they cannot
decode are covered by Media3's decoder fallback (enabled by `FfmpegMediaSources.exoPlayerBuilder`)
plus an app-level retry: the app can switch to `PREFER_FFMPEG` and resume when playback fails
with a decoding error.

After a seek or a stall the player only shows frames from the playback position on. Decoding
the frames before it is largely wasted when the decoder is catching up, so the renderer tells
the native decoder that position: frames no later frame is predicted from are not decoded at all
(FFmpeg's `AVDISCARD_NONREF`), and the reference frames later frames need are decoded but
released at once in the native layer instead of being handed to the renderer.

AV1 is decoded with libdav1d when the native libraries were built with
`scripts/build-native.sh --with-dav1d` (recommended; FFmpeg's own `av1` decoder is incomplete
upstream and is only the fallback). In `DecoderMode.AUTO`, a stream's `av1C` record is turned
into its codec string (`av01.P.LLT.DD`), so 8/10-bit Main-profile streams go to a hardware
decoder that advertises them and everything else (12-bit, High, Professional) goes to libdav1d.

### Containers (FFmpeg extractor, used when Media3's extractors cannot sniff the file)

MKV/WebM, MOV/MP4/M4A/3GP, AVI, ASF/WMV/WMA, FLV, MPEG-PS and MPEG-TS (and HLS segments), Ogg,
WAV, FLAC, AAC, AC-3/E-AC-3, MLP/TrueHD, MP3, MXF, Bink, CAF, WTV, DV, raw H.264/HEVC/VC-1,
AIFF, AU, AMR, APE, TTA, WavPack, MMF, GSM, Vivo, NUT, YUV4MPEG and more. Embedded cover art is
exposed for thumbnails.

### Subtitles

| Kind | Handling |
| --- | --- |
| SubRip, WebVTT, TTML, tx3g | Media3's own parsers (unchanged) |
| ASS / SSA | Rendered by libass (`ffmedia3-ass`): system fonts with per-glyph fallback, bold/italic, colours, outlines, shadows, blur, rotation, scaling, spacing, positioning (`\pos`, `\move`, alignment, margins), fades, clipping, karaoke and other animated tags (re-rendered every 100 ms by default) |
| PGS, DVB, VobSub (DVD) with its index file | Media3's bitmap subtitle parsers |
| VobSub without its index file, XSUB (DivX) | Decoded by FFmpeg (`dvdsub`, `xsub`) into bitmap cues while the file is read |

Media3's VobSub parser needs the palette of an index file and shows nothing without one. Where
there is none (an MPEG-PS stream, a Matroska track without the palette) FFmpeg decodes the
pictures with a stand-in palette instead, and it decodes the XSUB subtitles of DivX files, which
Media3 does not parse at all. `FfmpegExtractorsFactory` installs this for the tracks of its own
extractor and, through `setSubtitleParserFactory`, for Media3's; `FfmpegMediaSources` does so by
default. `setDecodeVobsubWithFfmpeg(true)` hands VobSub tracks with a palette to FFmpeg as well.
The pictures are scaled to the video frame the stream names (a PAL DVD frame when it names
none), and a `SubtitleTiming` cannot move them, as with every subtitle parsed while the file is
read.

Fonts attached to a Matroska file are passed to libass, so styles that use them render with
the right typeface. This is automatic when the file is read by the FFmpeg extractor and the
player was built with `FfmpegMediaSources.exoPlayerBuilder` and a `LibassTextRendererFactory`.
Media3's own Matroska extractor does not hand out attachments, so for it read them once per
item, off the playback thread:

```kotlin
val libass = LibassTextRendererFactory(context)                  // also passed to the renderers factory
libass.addEmbeddedFonts(context, uri)                            // io.ffmedia3.addEmbeddedFonts, in io.ffmedia3:ffmedia3
```

Without `ffmedia3-ass`, ASS/SSA still play as plain text through Media3's parser.

### Media information and thumbnails

`MediaInfoReader` (module `ffmedia3-media`) opens a file, `Uri` or `DataSource` once and then
serves metadata, attachments and cover art without re-opening or re-probing the source. The
thumbnail functions are extensions of the `ffmedia3-thumbnail` module, which adds the video
decoders:

```kotlin
MediaInfoReader.open(context, uri).use { reader ->
    val info = reader.info                     // container, duration, bitrate, tags, streams, chapters
    info.chapters                              // List<MediaChapter>: title, startMs, endMs
    reader.attachments()                       // attached files (fonts, covers), or emptyList()
    val cover = reader.albumArt()              // embedded cover, or null
    val frame = reader.thumbnail(30_000)       // frame at 30 s (accurate seek)
    val strip = reader.thumbnails(longArrayOf(0, 10_000, 20_000, 30_000))
}
```

Thumbnail times count from the first frame of the video, not from the start of the file, so a
file whose video begins later (a delayed track) yields the frame at the time asked for. With
accurate seeking (the default) the frame returned is the first one presented at or after the
requested time, or the last frame before it when the track ends earlier. Without it, the key
frame the seek landed on is returned, which is much faster.

A thumbnail is read by the two native features together: the extractor's library seeks the video
track and hands out its packets, the video library decodes them (without frame threading, so the
first frame is ready at once) and scales the frame into a bitmap. `Thumbnailer.open(demuxer)`
does the same for a `Demuxer` the app holds itself, and `FfmpegFrameDecoder` (module
`ffmedia3-video`) decodes single frames for any other purpose.

`thumbnailSuspending`/`thumbnailsSuspending`/`albumArtSuspending` are `suspend` variants for
coroutines. `ThumbnailConfig` controls the maximum size and whether the seek is frame-accurate.
`MediaInfoReader.readEmbeddedFonts(context, uri)` returns only the fonts attached to a file.

Files attached to a container are read through the FFmpeg extractor only up to 16 MiB each and
64 MiB in all per file; a larger one is left out (a font never needs that much, and a damaged
file must not take all the memory). Attachments of containers Media3's own extractors read
(Matroska among them) are not subject to this, as they do not pass through that path.

## Decoder modes

`DecoderMode` is set per track type on `FfmpegRenderersFactory`:

* `AUTO` (default) – platform decoders are used whenever they support the format's profile and
  level (derived from the codec-specific data when the container does not report it); FFmpeg
  handles what the device cannot. Hardware acceleration and battery life are preserved for
  H.264/AAC and friends. Note that a device may still advertise a profile it fails to decode at
  runtime — combine with Media3's decoder fallback (`setEnableDecoderFallback`) and an app-level
  retry with `PREFER_FFMPEG` for full coverage; `FfmpegMediaSources.exoPlayerBuilder` does both.
* `PREFER_FFMPEG` – FFmpeg decodes everything it supports. Useful for consistent behaviour across
  devices or to bypass broken OEM decoders; video decoding runs on the CPU.
* `OFF` – no FFmpeg decoders; the extractor and media-info features remain available.

The modes can also be changed while the player runs. Give the renderers factory a `DecoderModes`
object and change it; the current item is prepared again where it is, from the same position:

```kotlin
val modes = DecoderModes()
val player = ExoPlayer.Builder(context, FfmpegRenderersFactory(context).setDecoderModes(modes)).build()
// Later, on the player's application thread:
modes.video = DecoderMode.PREFER_FFMPEG
modes.applyTo(player)
```

## Subtitle timing

`SubtitleTiming` moves the subtitles of a text renderer against the video while it plays, for a
track authored for another cut of the film or running at another speed:

```kotlin
val timing = SubtitleTiming(delayUs = 500_000L, speed = 1.002f)   // half a second later, PAL speed-up
val player = FfmpegMediaSources.exoPlayerBuilder(
    context,
    textRendererFactory = LibassTextRendererFactory(context, config = config, subtitleTiming = timing),
).build()
// Later, from any thread:
timing.delayUs = -200_000L
```

The timing applies to every subtitle the renderer decodes itself — ASS/SSA through libass or
through `SsaTextRendererFactory`, and the text formats Media3 parses at that point — from its
next rendering on. Subtitles parsed while the file is read cannot be moved, so
`exoPlayerBuilder` switches that off for such a renderer (they are decoded in the renderer
instead). As a consequence a player with a timing does not show the bitmap subtitles that only
FFmpeg decodes while reading (XSUB, VobSub without a palette, see above): use a text renderer
factory without a timing for such files.

## Customising libass

```kotlin
val config = LibassConfig(
    extraFontsDirectory = File(filesDir, "fonts").absolutePath, // fonts bundled with the app
    languageTag = "zh-Hans-CN",   // which CJK font is used when a glyph is missing
    renderWidth = 1920,           // width of the canvas subtitles are rendered to
    animationStepMs = 100,        // re-render interval for \t, \move, karaoke, …
    cacheSize = 8,                // rendered subtitle states kept in memory
    videoAspectRatio = 16.0 / 9,  // shape of the video; see below
)
val renderersFactory = FfmpegRenderersFactory(context).useLibassSubtitles(context, config)
```

The player stretches every rendered subtitle bitmap to the video frame, so the canvas is given
the shape of the video to keep text undistorted. The ratio defaults to 16:9; for videos with
another shape update it from the player so that it follows the current item:

```kotlin
val textRendererFactory = LibassTextRendererFactory(context, config)
object : Player.Listener {
    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.height > 0) {
            textRendererFactory.videoAspectRatio =
                videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
        }
    }
}
```

Fonts are read from `/system/fonts`, `/product/fonts`, `/system_ext/fonts`, `/vendor/fonts`,
`/odm/fonts` and `/data/fonts/files` (downloadable fonts). Subtitle styles naming fonts the
device does not have (Arial, Times New Roman, …) are mapped to the device's sans-serif, serif or
monospace font, and characters missing from that font fall back per glyph to a font that has
them — CJK text to the Noto CJK face matching the device language, Arabic/Thai/Devanagari and so
on to the corresponding Noto font.

## Building

Requirements: Android SDK (compile SDK 36), Android NDK 27, CMake 3.22+, Python 3 with
`meson` and `ninja` (for FriBidi and libass), a JDK 17. The build itself runs on a JDK 17
(configured by the convention plugins as a Gradle toolchain, so the one running Gradle does not
have to be it); the *bytecode* the modules ship is Java 11 (Kotlin `jvmTarget` 11,
`sourceCompatibility`/`targetCompatibility` 11), so an app on a Java 11 runtime consumes them
as they are.

```bash
# 1. Download the pinned native sources (FFmpeg, libass, FreeType, HarfBuzz, FriBidi, libunibreak, dav1d)
scripts/fetch-native-sources.sh

# 2. Build the native libraries for all ABIs (≈ 20 min). Add --no-subtitles to skip libass,
#    and --with-dav1d to decode AV1 with libdav1d instead of FFmpeg's incomplete decoder.
scripts/build-native.sh --ndk "$ANDROID_HOME/ndk/27.2.12479018" --with-dav1d

# 3. Build the AARs (every module)
./gradlew assembleRelease
```

FFmpeg is built once per feature that needs it, each build containing only that feature's
components, and each native library links its own build: FFmpeg's set of decoders is fixed when
it is configured, so one library cannot leave decoders out of another's. The cost is that the
common parts of FFmpeg (`libavutil` and the core of `libavcodec`) are present once per library a
project ships. `--features "extractor audio"` builds a subset (default: all four libraries) and
`--no-subtitles` leaves out libass. The script writes `libffmedia3_<feature>.so` into
`ffmedia3-<feature>/src/main/jniLibs/<abi>/`, and the AARs package them; use
`--abis "arm64-v8a x86_64"` to build a subset. `scripts/build-native.sh --help` lists the options,
including `--ffmpeg-extra-configure` to add FFmpeg components (extend the component lists in the
script as well; `scripts/desktop-checks/ffmpeg_profiles_check.py` checks them against the FFmpeg
source). Every shared object is linked for 16 KiB memory pages (Android 15 and later devices with
such pages run 4 KiB-aligned libraries in a compatibility mode);
`scripts/check-page-alignment.sh` checks any ELF file for it.

The native core can be exercised on a desktop without a device. Build FFmpeg for the host,
then configure `native/ffmedia3` with CMake and `-DFFMEDIA3_BUILD_HOST_TESTS=ON
-DFFMEDIA3_HOST_FFMPEG_PREFIX=<host FFmpeg prefix>`; add
`-DFFMEDIA3_HOST_ASS_PREFIX=<prefix with a static libass and its libraries>
-DFFMEDIA3_LIBASS_SOURCE=<libass source directory>` for subtitle rendering, and
`-DFFMEDIA3_HOST_GL_TESTS=ON -DFFMEDIA3_HOST_GL_PREFIX=<prefix of EGL/GLESv2>` for the
renderer test (`-DFFMEDIA3_HOST_FFMPEG_PREFIX` and `-DFFMEDIA3_HOST_GL_PREFIX` may be the
desktop's `/usr`). The resulting `ffmedia3_host_test` binary has the commands `info`, `probe`,
`audio`, `video`, `thumb`, `cover`, `seek` and `ass` (see
`native/ffmedia3/host/host_test.cc`). `scripts/desktop-checks/cmake_host_check.sh` does this
build and runs both executables (it is part of `scripts/verify-all.sh`); the other host tests
compile the same sources with a command line of their own (`scripts/run_host_tests.sh`).
`scripts/check-jni.py` verifies that the JNI method tables match the compiled Kotlin classes.

## Using the AARs in an app

The release AARs are published with the Maven plugin under the artifact names of the module
table (`./gradlew publishToMavenLocal`, then add `mavenLocal()` to the app's repositories). The
AARs of the modules with native libraries include them for `arm64-v8a`, `armeabi-v7a`, `x86` and
`x86_64`; keep only the ABIs you need with `abiFilters`. `scripts/package.sh` collects them.

The versions of the modules are aligned by the bill of materials, so an app pins them with one
line and leaves the versions off:

```kotlin
dependencies {
    implementation(platform("io.ffmedia3:ffmedia3-bom:0.2.0"))
    implementation("io.ffmedia3:ffmedia3")       // or the modules it needs, without versions
    implementation("io.ffmedia3:ffmedia3-thumbnail")
}
```

### Build layout and CI

The shared shape of every module's build (SDK levels, Java/Kotlin targets, lint, publishing)
lives in the `build-logic` included build, applied as the `ffmedia3.android.library` convention
plugin; a module's own `build.gradle.kts` declares only its dependencies, and the Kotlin Android
plugin is applied in exactly one place (which is what keeps the tree ready for AGP 9's built-in
Kotlin). `ffmedia3-bom` is the one module without sources: it is a Gradle platform that exports
the version constraints of all published artifacts. Signing is configured: `publish` signs when
`signing.keyId`, `signing.password` and `signing.secretKeyRingFile` are given as Gradle
properties.

Every commit is checked by `.github/workflows/ci.yml`: the desktop checks (module compilation,
host tests, the GL renderer test, the formal models — none of them needs an SDK or a device),
the Gradle build with lint and unit tests, and the 16 KiB page alignment of the NDK-built
libraries.

## Verification

The native layer is checked beyond unit tests; see [docs/verification.md](docs/verification.md)
for the methods, properties and results:

* **CBMC** proves the frame handle table (every handle Java can present is bounds-checked,
  destroyed exactly once, and stale or forged handles are harmless) and the font cmap parser
  (every read of an untrusted font table stays inside the table) for all inputs up to a bound.
* **TLA+/TLC** proves the decoder lifecycle protocol between the playback thread, the decode
  thread and the native decoder: frames are destroyed exactly once and never referenced after
  destruction, and flush and release always complete — no deadlock — even when the output pool
  is exhausted and the renderer holds every buffer. Two more specifications cover the module
  split: `ThumbnailFrame` (the thumbnail reader answers with the frame of its contract, releases
  every frame it decoded exactly once and always finishes) and `FeatureSelection` (the module
  graph is acyclic, every decoder the code names is in the FFmpeg build of its library, what an
  app ships is closed under the dependencies, and a feature without its library falls back to
  the platform instead of failing). The latter is generated from the tree itself.
* **Z3** proves the arithmetic of the thumbnail scaler (`ffmedia3_scaled_picture_size`) for every
  input of its domain: no signed overflow; the result fits the box, has even edges of at least
  2 pixels, is never scaled up, comes within 2 pixels of the box when it was scaled, keeps the
  aspect ratio within rounding, and a larger box never gives a smaller picture. The proof
  reasons about each quotient of the code through its defining inequality, as a symbolic
  64-bit division is beyond the solvers. A differential test ties both models to the C function
  (20,000 random inputs, bit for bit), the proof rejects eight changes of its model and
  properties, and the host tests check the same properties on 621,264 inputs of the C function.
* **The module split is checked structurally**: every Gradle module is compiled on its own with
  only the dependencies it declares (`scripts/desktop-checks/modules_check.py`, which also runs
  its JUnit tests); each native library is linked on its own from only its own sources and
  FFmpeg libraries and exports nothing but `JNI_OnLoad` (`native_split_check.sh`); every JNI
  method table is compared with the Kotlin declarations of its module, including the class the
  library registers on and the library the class loads (`jni_table_check.py`); the consumer
  rules must keep every class and callback the native code reaches by name
  (`consumer_rules_check.py`); and the FFmpeg component lists of the build script are checked
  against the FFmpeg source (`ffmpeg_profiles_check.py`).
* The host test harness runs the real FFmpeg decoders and the real OpenGL ES 3 renderer under
  AddressSanitizer/LeakSanitizer, comparing the GPU output against a double-precision CPU model
  and against anchors derived from the ST 2084 and HLG definitions.
* `scripts/check-jni.py` checks the `RegisterNatives` tables against the Kotlin
  classes and every `Call*Method`/`CallStatic*Method` against the descriptor of its
  `GetMethodID`/`GetStaticMethodID` (a call with a missing argument reads a garbage value from
  the JVM's stack).
* `tests/` holds regression tests of the native fixes that run on a desktop with any FFmpeg
  development package (`scripts/run_host_tests.sh`), plus JUnit tests for the extractor reader,
  the codec data conversion and the subtitle sample parsing.
* `docs/review-loop.md` records a review-and-fix pass of 30 cycles over the whole library: what
  each cycle examined, what it changed and how that was verified.

## Limitations

* Video decoded by FFmpeg is software-decoded and has a higher CPU use than a platform decoder.
  HDR (PQ, HLG) is tone-mapped to SDR on the GPU; HDR output (an HDR display mode) is not
  supported on this path, and neither are Media3 `VideoEffect`s. Chroma is upsampled with
  bilinear filtering co-sited with the luma samples, which differs slightly from swscale at hard
  colour edges. `DecoderMode.AUTO` keeps the platform path for everything devices support.
* AV1 decoding uses FFmpeg's incomplete native `av1` decoder unless the native libraries were
  built with `--with-dav1d` (see above).
* The FFmpeg video renderer draws with OpenGL ES 3.0 into the player's surface; it does not
  support `SurfaceView`-less audio-only rendering tricks or Media3's `VideoFrameProcessor`.
* libass rendering needs Media3's *legacy* (render-time) subtitle decoding, enabled through the
  `TextRenderer` created by this library (`experimentalSetLegacyDecodingEnabled`). Media3 may
  remove that switch in a future release; until then the `ffmedia3-ass` module is pinned to the
  Media3 version in `gradle/libs.versions.toml`.
* Fonts attached to a container other than Matroska are only found when the FFmpeg extractor
  reads it. Fonts that are not attached to the file at all can be shipped with the app through
  `LibassConfig.extraFontsDirectory`.
* FFmpeg decodes bitmap subtitles only (VobSub, XSUB). Text subtitle codecs would need the
  timings FFmpeg's demuxers compute, and PGS and DVB are Media3's. Teletext is not supported.
* Changing the decoder modes while playing and moving subtitles with a `SubtitleTiming` have
  unit tests but have not been exercised on a device.
* DRM-protected content is not supported by the FFmpeg extractor.
* Each native library links its own FFmpeg build (see [Building](#building)), so a project that
  ships all of them carries the common parts of FFmpeg once per library. The libraries cannot
  share one FFmpeg build: its set of decoders is fixed when it is configured.
* The split has been verified on the desktop (each module compiled alone, each library linked
  alone, host tests on real FFmpeg libraries, the model checks above); it has not been built
  with the NDK or run on a device.

## Licences

The Kotlin/JNI wrapper is licensed under the Apache License 2.0 (`LICENSE`). The native side
links FFmpeg (LGPL-2.1-or-later), libass (ISC), FreeType (FTL/GPLv2), HarfBuzz (MIT-style),
FriBidi (LGPL-2.1-or-later) and libunibreak (libunibreak licence, zlib-like), and — when built
with `--with-dav1d` — libdav1d (BSD-2-Clause); see `NOTICE`.
Applications that ship FFMedia3 must comply with the LGPL (notably: allow relinking of the
library — the prebuilt `.so` files satisfy this — and keep the licence notices).
