# fs_media — Architecture snapshot

Updated by the P0-P3 review-fix phase. Module layout and boundaries are unchanged;
this records the deliberate deviations and binding decisions the phase introduced.

## Module snapshot (unchanged layout)

- `app` — shell: nav, graphs (DataGraph, FeatureGraph, PlaybackGraph), permissions.
- `core/*` — model, database (Room), ui (shared Compose), design, common, android.
- `data/*` — prefs (DataStore), library (Room-backed repo), online (subtitle API).
- `domain/*` — library, playback, settings, subtitles interfaces.
- `feature/*` — about, library, settings, player-audio, player-video.
- `media/*` — player (engine + service), player-client (connection), audio-dsp
  (pitch JNI), subtitle (parsers).
- `Tests/` — external test package (never shipped inside modules).

## Standing requirements (from AGENT.md, still binding)

1. Tests live only in the external `Tests/` overlay; app modules never gain
   `src/test`.
2. No APK/AAB build in this environment.
3. Report set under `documents/` only; no other summary files in the tree.
4. Arabic RTL resource edits are byte-level (see PITFALLS.md).

## Binding decisions (this phase)

| ID | Decision | Rationale |
|---|---|---|
| D1 | FFmpeg classified LGPL-3.0+ (was LGPL-2.1+); About viewer ships full texts | Legal accuracy for the bundled nextlib/ffmpeg variants |
| D2 | External-subtitle choice persists app-scoped (ExternalSubtitleChoicePersister, durableChoiceScope) | Choice survives player rebuilds and process recreation |
| D3 | `shouldPauseOnScreenOff(Boolean?)` — only explicit `false` pauses | Unknown preference must never stop playback (H7) |
| D4 | Queue uses the displayed list (`collapseCopies`) for playAt and restore | Queue content matches what the user saw and tapped |
| D5 | Subtitle outline uses STROKE paint, not filled glyph copies | Arabic ligatures keep stroke weight; removes the thin-render defect |
| D6 | EqualizerInfo immutable model in core/model; stability-pinned | Compose recomposition control for AudioFx UI |
| D7 | CacheManager interface + DiskCacheManager impl in data/prefs | Storage settings decoupled from repo internals |
| D8 | Pitch DSP commands go through the connection command channel (ACTION_SET_PITCH, ACTION_RETRY_NATIVE_PITCH) | Live control without pipeline teardown |
| D9 | Keyboard-aware sheets: API 30+ ADJUST_NOTHING, below RESIZE | Avoids double insets on modern window insets |
| D10 | DelayUs deprecated as normalization baseline; kept only as persisted legacy field | New logic keys off globalSubDelayUs + per-video state |

## Deviations

- `PitchShiftNative.retryLoad()` clears the crash marker in-process; a native crash
  still requires the documented restart (see ISSUES.md NATIVE-1).
- `VideoPrefs.delayUs` remains in the schema for migration compatibility; new code
  normalizes with `delayUs = 0L` when comparing (VideoPlayerScreen baseline).
- Settings gained a `value_multiplier` local string duplicating core/ui's key:
  different modules need separate R classes; keys intentionally aligned.

## Test-package binding

- `Tests/manifest.json` `packageVersion` 10; modules 13 (incl.
  `feature/player-video`); all build-file hashes matched at binding time.
- Runner configs: `feature/player-video` uses coroutines.test, Robolectric,
  androidx test core and Android resources (partial-access and online-subtitle
  tests); `data/prefs` uses Robolectric + androidx test core for the
  DiskCacheManager test; `app` uses Robolectric.
- Every overlaid module build file gets a test-JVM cap of `maxHeapSize = "768m"`
  (sandbox memory limit). Two source build files declare `1536m`; the runner's
  trailing 768m cap is the effective value and is intentional.

## Binding decisions (remediation phase)

| ID | Decision | Rationale |
|---|---|---|
| D11 | Video output tracked as a sealed WeakReference target; rebuilds replay the SAME attach variant | No native Surface leaks; Holder/SurfaceTextureListener callbacks re-register; destroyed views GC |
| D12 | Pitch ownership posts carry a monotonic generation and run on the captured playback looper | Stale posts can never revert speed; no cross-thread mutation of the sink's processors |
| D13 | SettingsViewModel owns the SAF lifecycle via MediaLibraryRepository | Atomic media/permission cleanup + refresh; keeps :data:prefs decoupled from :media:player via injected lambdas |
| D14 | ExternalSubtitle index is an identity-keyed 4-slot cache | O(1) per-tick lookup without hashing whole entry lists; bounded retention |
| D15 | Subtitle hit band comes only from bottom-flow blocks | \an8 top cues must not stretch the gesture band over the screen |
