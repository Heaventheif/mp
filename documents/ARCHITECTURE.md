# ARCHITECTURE — FS Media, nextffmpeg decoders variant

Snapshot after integrating nextffmpeg (phase 2027-01-02). Current status: REPORT.md; phase log: HISTORY.md.

## Project

FS MEDIA 1.8.4, an Android video/audio player (`app.player`, Kotlin, Jetpack Compose, AndroidX
Media3 1.11.1), minSdk 26, targetSdk 37. Toolchain: Gradle 9.9.4, AGP 9.5.3 (built-in Kotlin),
JDK 21, compileSdk 37 (minor 1), NDK 28.2.13676358 and CMake 3.22.1.

## Module graph

Layer direction is enforced by `tools/check_architecture.py` (`./gradlew checkArchitecture`).
A layer may depend only on the layers listed; the last column names exact exceptions.

| Layer | Modules | May depend on | Exceptions |
|---|---|---|---|
| core | model, common, android, database, design, ui | core | — |
| domain | library, playback, subtitles, settings (no Android plugin) | core, domain | — |
| data | library, online, prefs | core, domain, data | — |
| media | audio-dsp, subtitle, player-client, player | core, domain, media | :media:player → `:nextffmpeg:core` |
| feature | player-video, player-audio, library, history, settings, about | core, domain | `:media:player-client` |
| app | :app | core, domain, data, media, feature | :app → `:nextffmpeg:pack-full` |
| nextffmpeg (vendored) | core, pack-lite, pack-hevc, pack-av1, pack-full, pack-ass | nextffmpeg only | — |

The `media:player` module owns playback: `PlayerFactory` builds the ExoPlayer (media sources,
renderers, load control), `PlayerEngineHost` owns the player and the fallback rebuilds,
`PlaybackFallbackCoordinator` schedules them. `app` wires the modules and, as with the
dav1d decoder AAR, packages the native pack; `PlaybackService` (MediaSessionService) hosts
the engine.

## The vendored library (D-1, D-2)

nextffmpeg 0.1.0 (com.nextffmpeg) is vendored as source under `nextffmpeg/`: `core/` (the
Kotlin API and Media3 integration, the JNI C++ sources, `consumer-rules.pro`), the five packs
(`pack-lite`, `pack-hevc`, `pack-av1`, `pack-full`, `pack-ass`: one CMakeLists each), `native/`
(`build.sh`, `profiles/*.conf`) and `verification/` (Lean/Z3 verification and the JNI bridge it
shares with the packs), plus the library's `README.md`.

Deliberate deviations from the upstream library:

* Build files rewritten for the app: the `maven-publish` plugin, publishing blocks and the
  library's `nextffmpegVersion` property are dropped; compileSdk 37 (minor 1), minSdk 26,
  Java 17; dependencies from the app's version catalog (Media3 1.11.1 instead of 1.11.2,
  androidx.annotation 1.9.1); the packs look for their native libraries under
  `nextffmpeg/native/ffmpeg/output/<profile>/<abi>` of the app root. The Kotlin and C++
  sources are unmodified. `core` sets no `ndkVersion` (it has no native build).
* `native/build.sh` reads the NDK version from the app's `gradle/libs.versions.toml` (one
  level up) instead of the library's own catalog, which is not vendored (D-5).
* Not vendored: the library's Gradle wrapper, settings and root build files, `.github/`.
* The library's tests moved from `core/src/test` and `core/src/androidTest` to
  `Tests/tests/nextffmpeg/core/src/{test,androidTest}` (no test sources outside `Tests/`).
* Versions follow the app's catalog (D-7); the dependency verification metadata is unchanged.

## Playback chain with nextffmpeg (D-3, D-4, D-6)

`PlayerFactory.create(context, subtitleFactory, pitchProcessor, log, preferFfmpegAudio,
preferFfmpegVideo, subtitleOffsetUs)`:

* Media sources are unchanged: `DefaultMediaSourceFactory(LocalOnlyDataSource)` with the app's
  `OffsetSubtitleParserFactory`, `DefaultLoadErrorHandlingPolicy(3)` and subtitle parsing
  during extraction. Media3's extractors read every container; nextffmpeg adds decoders, not
  demuxers.
* Renderers: `PitchRenderersFactory : DefaultRenderersFactory` keeps its pitch `AudioSink` and
  wraps only the text renderers in `OffsetTextRenderer` (the subtitle delay; BUG-1 fix, D-10) and, after `super.buildAudioRenderers` /
  `buildVideoRenderers`, adds nextffmpeg's `FfmpegAudioRenderer(eventHandler, eventListener,
  audioSink)` and `FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener)`
  (the library's documented manual pattern): appended after the platform renderers
  (`EXTENSION_RENDERER_MODE_ON`, the library default), inserted before the first platform
  renderer of that track type when that track's `preferFfmpeg*` flag is set or the mode is
  PREFER, nothing under `EXTENSION_RENDERER_MODE_OFF`. The library's own
  `FfmpegRenderersFactory`, `FfmpegMediaSourceFactory`, `FfmpegSubtitleParserFactory` and
  `DecoderManager` are not used; the factory is final and would drop the pitch sink.
* Subtitles keep Media3's parsers (ASS/SSA as text) and the app's delay logic. `pack-full`
  ships libass, which nothing loads in this variant (ISSUES.md DEBT-2).
* Fallback: `PlaybackFallbackCoordinator` → `PlayerEngineHost.preferFfmpegFallback` rebuilds the
  player with `preferFfmpegAudio`/`preferFfmpegVideo`. The gate is `PlayerFactory.
  isFfmpegAudioAvailable()` / `isFfmpegVideoAvailable()` (both `FfmpegLibrary.isAvailable()`,
  one native library); the former `isFfmpegAvailable()` is gone. Without `libnextffmpeg.so`
  both answer false and the chain goes on to the transcode path as before.
* The error attribution keeps working: the renderers are named `FfmpegVideoRenderer` /
  `FfmpegAudioRenderer`.

## Native libraries (D-5, D-8)

`./gradlew nativeBuild -PnextffmpegProfile=full` (root `build.gradle.kts`, ported from the
library) runs `nextffmpeg/native/build.sh`, which builds FFmpeg 9.0.1, dav1d 1.5.1 and libass
0.17.5 for the ABIs of `ABIS` (default `arm64-v8a armeabi-v7a x86_64`) into
`nextffmpeg/native/ffmpeg/output/full/<abi>/`; the pack's CMake step then compiles
`libnextffmpeg.so` against them and the AAR packages both. The outputs are git-ignored and
not part of the source tree. Needs `meson`, `ninja`, `pkg-config`, `make` besides the NDK.
Only one main pack may be loaded at a time (same library names); `:app` depends on
`pack-full`. NDK 28.2.13676358 (the app's) replaces the library's 27.3; not exercised
(ISSUES.md RISK-1).

## Standing requirements

From AGENT.md: tests only under `Tests/`; no APK/AAB build, signing or release step without
explicit authorization; the fixed report set under `documents/`; English comments and reports;
one heavy build at a time; dependency verification (`gradle/verification-metadata.xml`) stays
strict and covers every artifact this variant resolves.

## Decision log

| ID | Decision |
|---|---|
| D-1 | nextffmpeg vendored as AGP-9 source modules under `nextffmpeg/` (core + all five packs); sources unmodified, build files rewritten, tests moved to `Tests/` |
| D-2 | `pack-full` (every decoder, dav1d) packaged by `:app`; `core` reaches the player through `:media:player` |
| D-3 | Renderers added in `PitchRenderersFactory` by the library's manual pattern; its own factories and `DecoderManager` are not used |
| D-4 | Platform renderers first; FFmpeg first for a track type only on the existing rebuild fallback; subtitles stay on Media3's parsers (libass unused) |
| D-5 | `nativeBuild` task ported to the app's root build; `build.sh` reads the app's NDK version |
| D-6 | Availability gates replace `isFfmpegAvailable()` |
| D-7 | Library versions pinned to the app's catalog; verification metadata unchanged |
| D-8 | CI step builds the full profile for arm64-v8a before the signed APK |
| D-9 | FFmpeg LGPL-2.1 text in About; the wrapper's licence is unknown (ISSUES.md DOC-1) |
| D-10 | `OffsetTextRenderer` wraps text renderers only (BUG-1 fix), so the subtitle delay never reaches video or audio renderers, FFmpeg ones included |
