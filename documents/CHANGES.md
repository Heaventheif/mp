# fs_media — Changes (current phase: P0-P3 remediation + review follow-up)

Source tree only; `Tests/` overlay changes at the end. Format: file path ->
concise description of the actual change.

## Priority 0 — compile blockers

- `app/src/main/java/app/player/FeatureGraph.kt` -> SettingsFeature call moved
  to fully named arguments (scope=appScope was previously consumed by the
  positional `storage` slot) and now passes `library = data.libraryRepo`.
- `app/src/main/java/app/player/shell/drawer/AppDrawer.kt` -> added missing
  imports `layout.Row`, `layout.width`, `material3.Icon`.
- `media/player/src/main/kotlin/app/player/service/PlaybackService.kt` -> added
  missing imports ACTION_SET_PITCH / EXTRA_PITCH / ACTION_RETRY_NATIVE_PITCH
  from SessionContract; retry dispatch moved to Dispatchers.IO.
- `media/player/src/main/kotlin/app/player/playback/engine/SeekFallbackPlayer.kt`
  -> replaced the raw-Surface tracking with a sealed
  `VideoOutputTarget`/`VideoOutputTracker` (WeakReference refs per variant);
  all four setVideo*/clearVideo* overridden (clear only on matching instance);
  `transferVideoTargetTo` re-attaches the SAME variant.
- `media/player/src/main/kotlin/app/player/playback/engine/PlayerEngineHost.kt`
  -> rebuildPlayer() now calls `old.transferVideoTargetTo(newPlayer)` instead
  of the raw-surface transfer.
- `data/library/src/main/kotlin/app/player/data/source/ThumbLoader.kt` -> added
  missing `kotlinx.coroutines.ensureActive` import; added
  `invalidateDiskStats()`.
- `feature/player-video/src/main/kotlin/app/player/feature/video/OutlineSubtitleView.kt`
  -> `styledTextFor(text: CharSequence)` (was String): preserves Media3
  Spanned spans via SpannableStringBuilder copy + reverse-order range
  deletion, strips ALL {\anN} markers (first valid one becomes placement),
  re-applies tag spans at mapped offsets, honors ignoreEmbeddedStyling as
  plain text; `.toFloat()` at the four Int->Float call sites.

## Priority 1

- `feature/player-audio/.../AudioFxScreen.kt` (BipolarBandSlider) -> passes
  `enabled`; syncs sliderState in onValueChange; LaunchedEffect(clamped)
  external sync; rememberUpdatedState for the double-tap closure; zeroFraction
  track math (asymmetric ranges) with offset-positioned active fill and 0 dB
  tick; retry button routed through the VM; retry feedback text.
- `feature/player-audio/.../AudioFxDecisions.kt` -> mergeExternalAudioFx now
  merges `enabled` and `preamp` with the same three-way pattern.
- `feature/player-audio/.../AudioFxViewModel.kt` -> retryNativeEngine lambda
  ctor param; nativeRetryTick state; watcher wakes on retry and refreshes
  eqInfo even while paused; retryNativeVoiceEngine()/clearRetryFeedback().
- `feature/player-audio/.../AudioFxScreen.kt` strings -> `voice_retry_sent`
  (ar/en).
- `feature/settings/build.gradle.kts` -> added `:domain:library` dependency
  (architecture rule allows feature -> domain).
- `feature/settings/.../SettingsFeature.kt` / `SettingsViewModel.kt` ->
  inject MediaLibraryRepository; removeSafTree goes through the library
  (atomic media/permission cleanup); addSafTree triggers library.refresh();
  clearCache emits a result through `cacheCleared` SharedFlow.
- `feature/settings/.../SettingsScreen.kt` -> treePicker persists only after
  a checked persistable grant (error message otherwise); SAF trees displayed
  as decoded folder names (safDisplayName); cache-cleared message driven by
  the completion flow; the five option button Rows became FlowRow.
  (Correction: the 700 ms URL-validation debounce lives here —
  OnlineSubServerStore.kt never contained it; see VERIFICATION.md.)
- `data/prefs/.../DiskCacheManager.kt` -> constructor lambdas
  `isFileProtected` / `onThumbCacheCleared`; clear() skips protected files
  (active transcode writes) and invokes the callback after thumb_cache.
- `media/player/.../transcode/TranscodeRepository.kt` -> exposes
  `isActiveWrite(file)`.
- `data/library/.../ThumbDiskCache.kt` -> `invalidateStats()` resets the
  cached size accounting.
- `app/src/main/java/app/player/DataGraph.kt` -> wires DiskCacheManager with
  transcodeRepository::isActiveWrite and thumbLoader::invalidateDiskStats.
- `data/library/.../ScanCoordinator.kt` -> `continue` after rootAccessDenied
  handling (skips the empty syncSafTree work).
- `feature/player-video/.../VideoPlayerScreen.kt` -> extSubUri failure and
  visibility callbacks guarded by `currentKeyNow == key`; keyboard Box made
  focusable (FocusRequester + focusable + requestFocus); onSaveStyleForVideo
  delegates to mergeGlobalSubtitleStyle (backgroundOpacity now persists).
- `feature/player-video/.../PlayerScreenDecisions.kt` -> new pure helpers:
  `mergeGlobalSubtitleStyle`, `SubtitleBlockBounds`, `subtitleHitBand`.
- `feature/player-video/.../VideoGestures.kt` -> mode 6 gated on
  holdGate.panStarts().
- `app/src/main/java/app/player/shell/AppRoot.kt` -> externalPlay cleared
  whenever the launch job completed (rejection included); pending only when
  the job was cancelled.
- `media/audio-dsp/.../PitchShiftAudioProcessor.kt` (PitchAudioProcessorChain)
  -> monotonic paramGeneration guard replaces the pitch-only check; playback
  thread's Looper captured in applyPlaybackParameters; posts run on that
  looper (never Main); looper-unknown posts skipped; test seam counters.
- `media/subtitle/.../ExternalSubtitle.kt` -> KEPT_TAGS matched
  case-insensitively; stale "normalize" comment removed; the
  LinkedHashMap(List-keyed) index became an identity-keyed bounded cache
  (IdentityIndexCache, 4 slots, synchronized).
- `feature/player-video/.../OutlineSubtitleView.kt` -> background box uses
  the real max line width per alignment (no 90%-wide cinema bar); hit-test
  band computed via subtitleHitBand (bottom-flow blocks only); bounds reset
  on the empty early return.

## Priority 2

- `feature/player-video/.../VideoTopBar.kt` -> BoxWithConstraints: compact
  (<400dp) bar keeps Back/Title/Subtitles/Lock/MoreVert; medium (400-480dp)
  adds Audio+Speed; wide (>=480dp) adds PiP; the overflow menu lists only
  actions NOT on the bar (no duplication).
- `feature/player-video/.../VideoStyleSheets.kt` -> SubtitleDelaySheet card
  widened (narrow=false) + compact button contentPadding.
- `app/src/main/java/app/player/shell/mini/MiniPlayerBar.kt` ->
  BoxWithConstraints hides the decorative TypeBadge under 360.dp (all four
  48dp transport buttons preserved).
- `core/ui/.../SubtitleStyleSheet.kt` -> preview Box clipToBounds + maxLines
  2 on both text layers; bottom-margin slider range aligned to 0f..0.95f.
- `feature/player-audio/.../AudioPlayerScreen.kt` -> MediaMetaLine uses
  friendlyFormatName(mime) (raw MIME subtypes gone); unused
  formatDate/formatSize imports removed.
- `media/player-client/.../FormatNames.kt` -> MIME-only overload
  friendlyFormatName(mime, codecs) extracted; Format overload delegates.
- `core/database/.../Entities.kt` -> VideoPrefsEntity.rotate default 1 -> 0
  (AUTO; schema 10 has no column default, no migration).
- `app/src/main/java/app/player/shell/MediaActionsCoordinator.kt` ->
  confirmDeleteMany resets deleteManyHiddenCopies.

## Review follow-up — remaining defects + L2 verification

- `feature/settings/src/main/res/values/strings.xml` -> repaired mojibake in
  `settings_cache_clear_failed` and `settings_saf_permission_failed` (byte-level
  repair: mojibake text encoded latin-1 and decoded UTF-8).
- `feature/player-audio/src/main/res/values/strings.xml` -> repaired mojibake
  in `voice_retry_sent` the same way.
- `feature/player-video/.../OutlineSubtitleView.kt` -> `ignoreEmbeddedStyling`
  branch now drains deletion ranges in ascending order with a forward builder
  cursor (skips overlaps), instead of reverse-sorted ranges on a forward cursor.
- `media/subtitle/.../ExternalSubtitle.kt` -> `IdentityIndexCache` now stores
  `WeakReference<List<Entry>>` keys and `Index` holds only the prefix array;
  cleared slots are pruned. Previous strong list retention removed.
- `media/player/.../SeekFallbackPlayer.kt` -> `VideoOutputTracker.transferTo`
  takes a `clearOld` callback; `transferVideoTargetTo` clears the old player's
  actual output via the matching `clearVideo*` variant before re-attaching to
  the new player.
- `app/.../AppRoot.kt` -> externalPlay is cleared only when the job completed
  AND `conn.isConnected.value` is still true.
- `media/player-client/.../ExternalSubtitleChoicePersister.kt` -> constructor
  parameter is `private val scope` so `consumeFrom` compiles.
- `data/library/.../MutationOperations.kt` -> empty-character literal `''` in
  `substringAfterLast` missing delimiter replaced with `""` (compile fix).
- `feature/player-video/.../VideoPlayerScreen.kt` -> added `key` and `type`
  extension imports for the preview keyboard handler (compile fix).
- `Tests/manifest.json` -> packageVersion 7 (build-file hashes unchanged).
- `Tests/.../ExternalSubtitleTest.kt` -> raw-string input fixed to
  `{\an8}<i>Bold</i> and {\fs20}plain`.
- `Tests/.../AudioFxViewModelTest.kt` -> fixture Bundle now includes
  `range` int array so `parseEqualizerInfo` yields freqs.
- `Tests/.../VideoOutputTrackerTest.kt` -> KDoc no longer contains `*/`;
  `SurfaceView`/`TextureView` use the Robolectric application context.

## Priority 3 — test package & repo hygiene

- `Tests/run-tests.py` -> data/prefs test config gained Robolectric +
  androidx.test core (for DiskCacheManagerTest).
- `Tests/manifest.json` -> packageVersion 6; feature/settings/build.gradle.kts
  hash updated; all 30 hashes re-verified against the tree.
- `Tests/README.md` -> covered modules list now 13 (feature/player-video added).
- `Tests/tests/.../MediaActionsCoordinatorTest.kt` -> uiState() passes the
  required deleteHiddenCopies parameter.
- `Tests/tests/.../CollapseCopiesTest.kt` -> `hash =` renamed to
  `contentHash =` at all call sites.
- `Tests/tests/.../ExternalSubtitleTest.kt` -> `{\an8}`/`{\fs20}` literals
  escaped for Kotlin; appended ExternalSubtitleCasePreservationTest (3 cases).
- `Tests/tests/.../SortDirectionTest.kt` -> the three inverted assertions
  flipped to match `if (current == tapped) !asc else asc`.
- `Tests/tests/.../AudioFxDecisionsTest.kt` -> three merge cases
  (enabled/preamp kept, owned, untouched fields).
- `Tests/tests/media/player/.../VideoOutputTrackerTest.kt` (NEW) -> variant
  tracking + matching/mismatched clearing across all four forms.
- `Tests/tests/media/audio-dsp/.../PitchAudioProcessorChainGenerationTest.kt`
  (NEW) -> stale ownership post dropped; fresh post applied; no-params
  notification is a safe no-op.
- `Tests/tests/feature/player-video/.../PlayerScreenDecisionsTest.kt` (NEW) ->
  backgroundOpacity merge + subtitleHitBand exclusion of anchored blocks.
- `Tests/tests/data/prefs/.../DiskCacheManagerTest.kt` (NEW) -> clear skips
  protected active-write files; callback invoked; usage counts both dirs.
- `licenses/LGPL-2.1.txt` -> removed (notices and app declare LGPL-3.0+).
- `THIRD_PARTY_NOTICES.md` -> fixed the broken closing fence (newline before
  ```).
- `documents/` -> REPORT/ISSUES/VERIFICATION/CHANGES/HISTORY/PITFALLS/
  ARCHITECTURE updated for this phase, including the corrections required by
  the plan (see VERIFICATION.md V-15 note and CHANGES.md attribution fix).

## Audit follow-up phase (AUDIT-F3)

- `media/audio-dsp/.../PitchShiftAudioProcessor.kt` -> carry buffer keeps a
  split PCM frame across `queueInput` (cleared in flush/reset/destroy); scratch
  direct buffer feeds JNI; `sonicPitch` is claimed only after `Handler.post`
  succeeds and is rolled back when the looper quit.
- `media/player/.../PlayerRebuildSnapshot.kt` -> `withInitialSpeed(liveSpeed)`
  applied to audio rebuilds too (removed `if (wasVideo)` guard).
- `media/player/.../transcode/PlaybackFallbackCoordinator.kt` ->
  `isAudioRelatedAttribution` excludes Text/Subtitle renderers.
- `media/player/.../service/PlaybackService.kt` -> `onCustomCommand` requires
  `isOwnApp(controller)`; NATIVE-1 comment corrected (PlayerFactory still waits).
- `feature/history/.../HistoryScreen.kt` + `HistoryViewModel.kt` -> open the
  player only after `playItems` accepts; delete checks `copyCounts`; resume
  progress bars wired to `positionsFlow`.
- `app/.../AppRoot.kt` -> external-play job checks `externalPlay.nonce` before
  starting; `MediaActionsCoordinator.kt` -> `renameInFlight` guard.
- `data/prefs/.../OnlineSubServerStore.kt` -> migration flag only after success;
  `persistence/VideoPrefsPersistenceCoordinator.kt` -> durable write stamps fresh
  `modifiedAt`; `DiskCacheManager.kt` -> canonical path check before delete.
- `feature/player-video/.../OutlineSubtitleView.kt` -> RTL-safe box bounds
  (`getLineLeft/Right`), positioned cues use inked bounds, border copy strips
  color spans, round stroke cap.
- `feature/player-video/.../OnlineSubtitleController.kt` -> fallback search
  languages; `VideoOverlays.kt` -> `friendlyFormatName` in VideoInfoDialog;
  `VideoGestures.kt` -> clamped seek hint delta; `FormatNames.kt` -> more MIME names.
- `data/library/.../SubtitleFinder.kt` -> preferred-language tie-break and
  `Subs`/`Subtitles` sibling folders; `DataGraph.kt` passes preferred sub language.
- `media/player-client/.../PlayerConnection.kt` -> `setPitchLive()` (no store
  write) and `play()`; `feature/player-audio/.../AudioFxViewModel.kt` uses the
  live-only setter (single writer).
- `core/model/.../SubtitleFormats.kt` -> UTF-16 BOM HTML rejected.
- `feature/player-audio/.../AudioPlayerViewModel.kt` -> A-B loop 60 ms poll,
  resumes playback after track end.
- `core/ui/.../ProgressBar.kt` -> thumb/track inset by thumb radius.
- `feature/player-audio/.../AudioFxScreen.kt` -> effects disabled while master
  bypass is OFF, `rememberUpdatedState(onFinish)`, 48 dp touch target.
- `core/ui/.../SubtitleStyleSheet.kt` -> 48 dp touch target, preview scale/clip fix.
- `app/.../nav/AppNavHost.kt` -> `removeState` for popped entries.
- `README.md` -> CHANGELOG link replaced with existing documents links;
  `documents/ARCHITECTURE.md` -> packageVersion 7.
- `Tests/tests/...` -> new regression cases: Text renderer attribution, preferred
  subtitle language tie-break, UTF-16 BOM HTML, seek-delta clamp (V-29).

## Silent-player follow-up (user report: no audio/video, no logcat error)

- `media/audio-dsp/.../PitchShiftAudioProcessor.kt` `queueInput` -> passthrough
  path copied from `inputBuffer` after its position was set to limit, so every
  normal (non-shifted) buffer produced zero bytes. The whole-buffer path now
  copies through `inputBuffer.duplicate()`; the trailing partial-frame offset
  is `inStart + fromInput` (was computed from the moved position).
- `media/player-client/.../PlayerConnection.kt` -> new `videoOpenPending`
  StateFlow, set before a video `playItems`/`playSingle` request, cleared on
  failure or `release()`.
- `app/.../nav/AppNavHost.kt` -> the video auto-stop effect now skips while
  `videoOpenPending` is true; a second effect clears the flag on
  `Screen.VideoPlayer` or after a 2 s grace period.
- `documents/ISSUES.md` -> BUG-25, BUG-26; RISK-9 updated with the static ABI
  check result.

## GPL corresponding-source package (outside source tree)

- `../nextlib-gpl/` (chat workspace) -> binary `nextlib-media3ext-0.8.4-fsmedia-s1.aar`
  + POM copied from `local-maven`; unmodified upstream archives NextLib v0.8.4,
  FFmpeg 6.0 and libvpx 1.13.0; `LICENSE-GPL-3.0.txt`; `build_ffmpeg_s1.sh`
  reconstructed from the configure flags embedded in the shipped `.so` files;
  README; `SHA256SUMS`; packed as
  `nextlib-media3ext-0.8.4-fsmedia-s1-corresponding-source.tar.gz` (V-32);
  script rebuilt both ABIs with parity to the shipped `.so` (V-33).
- `documents/ISSUES.md` RISK-10 -> source package prepared, still unpublished.
- Release archive `fs.zip` deleted at the user's request and replaced by
  `fs media.zip`: `review_v3` source and build files plus
  the `nextlib-gpl/` folder with NextLib, FFmpeg, libvpx sources, build script and
  GPL-3.0 text (V-34).
- Clean source archive `fs2.zip`: `review_v3` text source, Gradle text files and
  the `local-maven/` folder (NextLib and AV1 decoder AAR/POM files needed to build
  the APK); no `nextlib-gpl/` folder, no `gradle-wrapper.jar` and no test material
  (V-35). `local-maven/` was added back at the user's request because the APK
  cannot be built without it.

## Deep review follow-up (1.8.3, package 7)

- `media/player/.../TranscodeSessionBridge.kt` -> preflight job is tracked and
  cancelled by `cancelPendingTranscode`; a second stale-item/release check runs
  after `hasEnoughSpace()` (H1).
- `media/player/.../PlaybackParamsAuthority.kt` -> `onAudioFxPitch`,
  `onSpeedRequest`, `onRestoredVideoSpeed` reject NaN/Infinity/<=0 (H3);
  `PlaybackService` clamps `ACTION_SET_DELAY` extras to +/-30 s.
- `media/player/.../DegradedPlaybackRecoverer.kt` +
  `SmartMediaPlayerManager.kt` -> `clearSessionFallbacks` also clears sticky
  audio/video track-type disables (H4).
- `media/player/.../SeekFallbackPlayer.kt` -> `VideoOutputTracker.transferTo`
  re-attaches view/holder/texture targets even while their surface is invalid
  (H5).
- `feature/player-audio/.../AudioPlayerViewModel.kt` -> A-B loop reads the live
  controller position instead of the 500 ms mirror (H6).
- `feature/player-video/.../VideoGestures.kt` -> swipe-to-seek anchors to the
  drag-start position and duration; full-drag distance scales with height (H7).
- `media/audio-dsp` -> deterministic formant policy in `PitchCore` (M1), voice +
  pitch pushed together from `AudioFx.apply` (M2), `carrySize` reset on EOS (M3),
  `planarOut_` sized up front for flush (M4), non-direct/odd-offset input copied
  into scratch (M5), stale "native" fallback cleared after retry (L1/BUG-22).
- `media/player-client` -> broader video-decoder error matching and
  `lastVideoError` reset (M6); cues cleared on disconnect (M16); subtitle track
  key disambiguator with legacy fallback (L8); transcode output check uses
  canonical path + separator (M13); `playNext` refuses mixed audio/video queues
  (M14).
- `media/player/.../SubtitleDelayHandler.kt` -> live bitmap-track re-check in the
  delayed reload guard (M7); `feature/player-video/.../OutlineSubtitleView.kt` ->
  explicit RTL/LTR text direction and full vertical box padding (M8);
  `SubtitleOverlaySync.kt` -> sleeps to the next cue boundary instead of 100 ms
  polling (M9); `data/library/.../SubtitleFinder.kt` -> Subs/Subtitles siblings
  scanned via MediaStore and SAF (M10).
- `VideoSubtitleUiState.kt` / `VideoPlayerViewModel.kt` -> only changed size or
  color fields become per-video overrides (M11); `SubtitleStyleSheet.kt` ->
  saveable local state and full-range preview margin (M12).
- `media/subtitle/.../ExternalSubtitle.kt` -> extra HTML entities and numeric
  references decoded; ASS {\i1}/{\b1}/{\u1} mapped to inline tags (L6).
- `AudioFxStore.kt` -> bass/virt clamped and unknown preset falls back to flat
  (L2); `AudioFxScreen.kt` -> Pitch uses `SLIDER_STEPS`, has a 1.00x reset, and
  voice presets are disabled under Sonic fallback (L3); `AudioFxViewModel.kt` ->
  persistence writes chained FIFO (L11).
- `SettingsScreen.kt` -> centered delay FlowRow, sorted SAF trees, confirm before
  clearing the URL by empty save (L9); `MainActivity.kt` -> no portrait lock for
  external video VIEW launches (L10); `ResumeTracker.kt` -> duration refreshed on
  cross-item seek (L4); `TranscodeForegroundService.kt` -> notification cancel
  clears the attempt (L5); `VideoPlayerScreen.kt` -> focus re-requested after a
  sheet closes (L7); `AppRoot.kt` -> nonce guard before clearing external play
  (M15); `PlayerEngineHost.kt` outdated comment fixed.
- No JDK/Android SDK in this sandbox at edit time: L2 was NOT RUN there;
  `python3 tools/check_architecture.py` passes (24 modules).

## H2/M2 finish and L2 verification (1.8.3, package 7)

- `gradle/wrapper/gradle-wrapper.jar` -> added (generated by Gradle 9.9.4); the
  source archive had no wrapper jar, so `./gradlew` could not start.
- `media/audio-dsp/.../PitchShiftAudioProcessor.kt` -> voice parameters and
  pitch now share one atomic snapshot (`setVoiceAndPitch`), read once per
  `queueInput` (M2); native JNI calls go through an internal `PitchNativeOps`
  factory (default delegates to `PitchShiftNative`) so JVM tests can exercise
  buffer and preset behavior without the native library.
- `media/player/.../AudioFx.kt` -> non-video path uses `setVoiceAndPitch`.
- `media/player/.../TranscodeEnvironment.kt` + `TranscodeServiceEnvironment.kt`
  -> `hasPlatformAudioDecoder(uri)` probes audio tracks with MediaExtractor and
  MediaCodecList REGULAR_CODECS on the IO scope (bounded 10 s).
- `media/player/.../TranscodeSessionBridge.kt` -> preflight fails fast with
  `audio_decoder_unsupported` + playWithoutAudio when no audio track has a
  platform decoder; re-checks release/item after the probe (H2/BUG-21).
- `core/ui/.../TranscodeFailureReason.kt` + `values`/`values-en` strings -> new
  honest failure message for `audio_decoder_unsupported`.
- `app/.../AppRoot.kt` -> extracted `shouldClearExternalPlay` nonce/connection/
  cancellation guard for M15 testability.
- `Tests/tests/...` -> new regression tests: H1 cancel during preflight and H2
  fail-fast (`TranscodeSessionBridgeTest`), H3 invalid speed/pitch/restore/hold
  (`PlaybackParamsAuthorityTest`), H4 track-type reset (`SessionFallbackResetTest`),
  M13 canonical output check (`TranscodeOutputTest`), M15 nonce clear
  (`ExternalPlayClearTest`), BUG-25/M2/M5 buffer+snapshot cases
  (`PitchShiftAudioProcessorBufferTest`).
- Toolchain installed under `~/toolchain` (JDK 21.0.5, Android SDK platform
  37.1, build-tools 37.0.0/36.0.0, platform-tools 37.0.3, NDK 28.2.13676358,
  CMake 3.31.0) and Gradle 9.9.4; full test package passed (V-40).

## About back button fix (1.8.3, package 7)

- `app/.../shell/nav/AppNav.kt` -> new `AppBackStack.selectDrawerDestination`:
  About opens with `push` on top of the current screen, root sections still use
  `openRoot`.
- `app/.../shell/nav/AppNavHost.kt` -> drawer selection uses
  `selectDrawerDestination` (About was a depth-1 root, so `pop()` returned
  false and both the header back arrow and system back did nothing).
- `app/.../shell/nav/Destinations.kt` -> `navigateBack` falls back to
  `Screen.VideoLibrary` when `pop()` fails (old saved stack with only About).
- `Tests/tests/app/.../shell/nav/DrawerNavigationTest.kt` -> 3 tests: About
  returns to the previous screen, no duplicate About, root sections replace.
- Full suite rerun: 365 tests, 0 failed (V-42).

## Debug APK build (1.8.3, package 7)

- User-requested debug build only (not release): `:app:assembleDebug` ->
  `app/build/outputs/apk/debug/app-debug.apk`; copy at project root
  `fs-media-1.8.3-debug.apk` (37.4 MB, debug-signed, arm64-v8a + armeabi-v7a +
  x86_64 natives). No source or build-file changes. Evidence: V-43.

## Fix-prompts phase (1.8.3, package 8)

- `core/model/.../AudioFx.kt` -> single `PREAMP_MAX_MB = 600` (+6 dB); `media/player/.../AudioFx.kt`, `data/prefs/.../AudioFxStore.kt` and `feature/player-audio/.../AudioFxScreen.kt` use it (no 6000 preamp literal).
- `feature/player-audio/.../AudioFxScreen.kt` -> `formatBandFrequency(freqHz)` no longer multiplies by 1000; `core/model/.../EqualizerInfo.kt` comment says Hz; `AudioFxDecisionsTest` updated (60 Hz / 3600 Hz / 14000 Hz).
- `tools/relay_test_client.py` -> deleted (unrelated API-key relay script). No git history was available to attribute it.
- `domain/library/.../MediaActions.kt` -> `DeleteManyOutcome.deferredSafKeys`; `data/library/.../actions/AndroidMediaActions.kt` -> SAF deletions run only after MediaStore consent is OK (API 30+ and API 29 fold); `app/.../MediaActionsCoordinator.kt` -> persists deferred SAF keys, deletes them only on RESULT_OK, keeps deleteInFlight/deleteManyInFlight/renameInFlight latched while consent is pending; `app/.../MediaItemActions.kt` -> `pendingDeleteManySafKeys` rememberSaveable.
- `media/player-client/.../PlayerQueueController.kt` -> `settings.setSession` and `resetResumeForStartOver` failures are logged and never fail an already-started play (cancellation still propagates).
- `data/library/.../BlockingProbeRunner.kt` (new) -> detached job + bounded await + stuck-probe cap (2); used by `SafDurationProbe` (replaces the single-thread-limitedParallelism timeout) and `ExternalPlayResolver` (`resolve`/`probeHasVideo` are suspend and bounded).
- `feature/player-video/.../OutlineSubtitleView.kt` -> positioned cues (positionFraction or left/right \an column) use a tight layout width (`min(widthPx, ceil(desiredWidth)+2)`) for text and border layouts.
- `media/subtitle/.../ExternalSubtitle.kt` -> `activeEntriesAt` returns separate entries; `SubtitleOverlayController`/`PlayerConnection` expose `externalSubtitleEntriesAt`; `SubtitleOverlaySync` builds one `SubtitleCue` per entry (no newline join).
- `media/subtitle/.../ExternalSubtitle.kt` -> `assOverrides` parses each {\...} tag (keeps \anN, maps \i/\b/\u 1/0, drops the rest) and strips vector drawing text between \pN and \p0; `{\pos}`/`{\pbo}`/`{\bord}`/`{\blur}`/`{\b700}` are not confused with \p/\b.
- `app/src/main/AndroidManifest.xml` -> declares `READ_MEDIA_VISUAL_USER_SELECTED`; `core/android/.../StorageAccess.kt` -> requests it with video+audio on API 34+, `hasPartialVideoAccess`, `hasAnyMediaPermission` includes partial access, `videoReselectPermissions()`; `app/.../AppPermissions.kt` -> `partialVideoAccess` state + `reselectVideos()`; `LibraryShell`/`LibraryToolbar`/`NavShell`/`Destinations`/`AppNavHost` -> "Reselect videos" row with ar/en strings.
- `media/audio-dsp/.../PitchShiftAudioProcessor.kt` -> `nativePitchPending` gate keeps native pitch bypassed from `onConfigure` until the chain confirms (applyPosted or synchronous applyPlaybackParameters); `shiftingPitchNow` test seam; `media/player/.../PlaybackParamsAuthority.kt` -> `onManualPitch(pitch)` applies `setVoiceAndPitch(null, pitch)` for audio only; `PlayerEngineHost` wires the processor; `PlaybackService` ACTION_SET_PITCH calls `onManualPitch`.
- `feature/player-video/.../OnlineSubtitleController.kt` -> reads `sendFingerprintEnabled()` first, passes `includeHash` to `collectMetadata`, recomputes cached no-hash metadata when the setting turns on; `OnlineSubtitleGate`/`OnlineSubtitleDepsFactory`/`VideoMetadataCollector` accept `includeHash`.
- `feature/player-video/.../VideoPlayerScreen.kt` -> removed shadowed inner `anySheetOpen` (showMenu now included).
- `feature/settings/.../SettingsScreen.kt` -> empty-save confirm only when a saved URL/token exists; token field uses Password keyboard with autocorrect off.
- `app/src/main/java/app/player/shell/drawer/AppDrawer.kt` -> RTL-aware hairline x.
- `Tests` -> package 8; new/updated regression tests for preamp clamp, frequency format, cancelled bulk consent, stuck probe timeout, ASS override parsing, format-recovery double pitch, manual pitch authority; `run-tests.py` gives app tests Robolectric/xunit core and caps every test JVM at 768m.
- `data/library/.../AndroidMediaActions.kt` -> test seams `deleteRequestFactory` and `safDelete` (adopted from fs.zip); new `AndroidMediaActionsDeleteManyTest` checks that API 30 consent defers SAF deletes, SAF-only batches delete directly, a failed request falls back, and SAF delete failures are counted.
- `data/library/.../repo/SafDurationProbe.kt` -> the row query is skipped once the stuck-probe cap is reached (was: loop broke per item but re-queried rows in the next batch); new `SafDurationProbeStuckTest` (Robolectric + Room) covers the hanging probe, the cap and the skipped query.
- `media/player-client/.../PlayerQueueController.kt` -> `persistPlaySession(settings, contextTag, mediaKey, log, label)` helper used by playItems and playSingle; new `PlaySessionPersistenceTest` covers swallowed failure, logged failure and propagated cancellation.
- `Tests` -> feature/player-video test config gains coroutines.test, Robolectric, androidx.test.core and Android resources; new tests: `PartialMediaAccessDecisionsTest` + Java `ShadowFsEnvironment` (prompt 10), `VideoMetadataCollectorHashTest` (prompt 13, file never opened when hashing is off), `OnlineSubtitleControllerHashTest` (flag read first, cache recomputed when the setting turns on). All ported from fs.zip and adapted to this tree; `hasPartialVideoAccess` is the method name here.
- `gradlew` -> executable bit set in the workspace copy.

## Probe slot accounting (BUG-38)

- `data/library/src/main/kotlin/app/player/data/BlockingProbeRunner.kt` -> one
  atomic per-probe state; abandoned (timeout or cancelled) probes are counted.
- `Tests/.../data/BlockingProbeRunnerTest.kt` -> cancellation regression case;
  test package 9.

## Review follow-up (BUG-39..BUG-45)

- Files and behavior: see `ISSUES.md` BUG-39..BUG-45.
- `Tests/` -> JSON-body case in `SubtitleFormatsTest`, VTT identifier case in
  `ExternalSubtitleTest`.

## L0 review fixes (BUG-46..BUG-51, package 10)

- `PitchAudioProcessorChain.applyPlaybackParameters` -> `nativeExpected` also
  requires `shifter.active`; an unconfigured path keeps Sonic on pitch after a
  runtime native reload.
- `MutationOperations.recoverLocked` -> a candidate row with the same key and the
  final name (in-place MediaStore rename) clears the journal.
- `MutationOperations.renameInner` -> keeps the journal when `renameKeyEffects`
  fails so the recorded-newKey recovery retries it.
- `VideoSubtitleUiState.withStyleSavedForVideo` -> size/color equal to the global
  style clears the per-video override (`null`).
- `OutlineSubtitleView` -> `subtitleBackgroundPad(textSizePx)` and flow start
  shift so background boxes keep a font-sized padding and end at the margin.
- `BlockingProbeRunner` -> slot reserved atomically at start, released by the
  probe coroutine on return (also after timeout/cancel or `Throwable`).
- `TranscodeRepository` -> `finishedOutputs` and `isProtectedOutput` compare
  canonical paths.
- `MediaActionsCoordinator` -> resumed bulk delete runs under the held lock;
  cancelled delete shows new `delete_cancelled` string (ar/en).
- `Tests` -> package 10; new cases in `BlockingProbeRunnerTest`,
  `MutationRecoveryTest`, `PitchAudioProcessorChainGenerationTest`,
  `PlayerScreenDecisionsTest`, `TranscodeRepositoryTest`,
  `MediaActionsCoordinatorTest`.
- Not changed: `parseTtml` `break` (in Kotlin it exits the enclosing `while`, not
  the `when`); `nextExternalBoundaryMs` linear scan kept (low impact).

## Subtitle style simplification and dead-code cleanup (2026-12-26)

- `core/ui/.../SubtitleStyleSheet.kt` -> only text color, font size %, outline color, outline size %; applied immediately; no preview, sliders or buttons.
- `core/model/.../SubtitleStyle.kt`, `data/prefs/.../SubtitlePrefsStore.kt` -> removed bottom margin, background opacity and ignore-embedded fields; percent step helpers.
- `feature/player-video` (VideoOverlays, SubtitleOverlaySync, OutlineSubtitleView, VideoSheets, VideoPlayerScreen) -> text and outline scale from the fitted video height; PiP 1.7x boost and 11sp floor removed; background drawing removed.
- Dead code removed: unused functions/DAO query/status flow/cue-store members, unused imports and strings, app strings that only shadowed library strings.
- `Tests/` -> PlayerScreenDecisionsTest updated; unused test imports removed.
- All four subtitle settings are global (per-video size/color overrides removed from player state; DB columns kept, unused). Embedded styling is always ignored: `OutlineSubtitleView` draws plain text and keeps only `{\anN}` placement.
- Version 1.8.3 -> 1.8.4 (`baseVersionCode` 40 -> 41); test manifest re-bound (package 11); `TESTS.md` now points to `Tests/`.
