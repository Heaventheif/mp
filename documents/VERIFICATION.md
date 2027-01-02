# VERIFICATION — FS Media, ffmedia3 decoders variant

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
| Scratch deviations | compile/test runs happened in scratch copies (`/tmp/build-ffmedia3`) whose `settings.gradle.kts` lists `local-maven` and the project's three mirrors ahead of Maven Central (ENV-3) and whose `media/player/build.gradle.kts` received the test-only dependencies of the catalog (TEST-1); Gradle ran with `--dependency-verification=off` (ENV-2). `work/ffmedia3` and the archive contain none of this |
| Downloads | Gradle distribution, ~640 MB of Gradle dependency caches, JDK 21, SDK packages, Robolectric's `android-all-instrumented` jar (Aliyun mirror), FFmpeg's `COPYING.LGPLv2.1` |

## Matrix

| # | Command | Level | Result | Date |
|---|---|---|---|---|
| 1 | `python3 tools/check_architecture.py` | L1 | PASS — `Architecture OK (28 modules)` | 2027-01-02 |
| 2 | `bash -n ffmedia3/scripts/{build-native,fetch-native-sources,check-page-alignment}.sh` | L1 | PASS | 2027-01-02 |
| 3 | `yaml.safe_load(.github/workflows/build.yml)`, `xml.dom.minidom` on both `strings.xml` | L1 | PASS | 2027-01-02 |
| 4 | SHA-256 of every `Tests/manifest.json` entry recomputed | L1 | PASS — 34 entries match; the 30 original entries also matched before any change | 2027-01-02 |
| 5 | `./gradlew --no-daemon :media:player:compileDebugKotlin :feature:about:compileDebugKotlin` (scratch, mirrors first, `--dependency-verification=off`) | L2 | PASS — first full run: 102 tasks executed, `:ffmedia3:ffmedia3-common|extractor|audio|video`, `:media:player` and all of their dependencies compiled; `:feature:about` failed on a typo in the new licence line (`R.raw/lgpl…`, fixed); then `BUILD SUCCESSFUL` (About, 1 task) and a clean `BUILD SUCCESSFUL in 21s, 102 actionable tasks: 102 up-to-date` | 2027-01-02 |
| 6 | `./gradlew --no-daemon :media:player:compileDebugUnitTestKotlin :media:player:testDebugUnitTest --tests '…engine.FfmpegDecoderWiringTest' --tests '…engine.Dav1dRegistrationTest'` (scratch overlay of `Tests/tests/media/player`, Robolectric 4.18.1, sdk 34) | L2 | PASS — 15 test sources compiled; `FfmpegDecoderWiringTest` 3 tests, `Dav1dRegistrationTest` 5 tests, 0 failures; `BUILD SUCCESSFUL in 31s` | 2027-01-02 |
| 7 | `ffmedia3/scripts/build-native.sh …` | L2+ | NOT RUN — no NDK/meson here (ISSUES.md ENV-1, NATIVE-1) | — |
| 8 | Remaining test classes of the package (12 other classes of `Tests/tests/media/player`) | L2 | NOT RUN — compiled only; the runner `Tests/run-tests.py` is missing (ISSUES.md TEST-1) | — |
| 9 | Instrumented tests, device playback, subtitle-delay behaviour on video | L3/L4 | NOT RUN — no device (ISSUES.md DEV-1, DEV-2, BUG-1) | — |
| 10 | `lint`, APK/AAB assembly, R8, signing | L1/L5 | NOT RUN — no release authorization (AGENT.md) | — |
| 11 | `python3 scripts/package_variant.py ffmedia3` → `unzip -tq`, `unzip -l`, required/excluded path checks on `fs_media-1.8.4-ffmedia3.zip` | L1 | PASS — `No errors detected in compressed data`; 565 entries at the archive root (85 under `Tests/`, 7 under `documents/`); no `.gradle`, `build/`, `local.properties`, `mirrors.local`, `__pycache__`, APK/AAB/`.so`, no `src/test` or `src/androidTest` outside `Tests/`; required project, wrapper, `Tests/` and `documents/` files present. SHA-256 in the sidecar `.sha256` file | 2027-01-02 |

## Failures recorded on the way (resolved unless listed in ISSUES.md)

| Command | Failure | Resolution |
|---|---|---|
| `./gradlew … :media:player:compileDebugKotlin` | KSP plugin marker not found: Maven Central / Plugin Portal 429 | project's `mirrors.local` mirrors, listed first in the scratch settings (ENV-3) |
| `./gradlew --refresh-dependencies …` | `Dependency verification failed … kotlin.plugin.compose.gradle.plugin-2.3.21.pom` (ENV-2, pre-existing) | `--dependency-verification=off` in scratch only |
| `./gradlew --ignore-dependency-verification …` | unknown option in Gradle 9.9.4 | `--dependency-verification=off` |
| `./gradlew … compileDebugJavaWithJavac` | system JRE has no compiler (`[JAVA_COMPILER]`) | full JDK 21 under `/tmp/jdk21` |
| `:feature:about:compileDebugKotlin` (first run) | `R.raw/lgpl21_ffmpeg_license` typed with a slash | fixed; recompiled |
| `:media:player:testDebugUnitTest` (first runs) | `Libdav1dVideoRenderer` / `runTest` unresolved; local dav1d AAR unreachable behind 429 | overlay completed (`kotlinx-coroutines-test`, `media3-decoder-av1`); `local-maven` first in scratch settings |
| `FfmpegDecoderWiringTest` (first runs) | platform renderers "missing": Media3's shared renderers list had wrapped video/audio renderers in `OffsetTextRenderer` (pre-existing, ISSUES.md BUG-1); dav1d count 0 without `EXTENSION_RENDERER_MODE_ON` | BUG-1 fixed in `PitchRenderersFactory.buildTextRenderers`; test sets the mode ON like `PlayerFactory.create` |

## Unverified and unverified-by-design

- FFmpeg decoding of any stream, the PREFER_FFMPEG rebuild on a real decoder failure, the demuxer
  fallback: device only (DEV-1, DEV-2).
- Native build recipe with NDK 28 (RISK-1); 16 KiB page alignment of the built libraries.
- The About screen's new licence entries were compiled and the XML parsed, not viewed on a device.
