# VERIFICATION — FS Media, nextffmpeg decoders variant

Verification matrix (exact command, level L0–L5, result, environment, date) and the environment
log. Levels: L0 source review, L1 static checks, L2 JVM / compilation, L3 instrumentation,
L4 device, L5 release. Rows of this phase first; failures and not-run rows are kept.

## Environment log (2027-01-02)

| Item | Value |
|---|---|
| Machine | Linux x86_64 sandbox, 2 vCPU, 8.1 GB RAM, ~7 GB free disk |
| Java | system `/usr/lib/jvm/java-21-openjdk-amd64` is a JRE (no `javac`); Temurin OpenJDK 21.0.13.1 (full JDK) downloaded to `/tmp/jdk21` (api.adoptium.net) for the Gradle toolchain |
| Android SDK | cmdline-tools 11076708, `platforms;android-37.1`, `build-tools;37.0.0`, `platform-tools` installed with sdkmanager under `/tmp/android-sdk` (dl.google.com); licenses accepted |
| Gradle | 9.9.4 through the project wrapper (services.gradle.org); AGP 9.5.3, built-in Kotlin |
| NDK / CMake / meson / ninja | not available; no native library was built |
| Network | dl.google.org, maven.aliyun.com, mirrors.cloud.tencent.com, repo.huaweicloud.com, cache-redirector.jetbrains.com, raw.githubusercontent.com reachable; repo.maven.apache.org and plugins.gradle.org answer HTTP 429 |
| Scratch deviations | compile/test runs happened in a scratch copy (`/tmp/build-nextffmpeg`) whose `settings.gradle.kts` lists `local-maven` and the project's three mirrors ahead of Maven Central (ENV-3) and whose `media/player/build.gradle.kts` received the test-only dependencies of the catalog (TEST-1); Gradle ran with `--dependency-verification=off` (ENV-2). `work/nextffmpeg` and the archive contain none of this |
| Downloads | Gradle distribution, Gradle dependency caches, JDK 21, SDK packages, Robolectric's `android-all-instrumented` jar (Aliyun mirror), FFmpeg's `COPYING.LGPLv2.1` |

## Matrix

| # | Command | Level | Result | Date |
|---|---|---|---|---|
| 1 | `python3 tools/check_architecture.py` | L1 | PASS — `Architecture OK (30 modules)` | 2027-01-02 |
| 2 | `bash -n nextffmpeg/native/build.sh`; `ABIS=arm64-v8a bash nextffmpeg/native/build.sh --profile=full --print-config` | L1 | PASS — script parses and prints `profile: full`, `dav1d: 1`, `ass: 1` and the decoder list | 2027-01-02 |
| 3 | `yaml.safe_load(.github/workflows/build.yml)`, `xml.dom.minidom` on both `strings.xml` | L1 | PASS | 2027-01-02 |
| 4 | SHA-256 of every `Tests/manifest.json` entry recomputed | L1 | PASS — 31 entries match; the 30 original entries also matched before any change | 2027-01-02 |
| 5 | `./gradlew --no-daemon :media:player:compileDebugKotlin :feature:about:compileDebugKotlin :nextffmpeg:pack-full:compileDebugKotlin` (scratch, mirrors and `local-maven` first, `--dependency-verification=off`) | L2 | PASS — `:nextffmpeg:core`, `:media:player` and their dependencies compiled (first run, 83 tasks), `:feature:about` failed on a missing comma in the new licence line (fixed); then `BUILD SUCCESSFUL in 32s, 83 actionable tasks: 6 executed, 77 up-to-date` (core, player, About compiled; `pack-full` configured, `NO-SOURCE`). The root `nativeBuild` task and the five packs configured without error | 2027-01-02 |
| 6 | `./gradlew --no-daemon :media:player:compileDebugUnitTestKotlin :media:player:testDebugUnitTest --tests '…engine.FfmpegDecoderWiringTest' --tests '…engine.Dav1dRegistrationTest'` (scratch overlay of `Tests/tests/media/player`, Robolectric 4.18.1, sdk 34) | L2 | PASS — 15 test sources compiled; `FfmpegDecoderWiringTest` 6 tests (gates, ON order for video and audio, both fallback orders, OFF, names, text-only offset), `Dav1dRegistrationTest` 5 tests, 0 failures; `BUILD SUCCESSFUL in 1m 4s` | 2027-01-02 |
| 7 | `./gradlew nativeBuild -PnextffmpegProfile=full` | L2+ | NOT RUN — no NDK/meson here (ISSUES.md ENV-1, NATIVE-1) | — |
| 8 | Remaining test classes of the package (12 other player classes, the moved `Tests/tests/nextffmpeg/core` tests) | L2 | NOT RUN — compiled only for the player module; the runner `Tests/run-tests.py` is missing (ISSUES.md TEST-1) | — |
| 9 | Instrumented tests, device playback, subtitle-delay behaviour on video | L3/L4 | NOT RUN — no device (ISSUES.md DEV-1, DEV-3, BUG-1) | — |
| 10 | `lint`, APK/AAB assembly, R8, signing | L1/L5 | NOT RUN — no release authorization (AGENT.md) | — |
| 11 | `python3 scripts/package_variant.py nextffmpeg` → `unzip -tq`, `unzip -l`, required/excluded path checks on `fs_media-1.8.4-nextffmpeg.zip` | L1 | PASS — `No errors detected in compressed data`; 548 entries at the archive root (87 under `Tests/`, 7 under `documents/`); no `.gradle`, `build/`, `local.properties`, `mirrors.local`, `__pycache__`, APK/AAB/`.so`, no `src/test` or `src/androidTest` outside `Tests/`; required project, wrapper, `Tests/` and `documents/` files present. SHA-256 in the sidecar `.sha256` file | 2027-01-02 |

## Failures recorded on the way (resolved unless listed in ISSUES.md)

| Command | Failure | Resolution |
|---|---|---|
| `./gradlew … :media:player:compileDebugKotlin` (ffmedia3 scratch, same toolchain) | KSP plugin marker not found: Maven Central / Plugin Portal 429 | project's `mirrors.local` mirrors, listed first in the scratch settings (ENV-3) |
| `./gradlew --refresh-dependencies …` (ffmedia3 scratch) | `Dependency verification failed … kotlin.plugin.compose.gradle.plugin-2.3.21.pom` (ENV-2, pre-existing) | `--dependency-verification=off` in scratch only |
| `./gradlew … compileDebugJavaWithJavac` (ffmedia3 scratch) | system JRE has no compiler (`[JAVA_COMPILER]`) | full JDK 21 under `/tmp/jdk21` |
| `:feature:about:compileDebugKotlin` (first run) | missing comma after the new `LicenseEntry` line | fixed; recompiled |
| `:media:player:testDebugUnitTest` (ffmedia3 scratch) | `Libdav1dVideoRenderer` / `runTest` unresolved; local dav1d AAR unreachable behind 429 | overlay completed (`kotlinx-coroutines-test`, `media3-decoder-av1`); `local-maven` first in scratch settings |
| `FfmpegDecoderWiringTest` (ffmedia3 scratch) | platform renderers "missing": Media3's shared renderers list had wrapped video/audio renderers in `OffsetTextRenderer` (pre-existing, ISSUES.md BUG-1); dav1d count 0 without `EXTENSION_RENDERER_MODE_ON` | BUG-1 fixed in `PitchRenderersFactory.buildTextRenderers`; test sets the mode ON like `PlayerFactory.create`. The nextffmpeg test ran only after the fix and passed first time |

## Unverified and unverified-by-design

- FFmpeg decoding of any stream and the fallback rebuild on a real decoder failure: device only
  (DEV-1); the JNI bridge `libnextffmpeg.so` was never compiled (NATIVE-1).
- The native recipe with NDK 28 (RISK-1) and the 16 KiB alignment of the built libraries.
- The About screen's new licence entry was compiled and the XML parsed, not viewed on a device.
