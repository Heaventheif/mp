# REPORT — FS Media, ffmedia3 decoders variant

Index and dashboard. Each fact lives in its owning file (ARCHITECTURE.md, ISSUES.md,
VERIFICATION.md, CHANGES.md, HISTORY.md, PITFALLS.md); this page summarizes and links.

## Current phase

2027-01-02 — FFMedia3 decoders in FS Media. Deliverable: the source archive
`fs_media-1.8.4-ffmedia3.zip` (whole source tree, `Tests/`, `documents/`).

## True now

- The four FFMedia3 modules the player needs are vendored as source under `ffmedia3/`
  (ARCHITECTURE.md D-1, D-2), build with the app's toolchain and depend on no app module
  (`python3 tools/check_architecture.py` → `Architecture OK (28 modules)`).
- `PlayerFactory` builds Media3 media sources with FFmpeg's demuxers as the fallback extractors
  and a `PitchRenderersFactory` that composes FFMedia3's audio/video decoders behind the platform
  decoders (`AUTO`) or ahead of them for the track type on the fallback rebuild path (D-3 to D-6).
- The fallback gates are per native library: `PlayerFactory.isFfmpegAudioAvailable()` /
  `isFfmpegVideoAvailable()`; both answer false until the native libraries are built.
- `:media:player` (with the vendored modules and all of its dependencies) and `:feature:about`
  compile (L2, VERIFICATION.md row 5); the new `FfmpegDecoderWiringTest` and the existing
  `Dav1dRegistrationTest` pass under Robolectric (8 tests, 0 failures, row 6).
- A pre-existing bug was found by those tests and fixed: the subtitle-delay wrapper
  `OffsetTextRenderer` also wrapped the video and audio renderers, shifting their render
  position (BUG-1, JVM VERIFIED; device check DEV-3).
- FFmpeg LGPL-2.1 text and the FFMedia3 entry are in the About screen; `THIRD_PARTY_NOTICES.md`,
  `README.md` and the CI workflow cover the native build.

## Not true / unverified

- No FFmpeg native library was built here (no NDK/meson in the sandbox): nothing was decoded
  through FFmpeg, the recipe with NDK 28 was not executed (NATIVE-1, RISK-1, ENV-1), and the
  fallback on a real decoder failure, the demuxer fallback and the delay fix are unverified on a
  device (DEV-1, DEV-2, DEV-3).
- The JVM test package was not run as designed — `Tests/run-tests.py` is missing (TEST-1); the
  two classes ran through a scratch overlay, the other 12 player test classes only compiled.
- Dependency verification stays strict in the delivered tree, but the recorded hash of at least
  one POM no longer matches today's Maven Central (ENV-2, pre-existing): a clean build elsewhere
  may stop there until the metadata is regenerated.
- No APK/AAB, lint, R8 or signing step was run (not authorized).

## Work units

| ID | Unit | Status | Evidence |
|---|---|---|---|
| WU-1 | Vendor FFMedia3 (four modules, scripts, docs, licences; unit tests moved to `Tests/`) | DONE | L1: VERIFICATION.md rows 1, 2, 4 |
| WU-2 | Player wiring (`PlayerFactory`, `PitchRenderersFactory`, `PlayerEngineHost`) | DONE (L2) | rows 5, 6; device items DEV-1, DEV-2 |
| WU-3 | Build integration (settings, catalog, architecture checker, gitignore, CI step) | DONE (L1) | rows 1–3 |
| WU-4 | Notices, About screen, README | DONE (L2 compile, L1 XML) | row 5 |
| WU-5 | Tests: `FfmpegDecoderWiringTest`, library tests moved, `Tests/manifest.json` | two classes DONE; package BLOCKED (TEST-1) | row 6 |
| WU-6 | BUG-1: `OffsetTextRenderer` wraps text renderers only | JVM VERIFIED | row 6; device DEV-3 |
| WU-7 | Report set under `documents/` | DONE | — |
| WU-8 | Source archive | DONE | row 11 |

## Top blockers

1. NATIVE-1 / ENV-1 — build the native libraries (NDK 28.2.13676358, meson/ninja) before
   expecting FFmpeg playback; recipe in `README.md`.
2. DEV-1, DEV-2, DEV-3 — device verification of the fallback, the demuxer fallback and the delay fix.
3. TEST-1 — restore the test runner; ENV-2 — regenerate the verification metadata.

## Links

[ARCHITECTURE.md](ARCHITECTURE.md) · [ISSUES.md](ISSUES.md) · [VERIFICATION.md](VERIFICATION.md) ·
[CHANGES.md](CHANGES.md) · [HISTORY.md](HISTORY.md) · [PITFALLS.md](PITFALLS.md)
