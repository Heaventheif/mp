# HISTORY — dated phase log

Append-only. One line per closed issue (ID, component, finding, fix, evidence) and per phase.

## 2027-01-02 — Phase: nextffmpeg decoders in FS Media

- Source base: the uploaded `fs media.zip` (FS MEDIA 1.8.4, baseVersionCode 41) plus the uploaded
  `nextffmpeg.zip` (nextffmpeg 0.1.0); no earlier `documents/` set existed in the delivered source
  (ISSUES.md DOC-2), so this phase starts the log.
- Work: vendored nextffmpeg core and its five packs under `nextffmpeg/`, `pack-full` packaged by `:app` (D-1, D-2); wired the FFmpeg audio/video renderers into `PlayerFactory`/`PitchRenderersFactory` (D-3, D-4, D-6); build integration (settings, catalog, architecture
  checker, CI step, `nativeBuild` task); notices and About screen; tests; this report set. See CHANGES.md.
- Verification snapshot: see VERIFICATION.md (current rows)
- Closed issues: RISK-2 (archived below); the rest stay in ISSUES.md.

## Archive of closed issues

- RISK-2 — vendored modules pinned to the app's Media3 1.11.1 instead of the library's 1.11.2 (same AGP 9.5.3 / Gradle 9.9.4 toolchain; compileSdk 37 instead of 36) — compile against these versions was the open risk — fixed by nothing (the pin is deliberate, ARCHITECTURE.md D-7) and verified by compilation of `core` (VERIFICATION.md row 5); runtime behaviour of the 1.11.1 API surface stays a device matter (DEV-1).
