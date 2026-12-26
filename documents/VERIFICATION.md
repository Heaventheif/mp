# fs_media — Verification

## Environment log

| Date | Environment | Tools | Note |
|---|---|---|---|
| 2026-12-24 | sandbox (Debian, Python 3.12.16) | Java 21.0.13 runtime only | No `gradle` on PATH, `ANDROID_HOME` unset — L2+ impossible here (historical, see below) |
| 2026-12-24 | sandbox + `/tmp/toolchain` | JDK 21.0.13.1 (Temurin), Gradle 9.9.4 (wrapper), Android SDK platform 37.1, build-tools 37.0.0 + 36.0.0, platform-tools 37.0.3, NDK 28.2.13676358 | Temporary toolchain installed under `/tmp/toolchain` (`JAVA_HOME`, `ANDROID_HOME`, `GRADLE_USER_HOME=/tmp/gradle-home`). 4 GiB RAM; test tasks need `--max-workers=1` (parallel run lost the Gradle daemon). |
| 2026-12-26 | sandbox + `~/toolchain` | JDK 21.0.13.1 (Temurin), Gradle 9.9.4, Android SDK platform 37.1, build-tools 37.0.0 + 36.0.0, platform-tools 37.0.3, NDK 28.2.13676358; wrapper jar generated | Reinstalled toolchain. 4 GiB RAM: run tests with `--max-workers=1 -Dorg.gradle.jvmargs=-Xmx768m -XX:MaxMetaspaceSize=448m -Pkotlin.compiler.execution.strategy=in-process`; kill stale Kotlin/Gradle daemons before runs. First port run with 320m metaspace failed `:core:database:kspDebugKotlin` with OutOfMemoryError: Metaspace; 448m passed. |
| 2026-12-25 | sandbox + `~/toolchain` | JDK 21.0.5 (Temurin, GitHub release; Adoptium API returned 403), Gradle 9.9.4, Android SDK platform 37.1, build-tools 37.0.0 + 36.0.0, platform-tools 37.0.3, NDK 28.2.13676358, CMake 3.31.0; wrapper jar generated from Gradle 9.9.4 | Installed under `~/toolchain` (persists in chat home). 4 GiB RAM; full suite needs `--max-workers=1 -Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=384m -Pkotlin.daemon.jvmargs=-Xmx512m` (default 1.5 GiB daemon was killed during database tests). |

## Verification matrix

Level: L0 source review · L1 static checks · L2 JVM/compile · L3 instrumented ·
L4 device · L5 release.

| ID | Level | Exact command / check | Result | Env | Date |
|---|---|---|---|---|---|
| V-1 | L0 | Full diff of patched tree vs `fs media.zip` original (`diff -rq`) | 87 files changed, 15 new, 1 removed — all mapped in CHANGES.md | sandbox | 2026-12-24 |
| V-2 | L1 | Brace/paren balance (naive string-strip regex) on 16 most-edited files | "ALL BALANCED OK" — **MISLEADING** (see V-15) | sandbox | 2026-12-24 |
| V-3 | L1 | Resource-reference resolution (`R.string`/`R.raw`) in changed modules | Found+fixed `value_multiplier`; **missed nothing compile-related** but could not detect type errors | sandbox | 2026-12-24 |
| V-4 | L1 | XML well-formedness of touched `strings.xml` + license sizes | ALL WELL-FORMED | sandbox | 2026-12-24 |
| V-5 | L1 | Test-to-source package/symbol checks for 7 test files | TEST BINDINGS OK (semantic check only; see V-15) | sandbox | 2026-12-24 |
| V-6 | L1 | Manifest hash re-bind (package 5 era) | MATCH | sandbox | 2026-12-24 |
| V-7 | L1 | AGENT.md lint/detekt/boundary checks | NOT RUN — no Gradle (ENV-1) | sandbox | 2026-12-24 |
| V-8 | L2 | `python3 Tests/run-tests.py <source>` (full suite) | BLOCKED — ENV-1 (still binding-stage only) | sandbox | 2026-12-24 |
| V-9 | L2 | Kotlin compile of patched modules | NOT RUN — no Gradle/SDK (ENV-1) | sandbox | 2026-12-24 |
| V-10 | L3 | Instrumented tests | NOT RUN — no emulator (ENV-1) | sandbox | 2026-12-24 |
| V-11 | L4 | Device matrix | NOT RUN — no device | sandbox | 2026-12-24 |
| V-12 | L5 | Release build / R8 / signing | NOT RUN — per AGENT.md no APK build | sandbox | 2026-12-24 |
| V-13 | L1 | Real `verify_binding()` from the delivered tests zip against the delivered source zip (importlib load of run-tests.py) | PASSED — "Binding OK: source 1.8.3, test package 5, 30 build files matched" | sandbox | 2026-12-24 |
| V-14 | L1 | Remediation plan defect verification: all 15 claimed compile/test errors (11 main-source across 6 files, 3 test compile, 1 inverted) re-verified by direct source reading before fixing | ALL 15 CONFIRMED REAL, then fixed | sandbox | 2026-12-24 |
| V-15 | L0 | Correction entry: V-2..V-6 were regex-level checks performed without any Kotlin compiler (ENV-1). They passed while the tree contained 11 main-source compile errors, 3 test compile errors, and 1 inverted test — discovered only by the external audit. V-2/V-5 in particular were incapable of detecting type errors (Int vs Float, missing imports, unresolvable refs). Prior "ALL BALANCED OK / TEST BINDINGS OK" badges must not be read as compile readiness. | CORRECTED | sandbox | 2026-12-24 |
| V-16 | L1 | Tokenizer-level brace/paren balance (single-pass, comment/string/triple-quote aware) on 35 edited files | ALL BALANCED | sandbox | 2026-12-24 |
| V-17 | L1 | Resource-reference resolution re-run after remediation edits (incl. new strings voice_retry_sent, settings_cache_clear_failed, settings_saf_permission_failed) | ALL RESOLVE | sandbox | 2026-12-24 |
| V-18 | L1 | Test-to-source binding for the 6 new/extended test files incl. package match | ALL OK | sandbox | 2026-12-24 |
| V-19 | L1 | `python3 tools/check_architecture.py` | Architecture OK (24 modules) — feature/settings -> domain:library legal | sandbox | 2026-12-24 |
| V-20 | L1 | Manifest re-bind for package 6: sha256(feature/settings/build.gradle.kts) updated; all 30 hashes re-verified against the tree | MATCH (no mismatches) | sandbox | 2026-12-24 |
| V-21 | L0 | Fixed the five remaining review defects (mojibake strings, OutlineSubtitleView ignore branch, ExternalSubtitle weak cache, SeekFallbackPlayer old-output clear, AppRoot connected clear) plus ExternalSubtitleTest raw escape | IMPLEMENTED | sandbox | 2026-12-24 |
| V-22 | L2 | `python3 Tests/run-tests.py --source review_v3` (first run, parallel workers) | FAILED compile: `ExternalSubtitleChoicePersister.scope`, `MutationOperations` empty char literal; daemon later lost under parallel test JVMs | sandbox | 2026-12-24 |
| V-23 | L2 | Same runner after compile fixes | FAILED compile: `VideoPlayerScreen.kt` unresolved `event.type`/`event.key`; fixed with imports | sandbox | 2026-12-24 |
| V-24 | L2 | `bash ./gradlew --no-daemon --console=plain :app:compileDebugKotlin` on synced source copy `/tmp/buildsrc` | BUILD SUCCESSFUL (155 tasks) | sandbox | 2026-12-24 |
| V-25 | L2 | Full 13-module test tasks, `--max-workers=1` (iteration run) | FAILED test: AudioFxViewModelTest fixture missing `range`; then VideoOutputTrackerTest KDoc `*/` syntax error; fixed | sandbox | 2026-12-24 |
| V-26 | L2 | Full 13-module test tasks, `--max-workers=1`, after test fixes (iteration run) | BUILD SUCCESSFUL | sandbox | 2026-12-24 |
| V-27 | L2 | `python3 Tests/run-tests.py --source /workspace/chats/5350986327131508054701ce/review_v3 --gradle-arg=--max-workers=1` | PASSED — binding OK (source 1.8.3, package 7, 30 build files), BUILD SUCCESSFUL in 3m 35s, **343 tests, 0 failed, 0 skipped** | sandbox | 2026-12-24 |
| V-28 | L1 | Source archive `fs.zip` built from `review_v3` without `Tests/`; `unzip -t`, `unzip -l`, test-material grep, required-file check | PASSED — 643 files, 6,500,766 bytes, no errors; no `src/test/`, `src/androidTest/`, `Tests/` or test harness; AGENT.md, gradlew + wrapper jar, settings/build files and `documents/` present | sandbox | 2026-12-24 |
| V-29 | L2 | `python3 Tests/run-tests.py --source .../review_v3 --gradle-arg=--max-workers=1` after AUDIT-F3 fixes | PASSED — binding OK (source 1.8.3, package 7, 30 build files), BUILD SUCCESSFUL in 2m 51s, **347 tests, 0 failed, 0 skipped**. Earlier runs in this phase failed compile (`SubtitleFinder.kt` template `$lang_`, `OutlineSubtitleView.kt` Int/Float, `PitchShiftAudioProcessor.kt` nullable handler) and one new test (`LegacySubtitleRenderer` needed a Subtitle check); all fixed before this pass | sandbox | 2026-12-24 |
| V-30 | L1 | ELF and license metadata check: `readelf -lW` on all `.so` in nextlib-media3ext 0.8.4-s1 AAR and media3-decoder-av1 AAR; `strings` scan for libvpx/dav1d | PASSED — every LOAD segment 0x4000 (16 KB) aligned; av1 AAR ships only arm64 `libdav1dJNI.so`; libvpx VP8/VP9 is statically linked in NextLib `libavcodec.so`, so the libvpx notice is valid (no media3-decoder-vp9 needed) | sandbox | 2026-12-24 |
| V-31 | L3/L4 | NextLib 0.8.4 vs Media3 1.11.1 decode matrix, RTL subtitle visuals, A-B loop, EQ bypass, split-buffer audio | NOT RUN — no emulator/device | sandbox | 2026-12-24 |
| V-32 | L1 | GPL source package for `nextlib-media3ext-0.8.4-fsmedia-s1`: fetched upstream NextLib v0.8.4 (tag), FFmpeg 6.0, libvpx 1.13.0; compared FFmpeg/libvpx configure strings embedded in shipped `.so` against the rebuilt script; packed source archive; `tar -tzf`, extraction diff, `unzip -t` AAR, `sha256sum`; `bash -n` on script | PASSED — AAR sha256 `21ff8e77…` matches `gradle/verification-metadata.xml`; source archive = README + LICENSE-GPL-3.0.txt + `build_ffmpeg_s1.sh` + 3 upstream tarballs; upstream tarballs unmodified; original `tools/ffmpeg-s1/build_ffmpeg_s1.sh` was absent from the tree, so the script was reconstructed from the embedded configure flags | sandbox | 2026-12-24 |
| V-33 | L1 | Ran `nextlib-gpl/build_ffmpeg_s1.sh` in `/tmp/nlbuild` with NDK 28.2.13676358, `JOBS=2` (first run failed: FFmpeg x86_64 configure could not find yasm; fixed by exporting the NDK toolchain bin to PATH) | PASSED — both ABIs built (libavcodec, libavutil, libswresample, libswscale); normalized configure flags identical to shipped `.so` for arm64-v8a and x86_64; exported-symbol sets identical (153/583/25/32 symbols per lib, 0 diff); LOAD alignment 0x4000; NEEDED libs identical; sizes differ by 160 B or less (shorter build path). AAR was not rebuilt; `libmedia3ext.so` unchanged | sandbox | 2026-12-24 |
| V-35 | L1 | Clean source archive `fs2.zip`: `review_v3` text source and Gradle text files plus `local-maven/` (AAR/POM files needed to build the APK, added back at user request); `nextlib-gpl/`, `gradle-wrapper.jar`, `Tests/` and build outputs excluded; `unzip -t`, `unzip -l`, content checks, SHA-256 check of `local-maven` AARs against `gradle/verification-metadata.xml` | PASSED — 380 files / 642 entries, about 6.5 MB, no errors; `nextlib-gpl/`, `Tests/`, `src/test/`, `src/androidTest/` and build outputs absent; `local-maven` holds NextLib and AV1 decoder AAR/POM files, AAR SHA-256 values match `gradle/verification-metadata.xml`; key files present. `gradlew` still needs `gradle-wrapper.jar` (not included) or an installed Gradle | sandbox | 2026-12-24 |
| V-36 | L2 | Silent player report (no audio/video, no logcat error). Code review + `javap` ABI check of NextLib classes against Media3 1.11.1 jars; fixes in `PitchShiftAudioProcessor.queueInput` (passthrough `src` aliased the input buffer after it was consumed; trailing-frame offset used the moved input position) and in `PlayerConnection.videoOpenPending` + `AppNavHost` (video auto-stop fired before navigation to VideoPlayer); tests `:media:audio-dsp`, `:media:player-client`, `:app` | PASSED (L2) — 46 tests, 0 failed, BUILD SUCCESSFUL in 2m 1s (serial workers). NextLib ABI: all 68 referenced Media3 members and the 3+3 abstract renderer methods resolve against Media3 1.11.1 (`shouldBeSkipped` lives in `DecoderOutputBuffer`); no `LinkageError` found statically. L4 device playback NOT RUN | sandbox | 2026-12-24 |
| V-37 | L2 | `python3 Tests/run-tests.py --source . --module core/model` before adding `gradle-wrapper.jar` | FAILED to start — tree had no wrapper jar (`Unable to access jarfile .../gradle-wrapper.jar`); generated the 9.9.4 wrapper jar and added `gradle/wrapper/gradle-wrapper.jar` | sandbox | 2026-12-25 |
| V-38 | L2 | `python3 Tests/run-tests.py --source . --module core/model --gradle-arg=--max-workers=1` (NDK 28.2.13676358 auto-installed) | PASSED — binding OK, BUILD SUCCESSFUL, 72 tests, 0 failed, 0 skipped | sandbox | 2026-12-25 |
| V-39 | L2 | Full 13-module runner, `--max-workers=1` (default 1.5 GiB Gradle daemon) | FAILED environment — daemon disappeared during `:core:database:testDebugUnitTest` (4 GiB RAM pressure); all main modules compiled before the kill. Review defects were confirmed absent from the log | sandbox | 2026-12-25 |
| V-40 | L2 | Full 13-module runner after H2/M2/tests, `--max-workers=1 -Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=384m -Dfile.encoding=UTF-8 -Pkotlin.daemon.jvmargs=-Xmx512m` | PASSED — binding OK (source 1.8.3, package 7, 30 build files), BUILD SUCCESSFUL in 2m 46s, **362 tests, 0 failed, 0 skipped**. First run failed 1 new test (`SessionFallbackResetTest` passed a null value to `FakePlayer`'s `ConcurrentHashMap`); fixed and rerun. Compile errors from the R1 edits: none | sandbox | 2026-12-25 |
| V-41 | L1 | `python3 tools/check_architecture.py` after H2/M2 edits | Architecture OK (24 modules) | sandbox | 2026-12-25 |
| V-42 | L2 | Full 13-module runner after About back-button fix (same flags as V-40) | PASSED — binding OK (source 1.8.3, package 7, 30 build files), BUILD SUCCESSFUL in 2m 50s, **365 tests, 0 failed, 0 skipped**. Device tap on the About back arrow NOT RUN (no device) | sandbox | 2026-12-25 |
| V-43 | L5 (debug APK, authorized) | `:app:assembleDebug --no-daemon --max-workers=1 -Dorg.gradle.jvmargs='-Xmx1536m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8' -Pkotlin.daemon.jvmargs='-Xmx768m'` (debug build type, user-requested; release build NOT RUN) | PASSED — BUILD SUCCESSFUL in 4m 31s, 362 tasks executed; `app/build/outputs/apk/debug/app-debug.apk` (37,439,170 bytes, copy `fs-media-1.8.3-debug.apk`, sha256 `0292634e…`); `aapt2 dump badging`: package `app.player.debug`, versionName `1.8.3-debug`, versionCode 4000, minSdk 26, targetSdk 37; `apksigner verify --print-certs`: V2 signer `CN=Android Debug` (debug keystore); native libs for arm64-v8a, armeabi-v7a, x86_64 (libpitchshift + NextLib FFmpeg). Not installed or run on a device | sandbox | 2026-12-25 |
| V-34 | L1 | Release source archive `fs media.zip` (replaces deleted `fs.zip`): `review_v3` source + build files + full `nextlib-gpl/` corresponding-source folder; `unzip -t`, `unzip -l`, required-file check, test-material check | PASSED — 391 files / 656 entries, about 53.4 MB, no errors; no `Tests/`, `src/test/`, `src/androidTest/` or build outputs; gradlew, wrapper jar, settings/build files, version catalog, verification metadata, local-maven AARs, licenses and documents present; NextLib/FFmpeg/libvpx source archives and `build_ffmpeg_s1.sh` included | sandbox | 2026-12-24 |

| V-44 | L2 | `python3 Tests/run-tests.py --source . --module media/audio-dsp --module media/subtitle --module core/model` (package 8, reduced memory flags) | PASSED - binding OK, 134 tests, 0 failed, 0 skipped. First run failed the new format-recovery test (`sonic.configure` was missing); test fixed, code fix kept | sandbox | 2026-12-26 |
| V-45 | L2 | `python3 Tests/run-tests.py --source . --module data/library` | PASSED - 31 tests, 0 failed (includes BlockingProbeRunner timeout test) | sandbox | 2026-12-26 |
| V-46 | L2 | `python3 Tests/run-tests.py --source . --module feature/player-audio` | PASSED - 12 tests, 0 failed | sandbox | 2026-12-26 |
| V-47 | L2 | `python3 Tests/run-tests.py --source . --module media/player --module media/player-client --module feature/player-video` | PASSED - 116 tests, 0 failed. First run failed the new video manual-pitch assertion (video pitch stays 1x by design); assertion corrected | sandbox | 2026-12-26 |
| V-48 | L2 | `python3 Tests/run-tests.py --source . --module app --module data/prefs --module feature/library` | PASSED - 67 tests, 0 failed. Earlier runs failed compile (missing test imports) and the new cancel test (empty consent key list); both fixed | sandbox | 2026-12-26 |
| V-49 | L2 | `python3 Tests/run-tests.py --source . --module data/online --module core/database` | PASSED - 16 tests, 0 failed | sandbox | 2026-12-26 |
| V-50 | L1 | `python3 tools/check_architecture.py` | Architecture OK (24 modules) | sandbox | 2026-12-26 |
| V-51 | L1 | `git log -- tools/relay_test_client.py` (repo metadata `/workspace/repo.git`) | NOT AVAILABLE - branch master has no commits; file deletion could not be attributed | sandbox | 2026-12-26 |
| V-52 | L2 | `python3 Tests/run-tests.py --source . --module data/library --module media/player-client` (after porting fs.zip strengths) | PASSED - 70 tests, 0 failed, 0 skipped (new AndroidMediaActionsDeleteManyTest, SafDurationProbeStuckTest, PlaySessionPersistenceTest) | sandbox | 2026-12-26 |
| V-53 | L2 | `python3 Tests/run-tests.py --source . --module data/online --module feature/player-video --module app` | PASSED - 31 tests, 0 failed, 0 skipped (new VideoMetadataCollectorHashTest, OnlineSubtitleControllerHashTest, PartialMediaAccessDecisionsTest) | sandbox | 2026-12-26 |
| V-54 | L2 | `python3 Tests/run-tests.py --source . --module media/audio-dsp --module media/subtitle --module core/model --module feature/player-audio` | PASSED - 146 tests, 0 failed, 0 skipped | sandbox | 2026-12-26 |
| V-55 | L2 | `python3 Tests/run-tests.py --source . --module media/player --module data/prefs --module feature/library --module core/database` | PASSED - 146 tests, 0 failed, 0 skipped | sandbox | 2026-12-26 |
| V-56 | L2 (partial) | Host harness: kotlinc 2.3.21 compile of `BlockingProbeRunner.kt` + `BlockingProbeRunnerTest.kt` with a JUnit shim; reproduced the cancellation case before the fix | PASSED after fix - 3 test methods; the Gradle test task was NOT RUN (no Android SDK, Google Maven blocked) | sandbox | 2026-12-26 |
| V-57 | L0 | Diff of `feature/about/src/main/res/raw/*.txt` against GitHub copies (signalsmith, libvpx v1.13.0, dav1d, Apache, SPDX GPL/LGPL) and vendored signalsmith licenses | PASSED - same wording apart from formatting and one SPDX URL variant | sandbox | 2026-12-26 |
| V-58 | L1 | `python3 tools/check_architecture.py` | PASSED - 24 modules | sandbox | 2026-12-26 |
| V-59 | L2 (partial) | Host kotlinc + stubs: `PitchShiftAudioProcessor.kt`, 4 cases | 2 FAILED before fix, 4 PASSED after; not a Gradle run | sandbox | 2026-12-26 |
| V-60 | L2 (partial) | Host kotlinc + stubs: `MediaActionsCoordinator.kt` (Dispatchers.Main replaced), API 29 consent and launch failure | 5 of 6 FAILED before fix, 6 PASSED after; not a Gradle run | sandbox | 2026-12-26 |
| V-61 | L1 | kotlinc syntax-error scan of edited Kotlin files | PASSED - no syntax errors; types NOT checked | sandbox | 2026-12-26 |
| V-62 | L2 | `python3 Tests/run-tests.py --source . --module data/library` on the attached `fs_main_fix.zip` copy (package 9) | PASSED - 37 tests, 0 failed, 0 skipped (includes `BlockingProbeRunnerTest`); closes the BUG-38 Gradle rerun | sandbox | 2026-12-26 |
| V-63 | L2 | `python3 Tests/run-tests.py --source . --module data/library` after the L0-review fixes (package 10) | PASSED - 41 tests, 0 failed, 0 skipped (new in-place journal and durable-effect recovery cases; first run failed the cancelled-probe case and was fixed) | sandbox | 2026-12-26 |
| V-64 | L2 | `python3 Tests/run-tests.py --source . --module media/audio-dsp --module feature/player-video` (package 10) | PASSED - 32 tests, 0 failed, 0 skipped (new reload-before-configure pitch case and style-reset/pad cases) | sandbox | 2026-12-26 |
| V-65 | L2 | `python3 Tests/run-tests.py --source . --module media/player --keep-temp` (package 10); rerun in the kept copy after fixing a wrong test path | PASSED - 77 tests, 0 failed, 0 skipped (new canonical-path output case) | sandbox | 2026-12-26 |
| V-66 | L2 | `python3 Tests/run-tests.py --source . --module app` (package 10) | PASSED - 12 tests, 0 failed, 0 skipped (cancel now shows `delete_cancelled`) | sandbox | 2026-12-26 |
| V-67 | L1 | `python3 tools/check_architecture.py` after the fixes | PASSED - 24 modules | sandbox | 2026-12-26 |

## Device-verification list

Empty — no device or emulator attached this phase. Candidates for the next
device session: DEV-1 (RTL), DEV-2 (insets), DEV-3 (LoudnessEnhancer),
NATIVE-1 (pitch crash/restart), BUG-6 (an8 overlap visual), RISK-5 (EQ slider
drag + double-tap reset), RISK-6 (focusable player Box tap interaction),
RISK-7 (VideoTopBar/MiniPlayerBar/SettingsScreen at 320/360dp + Arabic +
large font scale), clearing cache during active transcode.

## Release blockers

1. L2 is verified for the fix-prompts phase by module runs V-44..V-49 and after the fs.zip port by V-52..V-55 (393 tests total, 0 failed); the toolchain lives in `~/toolchain` and a fresh sandbox needs the same setup.
2. L3/L4 are still NOT RUN (no emulator/device).
3. L5 release build is NOT RUN. A debug APK was built at user request (V-43); release signing, R8 and release packaging are not verified.
4. L0-review fixes: Gradle module runs V-63..V-66 passed for the changed modules (162 tests, 0 failed); untouched modules keep earlier runs. BUG-39..BUG-45 still lack package tests and a full-suite rerun (TEST-1).

## Unverified claims register

- L2 compile + JVM tests are verified (V-40); device/runtime behavior
  (L3/L4) and release packaging (L5) remain unproven.
- Prior-phase badges V-2..V-6 are corrected by V-15 and must not be cited as
  compile evidence; V-24/V-27 are current compiler/test output.
- The first run's daemon loss was environment memory pressure (V-22); serial
  workers resolved it (V-26/V-27).
| V-67 | L1 | Subtitle sheet + cleanup: kotlinc 2.3.10 over all main sources before/after (no Android classpath), diagnostics diffed; percent-step checks run on JVM; XML parse; `tools/check_architecture.py` | No syntax errors; only new diagnostics are unresolved Android/Compose types and members that depend on them; step checks OK; XML OK; architecture OK. NOT a full compile. Gradle tests NOT RUN (dl.google.com and services.gradle.org blocked) | sandbox | 2026-12-26 |
| V-68 | L1 | Global-only subtitle style + always-plain cues: V-67 kotlinc diff, dead-code scan and `tools/check_architecture.py` repeated | Same result as V-67; architecture checked in this run. Gradle tests NOT RUN | sandbox | 2026-12-26 |
| V-69 | L1 | `verify_binding()` after version bump to 1.8.4 | PASSED: source 1.8.4, test package 11, 30 build files matched (binding only, no tests) | sandbox | 2026-12-26 |
