# HISTORY — dated phase log

Append-only. One line per closed issue (ID, component, finding, fix, evidence) and per phase.

## 2027-01-02 — Phase: FFMedia3 decoders in FS Media

- Source base: the uploaded `fs media.zip` (FS MEDIA 1.8.4, baseVersionCode 41) plus the uploaded
  `ffmedia3.zip` (FFMedia3 0.2.0); no earlier `documents/` set existed in the delivered source
  (ISSUES.md DOC-2), so this phase starts the log.
- Work: vendored FFMedia3's common, extractor, audio and video modules under `ffmedia3/` (D-1, D-2); wired the FFmpeg audio/video decoders and the demuxer fallback into `PlayerFactory`/`PitchRenderersFactory` (D-3 to D-6); build integration (settings, catalog, architecture
  checker, CI step; native recipe in README); notices and About screen; tests; this report set. See CHANGES.md.
- Verification snapshot: see VERIFICATION.md (current rows)
- Closed issues: RISK-2 (archived below); the rest stay in ISSUES.md.

## Archive of closed issues

- RISK-2 — vendored modules pinned to the app's versions (Media3 1.11.1 instead of the library's 1.11.2, Kotlin 2.3.21/AGP 9 instead of 2.2.21/AGP 8.13, compileSdk 37 instead of 36) — compile against these versions was the open risk — fixed by nothing (the pins are deliberate, ARCHITECTURE.md D-7) and verified by compilation of the four modules (VERIFICATION.md row 5); runtime compatibility of the 1.11.1 API surface stays a device matter (DEV-1).
