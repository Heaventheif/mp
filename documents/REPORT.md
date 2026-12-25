# fs_media — Report

Current phase: **Deep review follow-up, L2 VERIFIED**.
Phase revision: source `1.8.3`, test package `7` (build-file hashes unchanged).
No APK build performed (per AGENT.md).

## What is true now

- R1 deep-review fixes (H1-H7, M1-M16, L1-L11) compile; full test package
  passes: binding OK (source 1.8.3, package 7, 30 build files), **362 tests,
  0 failed, 0 skipped**, BUILD SUCCESSFUL in 2m 46s (V-40). No compile errors
  in the changed modules.
- H2/BUG-21 is finished as a fail-fast path: `hasPlatformAudioDecoder` probes
  audio tracks on the IO scope and `TranscodeSessionBridge` fails with
  `audio_decoder_unsupported` + playWithoutAudio before starting the service
  (V-40; device probe check DEV-5). M2 is finished with one atomic
  voice+pitch snapshot and `setVoiceAndPitch` (V-40).
- Regression tests added for H1, H2, H3, H4, M13, M15, BUG-25, M2 and M5
  inside `Tests/` (V-40). `gradle/wrapper/gradle-wrapper.jar` added so the
  wrapper starts.
- Five remaining review defects are fixed: mojibake Arabic strings in settings
  and player-audio, OutlineSubtitleView `ignoreEmbeddedStyling` forward cursor,
  ExternalSubtitle weak-keyed index cache, SeekFallbackPlayer clearing the old
  player output on transfer, and AppRoot clearing externalPlay only while
  connected (`see CHANGES.md`; V-21).
- Three additional main-source compile errors found by Gradle were fixed
  (`ExternalSubtitleChoicePersister.scope`, `MutationOperations` `''`,
  `VideoPlayerScreen` key/type imports). `:app:compileDebugKotlin` succeeded
  (V-24).
- Test fixes: `ExternalSubtitleTest` raw-string escape, `AudioFxViewModelTest`
  fixture `range` array, `VideoOutputTrackerTest` KDoc `*/` and Robolectric
  contexts.
- AUDIT-F3 fixes are implemented (see CHANGES.md): PCM frame carry + sonicPitch
  post guard, audio rebuild speed, Text/Subtitle error attribution, History
  navigation/delete/progress, service auth guard, nonce and rename guards,
  durable modifiedAt, migration flag, RTL subtitle box and positioned cues,
  preferred-language + sibling subtitle folders, pitch single writer, UTF-16
  HTML, A-B loop end resume, progress inset, EQ bypass dim, nav state cleanup.
- Full external test package run passed on the source tree: binding OK
  (source 1.8.3, package 7, 30 build files), **347 tests, 0 failed, 0 skipped**,
  BUILD SUCCESSFUL in 2m 51s (V-29).
- Static metadata: all prebuilt `.so` LOAD segments are 16 KB aligned; libvpx is
  statically linked in NextLib libavcodec (notice valid) (V-30).
- GPL corresponding-source package for NextLib 0.8.4-fsmedia-s1 prepared in the
  chat folder `nextlib-gpl/` (binary AAR + source archive with NextLib v0.8.4,
  FFmpeg 6.0, libvpx 1.13.0 and reconstructed build script; V-32). The script
  rebuilt both ABIs with parity to the shipped natives (V-33).

## What is NOT true or unverified

- L3/L4 runtime and device behavior are NOT RUN (no emulator/device); L5
  release build is NOT RUN (not authorized under AGENT.md).
- The toolchain lives under `~/toolchain` (chat home, not the source tree); a
  fresh sandbox must install JDK/Android SDK again to rerun L2 (V-37..V-40).
  Full suite needs the reduced JVM memory flags recorded in VERIFICATION.md.
- Device-pending items remain: EQ slider semantics (RISK-5), focusable player
  Box interaction (RISK-6), responsive chrome layouts (RISK-7), RTL/insets/
  LoudnessEnhancer (DEV-1..DEV-3), pitch soak (RISK-3), SAF flow (BUG-11),
  AUDIT-F3 visuals/loop (BUG-23, BUG-24, DEV-4).
- Open/dev-only audit items: DEV-5 (decoder probe on real hardware), BUG-21
  and BUG-22 device checks, RISK-9 (NextLib 0.8.4 vs Media3 1.11.1 ABI),
  RISK-10 (source package is ready, but the release host URL is not published/
  confirmed). P2/P3 UI and feature items from the audit are not started.

## Work-unit table

| Unit | Scope | Status |
|---|---|---|
| P0-fix | 6 main-source compile errors fixed | IMPLEMENTED |
| P0-tests | 3 test compile errors + inverted SortDirectionTest fixed | IMPLEMENTED |
| P1.1 | BipolarBandSlider (enabled/sync/zeroFraction/stale closures) + merge enabled/preamp | IMPLEMENTED |
| P1.2 | SAF lifecycle (library dep, atomic remove, checked grant, refresh), DiskCacheManager protection, ScanCoordinator skip | IMPLEMENTED |
| P1.3 | backgroundOpacity save, currentKeyNow guard, focusable keyboard Box, mode-6 gate, AppRoot pending clear | IMPLEMENTED |
| P1.4 | pitch chain generation guard + playback looper, IO retry dispatch, retry feedback | IMPLEMENTED |
| P1.5 | case-insensitive tags, identity index cache, real ink-width box, hit-band helper, reset on early return | IMPLEMENTED |
| P2 | VideoTopBar/MiniPlayerBar responsive, SubtitleDelaySheet width, Settings FlowRow, preview clip, friendly codec names, rotate default, coordinator reset | IMPLEMENTED |
| P3 | 6 regression tests, manifest re-bind (package 6), Tests/README 13 modules, licenses/notices hygiene, documents corrections | IMPLEMENTED |
| F1 | Five remaining review defects (strings, subtitle render, weak cache, video transfer, externalPlay gating) | L2 VERIFIED (compiled; suite passed) |
| F2 | Compile blockers found by Gradle + test-package fixes; package 7 | L2 VERIFIED (343 tests passed) |
| F3 | AUDIT-F3 P0/P1 bug fixes + selected low items + 4 new regression cases | L2 VERIFIED (347 tests passed, V-29) |
| V-36 | Silent-player follow-up (BUG-25, BUG-26) | L2 VERIFIED (46 tests, V-36) |
| R1 | Deep-review fixes H1-H7, M1-M16, L1-L11 | L2 VERIFIED (compiled; V-40) |
| R2 | H2 fail-fast decoder probe, M2 atomic voice+pitch, missing regression tests (H1-H4, M13, M15, BUG-25, M2, M5) | L2 VERIFIED (362 tests, V-40) |

## Top blockers

1. No L3/L4 device checks yet (no emulator/device).
2. Toolchain is temporary in `/tmp`; reinstall needed in a fresh sandbox.
3. `RISK-2` — bundled license texts still need an upstream diff on the release
   host.

Links: [ARCHITECTURE.md](ARCHITECTURE.md) · [ISSUES.md](ISSUES.md) ·
[VERIFICATION.md](VERIFICATION.md) · [CHANGES.md](CHANGES.md) ·
[PITFALLS.md](PITFALLS.md) · [HISTORY.md](HISTORY.md)
