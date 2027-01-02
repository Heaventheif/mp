# ISSUES — FS Media, ffmedia3 decoders variant

Unresolved items only, grouped by category and sorted by severity; deferred and accepted items
follow in their own table. Fields: component, exact path/symbol, evidence, severity (H/M/L),
cause, status, next action. Closed items are archived in HISTORY.md.

## ENV

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| ENV-1 | Build environment | No Android SDK, NDK, CMake, meson, ninja or full JDK in this sandbox. For the compile checks a platform 37.1 SDK and a JDK 21 were installed under `/tmp` (scratch only). | M | sandbox | OPEN (compile only) | Run the native build and device checks on a machine with NDK 28.2.13676358, CMake 3.22.1, `meson`/`ninja` (README). |
| ENV-2 | `gradle/verification-metadata.xml` | A `--refresh-dependencies` run fails verification for `org.jetbrains.kotlin.plugin.compose.gradle.plugin-2.3.21.pom`: recorded sha256 `35bbd365…`, the POM Maven Central serves today (JetBrains' Central cache and three mirrors agree) hashes `49e705db…`. Pre-existing, unrelated to this phase. | M | metadata recorded from a different copy of the file (e.g. the Plugin Portal) or stale | OPEN | Regenerate from a trusted repository (`./gradlew --write-verification-metadata sha256`) and review the diff. Compile checks here ran with `--dependency-verification=off` in scratch copies only; the delivered tree stays strict. |
| ENV-3 | Network | Maven Central and the Gradle Plugin Portal answer HTTP 429 to this sandbox; the project's `mirrors.local` mirrors (Aliyun, Tencent, Huawei) serve the artifacts. | L | rate limit on the sandbox address | OPEN | Compile checks used the mirrors; `mirrors.local` is never part of the delivered tree. |

## TEST

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| TEST-1 | `Tests/run-tests.py` | `Tests/README.md` describes the runner, the delivered source does not contain it (pre-existing). Without it the JVM tests of the package are not runnable as designed. | H | missing from the uploaded source | BLOCKED | Restore the runner from its origin. For this phase the 15 test sources of `Tests/tests/media/player` were compiled and the two decoder test classes run through a scratch overlay (`kotlinx-coroutines-test`, `media3-decoder-av1` and the Robolectric family added to the module in a scratch copy; VERIFICATION.md row 6); the other 12 classes were not run. |

## NATIVE

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| NATIVE-1 | `ffmedia3/ffmedia3-*/src/main/jniLibs/` | No `libffmedia3_extractor.so`, `libffmedia3_audio.so`, `libffmedia3_video.so` exists in the source tree (they are build outputs). Until they are built, `PlayerFactory.isFfmpegAudioAvailable()` and `isFfmpegVideoAvailable()` answer false and the fallback gates stay closed. | H (feature not active) | native build not run here (ENV-1) | OPEN | `ffmedia3/scripts/fetch-native-sources.sh` then `ffmedia3/scripts/build-native.sh --ndk "$ANDROID_HOME/ndk/28.2.13676358" --features "extractor audio video" --with-dav1d`; then `scripts/check-page-alignment.sh`. |

## BUG

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| BUG-1 | `media/player/.../engine/PlayerFactory.kt` `PitchRenderersFactory.buildTextRenderers` (pre-existing) | Media3's `DefaultRenderersFactory.createRenderers` passes one list to `buildVideoRenderers`, `buildAudioRenderers` and `buildTextRenderers`; the override wrapped `for (i in out.indices)`, so every video and audio renderer was wrapped in `OffsetTextRenderer`, whose `render()` shifts `positionUs` by the subtitle delay (up to ±30 s) for those renderers too. Found by `FfmpegDecoderWiringTest`: the platform renderers were no longer `MediaCodec*Renderer` instances. | H (a subtitle delay other than 0 also shifted the video/audio render position; the new FFmpeg renderers would have been hit as well) | off-by-oversight in the loop bounds | JVM VERIFIED (the fix wraps the renderers added by `super.buildTextRenderers` only; asserted by `FfmpegDecoderWiringTest`); the user-visible effect is a device matter | Device check: set a subtitle delay during video playback, expect subtitles to move and A/V to stay in sync (DEV-3). |

## DEV

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DEV-1 | `PlayerEngineHost.preferFfmpegFallback` / `PitchRenderersFactory` | Decoder failure → rebuild with `PREFER_FFMPEG` → FFmpeg decodes the track. Only compiled and unit-tested without native libraries; real decoding needs a device and jniLibs. | H | no device | OPEN | Device test: a 10-bit HEVC file on a device without Main 10, a DTS/TrueHD audio file, an AV1 file on the preferred path (libdav1d), and an item that leaves the fallback path (flags reset). |
| DEV-2 | `PlayerFactory.create` (`FfmpegExtractorsFactory`) | Containers Media3 cannot sniff (AVI, WMV, RealMedia…) are read by FFmpeg's demuxer. Not exercised on a device. | M | no device | OPEN | Device test with an AVI and an WMV file, with a seek. |
| DEV-3 | `PitchRenderersFactory.buildTextRenderers` / `OffsetTextRenderer` | Subtitle delay changes while a video plays: subtitles move, video and audio renderers are not wrapped any more (BUG-1). | M | no device | OPEN | Device test: set ±2 s and ±30 s delays during playback and while paused; compare with the behaviour before the fix. |

## RISK

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| RISK-1 | `ffmedia3/scripts/build-native.sh` | The recipe runs with NDK 28.2.13676358 (script documents r26+; the library's own CI uses 27.2.12479018) and `--features "extractor audio video" --with-dav1d`. Not executed here. | M | toolchain differs from the library's tested one | UNCONFIRMED | Run the native build with the app's NDK and check 16 KiB alignment; run the library's host tests if they are available. |

## DOC

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DOC-1 | `README.md` | Four `<img src="docs/screenshots/*.jpg">` refer to files that are not in the delivered source (pre-existing). | L | screenshots not uploaded | OPEN | Add `docs/screenshots/` or drop the links. |
| DOC-2 | `ffmedia3/README.md` | Describes the whole upstream library (aggregate module, libass, publishing, all ABIs) including what is not vendored here. | L | kept verbatim as the library's own documentation | ACCEPTED | ARCHITECTURE.md states the vendored subset; prune the README only if the library copy is forked. |

## DEBT

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DEBT-1 | `media/player/.../service/TranscodeForegroundService.kt` | The Media3 Transformer keeps the platform decoders; FFMedia3 provides ExoPlayer renderers only, so the transcode path is unchanged. | L | scope | ACCEPTED | Revisit if FFMedia3 offers a transformer decoder factory. |
| DEBT-2 | `PlayerEngineHost.rebuildPlayer` | A decoder switch rebuilds the player (snapshot and restore); FFMedia3's runtime `DecoderModes` could switch in place. | L | keeps the established rebuild mechanism | ACCEPTED | Separate change unit if the rebuild cost ever shows. |

## Deferred and accepted

| ID | Accepted by | Reason |
|---|---|---|
| DOC-2 | this phase | the library's README stays as shipped |
| DEBT-1 | this phase | outside the requested decoder wiring |
| DEBT-2 | this phase | existing fallback design is preserved |
