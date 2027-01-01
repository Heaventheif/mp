# CHANGES — current phase: nextffmpeg decoders in FS Media

Phase 2027-01-02 against the uploaded source. File -> what changed; details in ARCHITECTURE.md.

| File | Change |
|---|---|
| `settings.gradle.kts` | includes `:nextffmpeg:core` and `:nextffmpeg:pack-lite`, `pack-hevc`, `pack-av1`, `pack-full`, `pack-ass` |
| `gradle/libs.versions.toml` | adds `androidxAnnotation` 1.9.1, `ndk` 28.2.13676358, `cmake` 3.22.1; libraries `androidx-annotation`, `media3-datasource` (the app's Media3 line) |
| `media/player/build.gradle.kts` | depends on `:nextffmpeg:core` |
| `app/build.gradle.kts` | depends on `:nextffmpeg:pack-full` (packages the native libraries, like the dav1d AAR) |
| `build.gradle.kts` | `nativeBuild` task (runs `nextffmpeg/native/build.sh` for one profile) |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerFactory.kt` | media sources unchanged; `PitchRenderersFactory` adds `FfmpegAudioRenderer` / `FfmpegVideoRenderer` after `super` (ON: appended; preferred track type or PREFER: first; OFF: none); gates `isFfmpegAudioAvailable()` / `isFfmpegVideoAvailable()` replace `isFfmpegAvailable()` |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerFactory.kt` (`PitchRenderersFactory.buildTextRenderers`) | pre-existing BUG-1 fix: `OffsetTextRenderer` wraps only the text renderers `super.buildTextRenderers` adds (it used to wrap the video and audio renderers of Media3's shared list) |
| `media/player/src/main/kotlin/app/player/playback/engine/PlayerEngineHost.kt` | `preferFfmpegFallback` takes `decoderAvailable`, one gate per track type |
| `tools/check_architecture.py` | new `nextffmpeg` layer; `:media:player` may depend on `:nextffmpeg:core`, `:app` on `:nextffmpeg:pack-full` |
| `.gitignore` | `nextffmpeg/native/ffmpeg/{sources,build,output}/` |
| `.github/workflows/build.yml` | step "Build nextffmpeg native libraries (full profile, arm64-v8a)" before the signed release build |
| `README.md` | decoders note, `nativeBuild` step, project structure row |
| `THIRD_PARTY_NOTICES.md` | FFmpeg, nextffmpeg, libass family rows and section |
| `feature/about/src/main/kotlin/app/player/feature/about/AboutScreenContent.kt`, `feature/about/src/main/res/values/strings.xml`, `feature/about/src/main/res/values-en/strings.xml`, `feature/about/src/main/res/raw/lgpl21_ffmpeg_license.txt` | FFmpeg licence entry |
| `Tests/manifest.json` | hashes of the changed build files refreshed, vendored build files added, `packageVersion` 14, modules list |
| `Tests/README.md` | moved library tests, covered modules, missing-runner note |
| `Tests/tests/media/player/src/test/kotlin/app/player/playback/engine/FfmpegDecoderWiringTest.kt` | new: gates, renderer ordering per mode, names |
| `Tests/tests/nextffmpeg/core/src/test/...`, `Tests/tests/nextffmpeg/core/src/androidTest/...` | the library's unit and instrumented tests, moved from `core/src/test` and `core/src/androidTest` |
| `nextffmpeg/**` | vendored: `core`, five packs, `native/`, `verification/`, `README.md`; build files rewritten (no publishing, app catalog, library path under `nextffmpeg/native`, `minSdk` 26); `native/build.sh` reads the NDK version from the app's catalog; sources otherwise unmodified |
| `documents/REPORT.md`, `ARCHITECTURE.md`, `ISSUES.md`, `PITFALLS.md`, `VERIFICATION.md`, `CHANGES.md`, `HISTORY.md` | new report set (the source came without `documents/`) |
