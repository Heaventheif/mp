# PITFALLS — reminders for future work

Recurring mistakes and the invariants earlier fixes established, each with its guard.

## Vendored decoder library (ffmedia3)

- **Versions come from the app's catalog.** The vendored modules resolve Media3 1.11.1,
  androidx.annotation 1.9.1 and the app's coroutines through `gradle/libs.versions.toml`
  (ARCHITECTURE.md D-7). Guard: do not add library-pinned versions; every new external artifact
  would need an entry in `gradle/verification-metadata.xml` (`--write-verification-metadata`).
- **No test sources outside `Tests/`.** The library's own unit tests live under
  `Tests/tests/ffmedia3/...`. Guard: `unzip -l` / `find` for `src/test` or `src/androidTest` before
  packaging (scripts/package_variant.py checks it).
- **Compose, do not subclass, the library's factories.** ffmedia3's `FfmpegRenderersFactory` is final
  and would drop the pitch `AudioSink` and the `OffsetTextRenderer` delay; the renderers are added
  in `PitchRenderersFactory` (`FfmpegAudioRenderers.build` / `FfmpegVideoRenderers.build`). Guard: `FfmpegDecoderWiringTest` and
  `Dav1dRegistrationTest` cover the ordering.
- **One gate per native library.** `PlayerEngineHost.preferFfmpegFallback` asks
  `PlayerFactory.isFfmpegAudioAvailable()` or `isFfmpegVideoAvailable()`; the single
  `isFfmpegAvailable()` no longer exists. Guard: compile error if the old name is used.
- **Native libraries are not in the source tree.** Until `ffmedia3/scripts/build-native.sh` has run,
  the gates answer false and the app plays with the platform decoders only. Guard: check
  `ffmedia3` jniLibs/output presence before debugging "FFmpeg not used".
- **Media3's `build*Renderers` methods share one list.** A `buildTextRenderers` override that
  wraps `out` by index wraps the video and audio renderers already in it (BUG-1). Guard: wrap
  from `out.size` as it was before `super`, and keep the `FfmpegDecoderWiringTest` assertion that
  no non-text renderer is an `OffsetTextRenderer`.
- **Renderer names are a contract.** `PlaybackFallbackCoordinator` attributes errors by renderer
  name (`FfmpegVideoRenderer`, `FfmpegAudioRenderer`); do not rename. Guard:
  `FfmpegDecoderWiringTest` asserts the names in the nextffmpeg variant only; here the names are asserted in the library's own `FfmpegVideoRendererTest`.

## Build environment

- **Maven Central rate-limits this sandbox (HTTP 429).** Use the project's `mirrors.local`
  switch (aliyun, Tencent, Huawei) for a compile; the delivered tree never contains that file.
- **Strict dependency verification can reject mirror-served metadata** (ISSUES.md ENV-2):
  `--ignore-dependency-verification` only in a scratch copy, never in a delivered build.
- **One heavy Gradle build at a time**, `--no-daemon`, and stop the daemon afterwards
  (`./gradlew --stop`); the cold build in this sandbox takes many minutes for the first
  configuration alone.
- **No APK/AAB builds, signing or release steps without explicit authorization** (AGENT.md,
  final rules 1 and 2). `compileDebugKotlin` of the changed modules is the allowed level.
