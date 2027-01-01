# REPORT — FS Media, nextffmpeg decoders variant

Index and dashboard. Each fact lives in its owning file (ARCHITECTURE.md, ISSUES.md,
VERIFICATION.md, CHANGES.md, HISTORY.md, PITFALLS.md); this page summarizes and links.

## Current phase

2027-01-02 — nextffmpeg decoders in FS Media. Deliverable: the source archive
`fs_media-1.8.4-nextffmpeg.zip` (whole source tree, `Tests/`, `documents/`).

## True now

- nextffmpeg's `core` and its five packs are vendored as source under `nextffmpeg/`
  (ARCHITECTURE.md D-1, D-2); `core` reaches the player through `:media:player`, `:app` packages
  `pack-full`; the modules depend on no app module (`python3 tools/check_architecture.py` →
  `Architecture OK (30 modules)`).
- `PitchRenderersFactory` adds nextffmpeg's `FfmpegAudioRenderer` / `FfmpegVideoRenderer` behind
  the platform renderers (`EXTENSION_RENDERER_MODE_ON`) or ahead of them for the track type on
  the fallback rebuild path (D-3, D-4); media sources and subtitles are unchanged.
- The fallback gates are `PlayerFactory.isFfmpegAudioAvailable()` / `isFfmpegVideoAvailable()`
  (one native library); both answer false until `nativeBuild` ran.
- `nativeBuild` (root build file) drives `nextffmpeg/native/build.sh`; `build.sh` reads the NDK
  version from the app's catalog (D-5); README and the CI workflow cover it.
- `:nextffmpeg:core`, `:media:player` (with all dependencies), `:feature:about` compile and the
  packs configure (L2, VERIFICATION.md row 5); the new `FfmpegDecoderWiringTest` and the existing
  `Dav1dRegistrationTest` pass under Robolectric (11 tests, 0 failures, row 6).
- A pre-existing bug was found and fixed: the subtitle-delay wrapper `OffsetTextRenderer` also
  wrapped the video and audio renderers, shifting their render position (BUG-1, JVM VERIFIED;
  device check DEV-3).
- FFmpeg's LGPL-2.1 text is in the About screen; `THIRD_PARTY_NOTICES.md` lists the components.

## Not true / unverified

- No native library was built here (no NDK/meson in the sandbox): `libnextffmpeg.so` and the
  FFmpeg libraries were never compiled, nothing was decoded through FFmpeg, the recipe with NDK 28
  was not executed (NATIVE-1, RISK-1, ENV-1), and the fallback on a real decoder failure and the
  delay fix are unverified on a device (DEV-1, DEV-3).
- libass ships with `pack-full` but nothing uses it; ASS/SSA keep Media3's text parser (DEBT-2).
- The wrapper's own licence is unknown: the uploaded nextffmpeg source has no LICENSE file
  (DOC-1) — confirm before distributing an APK.
- The JVM test package was not run as designed — `Tests/run-tests.py` is missing (TEST-1); the
  two classes ran through a scratch overlay; the moved library tests only the player module
  compiled.
- Dependency verification stays strict in the delivered tree, but the recorded hash of at least
  one POM no longer matches today's Maven Central (ENV-2, pre-existing).
- No APK/AAB, lint, R8 or signing step was run (not authorized).

## Work units

| ID | Unit | Status | Evidence |
|---|---|---|---|
| WU-1 | Vendor nextffmpeg (core, packs, native, verification; tests moved to `Tests/`) | DONE | L1: VERIFICATION.md rows 1, 2, 4 |
| WU-2 | Player wiring (`PlayerFactory`, `PitchRenderersFactory`, `PlayerEngineHost`) | DONE (L2) | rows 5, 6; device item DEV-1 |
| WU-3 | Build integration (settings, catalog, `nativeBuild`, checker, gitignore, CI step) | DONE (L1, configuration L2) | rows 1–3, 5 |
| WU-4 | Notices, About screen, README | DONE (L2 compile, L1 XML) | row 5 |
| WU-5 | Tests: `FfmpegDecoderWiringTest`, library tests moved, `Tests/manifest.json` | two classes DONE; package BLOCKED (TEST-1) | row 6 |
| WU-6 | BUG-1: `OffsetTextRenderer` wraps text renderers only | JVM VERIFIED | row 6; device DEV-3 |
| WU-7 | Report set under `documents/` | DONE | — |
| WU-8 | Source archive | DONE | row 11 |

## Top blockers

1. NATIVE-1 / ENV-1 — run `./gradlew nativeBuild -PnextffmpegProfile=full` (NDK 28.2.13676358,
   meson/ninja) before expecting FFmpeg playback; recipe in `README.md`.
2. DEV-1, DEV-3 — device verification of the fallback and the delay fix.
3. DOC-1 — confirm the nextffmpeg wrapper licence; TEST-1 — restore the test runner;
   ENV-2 — regenerate the verification metadata.

## Links

[ARCHITECTURE.md](ARCHITECTURE.md) · [ISSUES.md](ISSUES.md) · [VERIFICATION.md](VERIFICATION.md) ·
[CHANGES.md](CHANGES.md) · [HISTORY.md](HISTORY.md) · [PITFALLS.md](PITFALLS.md)
