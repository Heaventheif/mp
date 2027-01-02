# ARCHITECTURE — FS Media, ffmedia3 decoders variant

Snapshot after integrating FFMedia3 (phase 2027-01-02). Current status: REPORT.md; phase log: HISTORY.md.

## Project

FS MEDIA 1.8.4, an Android video/audio player (`app.player`, Kotlin, Jetpack Compose, AndroidX
Media3 1.11.1), minSdk 26, targetSdk 37. Toolchain: Gradle 9.9.4, AGP 9.5.3 (built-in Kotlin),
JDK 21, compileSdk 37 (minor 1), NDK 28.2.13676358 and CMake 3.22.1 for the one native module.

## Module graph

Layer direction is enforced by `tools/check_architecture.py` (`./gradlew checkArchitecture`).
A layer may depend only on the layers listed; the last column names exact exceptions.

| Layer | Modules | May depend on | Exceptions |
|---|---|---|---|
| core | model, common, android, database, design, ui | core | — |
| domain | library, playback, subtitles, settings (no Android plugin) | core, domain | — |
| data | library, online, prefs | core, domain, data | — |
| media | audio-dsp, subtitle, player-client, player | core, domain, media | :media:player → `:ffmedia3:*` |
| feature | player-video, player-audio, library, history, settings, about | core, domain | `:media:player-client` |
| app | :app | core, domain, data, media, feature | — |
| ffmedia3 (vendored) | ffmedia3-common, ffmedia3-extractor, ffmedia3-audio, ffmedia3-video | ffmedia3 only | — |

The `media:player` module owns playback: `PlayerFactory` builds the ExoPlayer (media sources,
renderers, load control), `PlayerEngineHost` owns the player and the fallback rebuilds,
`PlaybackFallbackCoordinator` schedules them. `app` wires the modules (`AppContainer`,
`PlaybackGraph`); `PlaybackService` (MediaSessionService) hosts the engine.

## The vendored library (D-1, D-2)

FFMedia3 0.2.0 (io.ffmedia3) is vendored as source under `ffmedia3/`: the four modules the
player needs — common (decoder modes, codec data, loader), extractor (FFmpeg demuxer fallback),
audio and video (FFmpeg decoders behind Media3 renderers) — with `native/` (C/C++/JNI, CMake),
`scripts/` (`fetch-native-sources.sh`, `build-native.sh`, `check-page-alignment.sh`), `docs/`,
`LICENSE`, `NOTICE` and the library's `README.md`.

Deliberate deviations from the upstream library:

* Each module's `build.gradle.kts` is rewritten for the app's toolchain: AGP 9 built-in
  Kotlin instead of the library's `build-logic` convention plugin (AGP 8.13 / Kotlin plugin),
  compileSdk 37 (minor 1), minSdk 26, Java 17 bytecode, no publishing, dependencies from the
  app's version catalog. The Kotlin/JNI sources are unmodified.
* Not vendored: `ffmedia3-all` (aggregate), `ffmedia3-ass` (libass), `ffmedia3-text`,
  `ffmedia3-media`, `ffmedia3-thumbnail`, `ffmedia3-bom`, `build-logic`, `tests/`, `verify/`,
  `.github/` and the Gradle files. Subtitles therefore keep Media3's parsers and the app's
  subtitle-delay logic; there is no libass rendering in this variant.
* The library's unit tests moved from `ffmedia3-*/src/test` to
  `Tests/tests/ffmedia3/<module>/src/test` (the project keeps no test sources outside `Tests/`).
* Versions follow the app's catalog (D-7): Media3 1.11.1 (the library pins 1.11.2),
  androidx.annotation 1.9.1, kotlinx-coroutines 1.11.0.

## Playback chain with FFMedia3 (D-3, D-4, D-5, D-6)

`PlayerFactory.create(context, subtitleFactory, pitchProcessor, log, preferFfmpegAudio,
preferFfmpegVideo, subtitleOffsetUs)`:

* Media sources: `DefaultMediaSourceFactory(LocalOnlyDataSource, FfmpegExtractorsFactory())`
  with the app's `SubtitleParser.Factory` (`setSubtitleParserFactory` forwards it to the
  extractors factory), `DefaultLoadErrorHandlingPolicy(3)` and subtitle parsing during
  extraction, as before. Media3's extractors keep first refusal; FFmpeg's demuxers read the
  containers they cannot sniff. `renderSsaAtDisplayTime` stays off (SSA keeps Media3's parser).
* Renderers: `PitchRenderersFactory : DefaultRenderersFactory` keeps its pitch `AudioSink` and
  wraps only the text renderers in `OffsetTextRenderer` (the subtitle delay; BUG-1 fix, D-10), and builds the decoders through the library's documented
  composition points `FfmpegAudioRenderers.build` / `FfmpegVideoRenderers.build`, with the
  platform renderers as the callback: `DecoderMode.AUTO` by default (platform first, FFmpeg
  fills the gaps), `PREFER_FFMPEG` for the track type whose flag is set. The aggregate
  `FfmpegRenderersFactory` is not used (it is final and would drop the pitch sink and text
  offset). `setEnableDecoderFallback(true)`, `EXTENSION_RENDERER_MODE_ON` (dav1d for AV1) and
  `forceEnableMediaCodecAsynchronousQueueing` are unchanged.
* Fallback: `PlaybackFallbackCoordinator` → `PlayerEngineHost.preferFfmpegFallback` rebuilds the
  player with `preferFfmpegAudio`/`preferFfmpegVideo` for the failing item. The gate is now per
  native library: `PlayerFactory.isFfmpegAudioAvailable()` (`FfmpegAudio.isAvailable`) and
  `isFfmpegVideoAvailable()` (`FfmpegVideo.isAvailable`); the former `isFfmpegAvailable()` is
  gone. Without the libraries both answer false and the chain goes on to the transcode path as
  before.
* The error attribution (`isVideoDecoderErrorAttribution`, `isAudioRelatedAttribution`) keeps
  working: FFMedia3's renderers are named `FfmpegVideoRenderer` / `FfmpegAudioRenderer`.

## Native libraries (D-8)

`libffmedia3_extractor.so`, `libffmedia3_audio.so` and `libffmedia3_video.so` are prebuilt by
`ffmedia3/scripts/build-native.sh` into `ffmedia3/ffmedia3-*/src/main/jniLibs/<abi>/` and are not
part of the source tree (git-ignored). Recipe used in README and CI:
`--features "extractor audio video" --with-dav1d` (libdav1d decodes AV1 inside FFmpeg, so the
PREFER path does not fall to FFmpeg's incomplete `av1` decoder) with the app's NDK
28.2.13676358. The script documents NDK r26+; NDK 28 was not exercised (ISSUES.md RISK-1).

## Standing requirements

From AGENT.md: tests only under `Tests/`; no APK/AAB build, signing or release step without
explicit authorization; the fixed report set under `documents/`; English comments and reports;
one heavy build at a time; dependency verification (`gradle/verification-metadata.xml`) stays
strict and covers every artifact this variant resolves.

## Decision log

| ID | Decision |
|---|---|
| D-1 | FFMedia3 vendored as four AGP-9 source modules under `ffmedia3/`; sources unmodified, build files rewritten, unit tests moved to `Tests/` |
| D-2 | Decoders and demuxer fallback only; no libass, media-info or thumbnail modules |
| D-3 | Renderers composed in `PitchRenderersFactory` through `FfmpegAudioRenderers`/`FfmpegVideoRenderers`; the aggregate factory is not used |
| D-4 | AUTO by default; PREFER_FFMPEG per track type on the existing rebuild fallback; runtime `DecoderModes` switching not adopted |
| D-5 | FFmpeg demuxer fallback through `FfmpegExtractorsFactory` inside the app's `DefaultMediaSourceFactory`; SSA stays with Media3's parser |
| D-6 | Per-library availability gates replace `isFfmpegAvailable()` |
| D-7 | Library versions pinned to the app's catalog; verification metadata unchanged |
| D-8 | Native build recipe and CI step; NDK 28.2.13676358 (app's), unverified |
| D-9 | FFmpeg LGPL-2.1 text in About, FFMedia3 Apache-2.0 entry, `ffmedia3/NOTICE` kept |
| D-10 | `OffsetTextRenderer` wraps text renderers only (BUG-1 fix), so the subtitle delay never reaches video or audio renderers, FFmpeg ones included |
