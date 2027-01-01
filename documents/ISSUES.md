# ISSUES — FS Media, nextffmpeg decoders variant

Unresolved items only, grouped by category and sorted by severity; deferred and accepted items
follow in their own table. Fields: component, exact path/symbol, evidence, severity (H/M/L),
cause, status, next action. Closed items are archived in HISTORY.md.

## ENV

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| ENV-1 | Build environment | No Android SDK, NDK, CMake, meson, ninja or full JDK in this sandbox. For the compile checks a platform 37.1 SDK and a JDK 21 were installed under `/tmp` (scratch only). | M | sandbox | OPEN (compile only) | Run `./gradlew nativeBuild -PnextffmpegProfile=full` and the device checks on a machine with NDK 28.2.13676358, CMake 3.22.1, `meson`/`ninja` (README). |
| ENV-2 | `gradle/verification-metadata.xml` | A `--refresh-dependencies` run fails verification for `org.jetbrains.kotlin.plugin.compose.gradle.plugin-2.3.21.pom`: recorded sha256 `35bbd365…`, the POM Maven Central serves today (JetBrains' Central cache and three mirrors agree) hashes `49e705db…`. Pre-existing, unrelated to this phase. | M | metadata recorded from a different copy of the file (e.g. the Plugin Portal) or stale | OPEN | Regenerate from a trusted repository (`./gradlew --write-verification-metadata sha256`) and review the diff. Compile checks here ran with `--dependency-verification=off` in scratch copies only; the delivered tree stays strict. |
| ENV-3 | Network | Maven Central and the Gradle Plugin Portal answer HTTP 429 to this sandbox; the project's `mirrors.local` mirrors (Aliyun, Tencent, Huawei) serve the artifacts. | L | rate limit on the sandbox address | OPEN | Compile checks used the mirrors; `mirrors.local` is never part of the delivered tree. |

## TEST

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| TEST-1 | `Tests/run-tests.py` | `Tests/README.md` describes the runner, the delivered source does not contain it (pre-existing). Without it the JVM tests of the package are not runnable as designed. | H | missing from the uploaded source | BLOCKED | Restore the runner from its origin. For this phase the 15 test sources of `Tests/tests/media/player` were compiled and the two decoder test classes run through a scratch overlay (the test-only dependencies added to the module in a scratch copy; VERIFICATION.md row 6); the other 12 classes and the moved library tests (`Tests/tests/nextffmpeg/core`) were not run. |

## NATIVE

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| NATIVE-1 | `nextffmpeg/native/ffmpeg/output/full/<abi>/`, `libnextffmpeg.so` | No FFmpeg library and no JNI bridge exists in the source tree (build outputs). Until `nativeBuild` ran, `FfmpegLibrary.isAvailable()` is false, both fallback gates are closed and the FFmpeg renderers report nothing as supported. | H (feature not active) | native build not run here (ENV-1) | OPEN | `ABIS=… ./gradlew nativeBuild -PnextffmpegProfile=full` (needs NDK 28.2.13676358, CMake 3.22.1, meson, ninja, pkg-config, make), then assemble; then `verification/check_pack_symbols.py`. |

## BUG

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| BUG-1 | `media/player/.../engine/PlayerFactory.kt` `PitchRenderersFactory.buildTextRenderers` (pre-existing) | Media3's `DefaultRenderersFactory.createRenderers` passes one list to `buildVideoRenderers`, `buildAudioRenderers` and `buildTextRenderers`; the override wrapped `for (i in out.indices)`, so every video and audio renderer was wrapped in `OffsetTextRenderer`, whose `render()` shifts `positionUs` by the subtitle delay (up to ±30 s) for those renderers too. Found by `FfmpegDecoderWiringTest`: the platform renderers were no longer `MediaCodec*Renderer` instances, so the ordering assertions failed. | H (a subtitle delay other than 0 also shifted the video/audio render position; the new FFmpeg renderers would have been hit as well) | off-by-oversight in the loop bounds | JVM VERIFIED (the fix wraps the renderers added by `super.buildTextRenderers` only; asserted by `FfmpegDecoderWiringTest`); the user-visible effect is a device matter | Device check: set a subtitle delay during video playback, expect subtitles to move and A/V to stay in sync (DEV-3). |

## DEV

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DEV-1 | `PlayerEngineHost.preferFfmpegFallback` / `PitchRenderersFactory.placeFfmpegRenderer` | Decoder failure → rebuild with the FFmpeg renderer first for that track type → FFmpeg decodes. Only compiled and unit-tested without the native library; real decoding needs a device and `libnextffmpeg.so`. | H | no device | OPEN | Device test: a 10-bit HEVC file on a device without Main 10, a DTS/TrueHD audio file, an AV1 file on the preferred path (libdav1d), and an item that leaves the fallback path (flags reset). |
| DEV-3 | `PitchRenderersFactory.buildTextRenderers` / `OffsetTextRenderer` | Subtitle delay changes while a video plays: subtitles move, video and audio renderers are not wrapped any more (BUG-1). | M | no device | OPEN | Device test: set ±2 s and ±30 s delays during playback and while paused; compare with the behaviour before the fix. |

## RISK

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| RISK-1 | `nextffmpeg/native/build.sh`, packs' CMake build | The recipe is documented for NDK 27.3.13750724; this tree pins the app's 28.2.13676358 (`ndk` in the catalog, read by `build.sh` and set on the packs). The `nativeBuild` task and the CMake step were configured but never executed here. | M | toolchain differs from the library's tested one | UNCONFIRMED | Run `nativeBuild` and an assemble with the app's NDK; run `verification/check_pack_symbols.py` on the profile output. |

## DOC

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DOC-1 | `nextffmpeg/` (licence) | The uploaded nextffmpeg source carries no `LICENSE` or `NOTICE` file and its README only refers to the component licences; the terms of the Kotlin/JNI wrapper itself are unknown. `THIRD_PARTY_NOTICES.md` says so. | M | upstream source | OPEN | Confirm the wrapper's licence from its origin before distributing an APK. |
| DOC-2 | `README.md` | Four `<img src="docs/screenshots/*.jpg">` refer to files that are not in the delivered source (pre-existing). | L | screenshots not uploaded | OPEN | Add `docs/screenshots/` or drop the links. |
| DOC-3 | `nextffmpeg/README.md` | Describes publishing coordinates, its own Gradle setup and the libass subtitle rendering that this variant does not route. | L | kept verbatim as the library's own documentation | ACCEPTED | ARCHITECTURE.md states what is vendored and what is not used; prune only if the copy is forked. |

## DEBT

| ID | Component / path | Evidence | Sev | Cause | Status | Next action |
|---|---|---|---|---|---|---|
| DEBT-1 | `media/player/.../service/TranscodeForegroundService.kt` | The Media3 Transformer keeps the platform decoders; nextffmpeg provides ExoPlayer renderers only, so the transcode path is unchanged. | L | scope | ACCEPTED | Revisit if a transformer decoder factory is added. |
| DEBT-2 | `:nextffmpeg:pack-full` | The full profile builds and ships `libass.so` and its fonts stack (FreeType, FriBidi, HarfBuzz), but nothing in this variant uses libass: the library's `FfmpegRenderersFactory`, `FfmpegMediaSourceFactory` and `FfmpegSubtitleParserFactory` are not wired, so ASS/SSA keep Media3's text parser. | L | decoders-only decision (D-3, D-4) | ACCEPTED | Either route the library's subtitle path (a product decision: ASS rendering changes) or depend on `pack-av1` to drop libass. |

## Deferred and accepted

| ID | Accepted by | Reason |
|---|---|---|
| DOC-3 | this phase | the library's README stays as shipped |
| DEBT-1 | this phase | outside the requested decoder wiring |
| DEBT-2 | this phase | subtitles keep their current behaviour (D-4) |
