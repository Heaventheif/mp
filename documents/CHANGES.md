# CHANGES — current phase: FFMedia3 decoders in FS Media

Phase 2027-01-02 against the uploaded source. File -> what changed; details in ARCHITECTURE.md.

| File | Change |
|---|---|
| `settings.gradle.kts` | includes `:ffmedia3:ffmedia3-common`, `:ffmedia3:ffmedia3-extractor`, `:ffmedia3:ffmedia3-audio`, `:ffmedia3:ffmedia3-video` |
| `gradle/libs.versions.toml` | adds `androidxAnnotation` 1.9.1, `androidx-annotation`, `media3-datasource` (the app's Media3 line) |
| `media/player/build.gradle.kts` | depends on `:ffmedia3:ffmedia3-extractor`, `:ffmedia3:ffmedia3-audio`, `:ffmedia3:ffmedia3-video` |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerFactory.kt` | media sources `DefaultMediaSourceFactory(LocalOnlyDataSource, FfmpegExtractorsFactory())`; `PitchRenderersFactory` composes `FfmpegAudioRenderers.build` / `FfmpegVideoRenderers.build` (AUTO, `PREFER_FFMPEG` for the preferred track type); gates `isFfmpegAudioAvailable()` / `isFfmpegVideoAvailable()` replace `isFfmpegAvailable()` |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerFactory.kt` (`PitchRenderersFactory.buildTextRenderers`) | pre-existing BUG-1 fix: `OffsetTextRenderer` wraps only the text renderers `super.buildTextRenderers` adds (it used to wrap the video and audio renderers of Media3's shared list) |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerEngineHost.kt` | `preferFfmpegFallback` takes `decoderAvailable`, one gate per track type |
| `tools/check_architecture.py` | new `ffmedia3` layer; `:media:player` may depend on the three ffmedia3 modules |
| `.gitignore` | `ffmedia3/native/sources/` and `ffmedia3/ffmedia3-*/src/main/jniLibs/` |
| `.github/workflows/build.yml` | step "Build FFMedia3 native libraries (arm64-v8a)" before the signed release build |
| `README.md` | decoders note, native build step, project structure row |
| `THIRD_PARTY_NOTICES.md` | FFmpeg (LGPL-2.1-or-later) and FFMedia3 (Apache-2.0) rows and section |
| `feature/about/src/main/kotlin/app/player/feature/about/AboutScreenContent.kt`, `feature/about/src/main/res/values/strings.xml`, `feature/about/src/main/res/values-en/strings.xml`, `feature/about/src/main/res/raw/lgpl21_ffmpeg_license.txt` | FFmpeg and FFMedia3 licence entries |
| `Tests/manifest.json` | hashes of the changed build files refreshed, vendored build files added, `packageVersion` 14, modules list |
| `Tests/README.md` | moved library tests, covered modules, missing-runner note |
| `Tests/tests/media/player/src/test/kotlin/app/player/playback/engine/FfmpegDecoderWiringTest.kt` | new: gates and platform-only renderers without the native libraries |
| `Tests/tests/ffmedia3/<module>/src/test/...` | the library's unit tests, moved from `ffmedia3-*/src/test` |
| `ffmedia3/**` | vendored: four modules (sources unmodified, `build.gradle.kts` rewritten for AGP 9), `native/`, `scripts/` (`build-native.sh`, `fetch-native-sources.sh`, `check-page-alignment.sh`), `docs/`, `LICENSE`, `NOTICE`, `README.md` |
| `documents/REPORT.md`, `ARCHITECTURE.md`, `ISSUES.md`, `PITFALLS.md`, `VERIFICATION.md`, `CHANGES.md`, `HISTORY.md` | new report set (the source came without `documents/`) |
