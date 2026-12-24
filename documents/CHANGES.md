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
