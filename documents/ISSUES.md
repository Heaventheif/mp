# fs_media — Issues

Only unresolved items. Closed items are archived in HISTORY.md. Grouped by
category, severity first. `IMPLEMENTED` = code edited and L2 suite passed where noted;
L3/L4 device behavior is still pending.

## ENV — environment

None open in this session. The temporary `/tmp/toolchain` is not persistent;
see VERIFICATION.md environment log.

## TEST — test package

| ID | Item | Status |
|---|---|---|
| TEST-1 | Changed-module runs V-63..V-66 passed after the L0-review fixes (162 tests, 0 failed); last full-suite runs remain V-52..V-55 (393 tests). BUG-39..BUG-45 and H1-H5 still lack package tests; full-suite rerun pending | OPEN |

## NATIVE — JNI / NDK

| ID | Component | Path / symbol | Evidence | Sev | Status | Next action |
|---|---|---|---|---|---|---|
| NATIVE-1 | pitch DSP | `media/audio-dsp/.../PitchShiftNative.kt` `retryLoad()` | Clears in-process crash marker only; a real SIGSEGV still requires process restart | M | IMPLEMENTED | Device test: crash -> restart -> retry button path |

## BUG — functional defects (fixes implemented, awaiting verification)

| ID | Component | Path / symbol | Expected behavior | Sev | Status | Next action |
|---|---|---|---|---|---|---|
| BUG-1 | external VIEW cold start | `app/.../nav/AppNavHost.kt` `externalPlayPending` + `AppRoot.kt` | Pending clears when the launch job completes (rejected included), stays only on cancellation; stale intents are now nonce-guarded (V-29) | H | IMPLEMENTED | Device: two quick external intents |
| BUG-2 | playAt black screen | `player-client/.../PlayerQueueController.kt` `onQueued(ok)` + `HistoryScreen.playFrom` | Navigation only after queue acceptance (History now also awaits playItems, V-29) | H | IMPLEMENTED | Device: History tap with rejected queue |
| BUG-3 | subtitle choice loss | `player-client/.../ExternalSubtitleChoicePersister.kt` | Choice survives player rebuild; buffers drain | H | IMPLEMENTED | L2: ExternalChoicePersisterDrainTest |
| BUG-4 | hold-seek rewind loop | `player-client/.../HoldSeekController.kt` | Rewind stops at 0 | M | IMPLEMENTED | L2: HoldOwnershipTest extension |
| BUG-5 | subtitle markup stripped | `media/subtitle/.../ExternalSubtitle.kt` | `<i>/<b>/<u>` (any case) and `{\anN}` retained | M | IMPLEMENTED | L2: ExternalSubtitleTest + CasePreservationTest |
| BUG-6 | an8 subtitle overlap | `feature/player-video/.../OutlineSubtitleView.kt` | Top-anchored cues don't sit on bottom dialogue; hit band excludes them | M | IMPLEMENTED | Visual device check + PlayerScreenDecisionsTest |
| BUG-7 | M19 forced 1x speed | `media/player/.../PlaybackLogic.kt` | Audio playback honors saved speed | M | IMPLEMENTED | L2: StartOverResumeTest |
| BUG-8 | thumb black frames | `data/library/.../ThumbLoader.kt` | ~1s frame samples, retries reset | L | IMPLEMENTED | L2: LibraryLogicTest |
| BUG-9 | stale speed clobber | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` chain | A posted ownership change can never revert newer speed; runs on the playback thread | H | IMPLEMENTED | L2: PitchAudioProcessorChainGenerationTest |
| BUG-10 | cache deletes live transcode | `data/prefs/.../DiskCacheManager.kt` | Protected active-write files survive clear() (canonical path check added, V-29); callback resets thumb stats | H | IMPLEMENTED | L2 passed (V-27, V-29) |
| BUG-11 | dead SAF trees | `feature/settings/.../SettingsScreen.kt` treePicker | Tree persisted only after a checked persistable grant; failure surfaces | M | IMPLEMENTED | Device: SAF add/remove lifecycle |
| BUG-12 | background opacity lost | `feature/player-video/.../PlayerScreenDecisions.kt` | mergeGlobalSubtitleStyle carries backgroundOpacity | M | IMPLEMENTED | L2 passed (V-27, V-29) |
| BUG-13 | track-skip subtitle wipe | `feature/player-video/.../VideoPlayerScreen.kt` | extSubUri callbacks guarded by currentKeyNow == key | M | IMPLEMENTED | Device: skip during slow subtitle parse |
| BUG-14 | stale EQ double-tap | `feature/player-audio/.../AudioFxScreen.kt` | pointerInput closure reads current enabled/onReset; slider syncs to preset switches; 0 dB at real zeroFraction | M | IMPLEMENTED | Device: drag/double-tap/reset on asymmetric band range |
| BUG-15 | merge clobber | `feature/player-audio/.../AudioFxDecisions.kt` | enabled/preamp merged three-way | M | IMPLEMENTED | L2 passed (V-27, V-29) |
| BUG-21 | transcode fallback decoders | `media/player/.../TranscodeSessionBridge.kt` `startTranscodeFallback` + `TranscodeServiceEnvironment.kt` `hasPlatformAudioDecoder` | Transformer uses `DefaultDecoderFactory` (MediaCodec only); on devices without MediaCodec AC3/EAC3/DTS/TrueHD the fallback job fails with the same decoder error and wastes a foreground service slot | H | JVM VERIFIED (V-40) | Device: play AC3/EAC3/DTS/TrueHD with no platform decoder; expect `audio_decoder_unsupported` message and no foreground service start (DEV-5) |
| BUG-22 | retry banner stale | `media/player/.../AudioFx.kt` `equalizerInfo()` + `PitchShiftAudioProcessor.clearStaleFallback()` | After `retryLoad()` succeeds, `processor.fallback` stays "native" until reconfiguration, so the banner stays up | L | JVM VERIFIED (V-40) | Device: retry native engine and check the banner clears (a "next track" notice is not yet shown) |
| BUG-23 | AUDIT-F3 subtitle box/position/border | `feature/player-video/.../OutlineSubtitleView.kt` | RTL box uses getLineLeft/getLineRight; positionFraction uses inked bounds; border strips color spans + round cap | M | IMPLEMENTED | Device: Arabic RTL, WebVTT positioned and colored cues |
| BUG-24 | AUDIT-F3 audio DSP | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` | Partial PCM frame carried across queueInput (cleared on flush/reset); sonicPitch claimed only after a successful post | H | IMPLEMENTED | L2 compile/suite passed (V-29); L4 audio channel/split-buffer device test |
| BUG-25 | silent audio/video (no logcat error) | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` `queueInput` | Passthrough returned an empty buffer: `src` was the input buffer itself and its position was moved to limit before `putBounded`; scratch path computed the trailing-frame offset from the already moved input position. Fix: duplicate view for the whole-buffer path, `inStart + fromInput` for trailing bytes (V-36) | H | IMPLEMENTED | L2 passed (V-36); L4 device playback test |
| BUG-26 | video auto-stop on start | `media/player-client/.../PlayerConnection.kt` + `app/.../nav/AppNavHost.kt` | `LaunchedEffect` called `stopPlayback()` when video item became current before `Screen.VideoPlayer` was pushed. Fix: `videoOpenPending` flag set before the queue lands, cleared on VideoPlayer screen or after a 2 s grace period (V-36) | H | IMPLEMENTED | L2 passed (V-36); L4 device test: play video from Library and History |
| BUG-27 | preamp ceiling + EQ Hz labels | `core/model/.../AudioFx.kt`, `AudioFxScreen.kt` | +60 dB gain bug fixed to +6 dB (600 mB) with one constant; band labels no longer multiply Hz by 1000 | H | JVM VERIFIED (V-44) | Device: EQ screen labels and preamp max |
| BUG-28 | cancelled bulk delete destroyed SAF files | `data/library/.../AndroidMediaActions.kt`, `app/.../MediaActionsCoordinator.kt` | SAF deletions deferred until MediaStore consent returns OK; deferred keys persisted; in-flight locks held while consent pending | H | JVM VERIFIED (V-48) | Device: mixed SAF + MediaStore delete, then Cancel |
| BUG-29 | probe timeout did not work | `data/library/.../BlockingProbeRunner.kt`, `SafDurationProbe.kt`, `ExternalPlayResolver.kt` | Blocking probe runs in detached job; only await() is bounded; stuck probes capped at 2; row query skipped at cap; slot freed when a stuck probe later returns | H | JVM VERIFIED (V-52) | Device: corrupt/cloud SAF file does not stall scanning |
| BUG-30 | subtitle positioning / overlapping cues / ASS overrides | `OutlineSubtitleView.kt`, `SubtitleOverlaySync.kt`, `ExternalSubtitle.kt` | Tight layout width for positioned cues; one SubtitleCue per active entry; combined override blocks parsed tag by tag, \p drawings stripped | H | JVM VERIFIED (V-44, V-47) | Device: positioned/mixed {\an8} cues and ASS signs |
| BUG-31 | Android 14 partial media access | `StorageAccess.kt`, `AndroidManifest.xml`, `AppPermissions.kt`, `LibraryToolbar.kt` | Permission declared, requested on 34+, counted by hasAnyMediaPermission, reselect row added | H | JVM VERIFIED (V-53) | Device: Allow limited access, then Reselect videos |
| BUG-32 | stale preset voice during pitch drag | `PlaybackParamsAuthority.kt` `onManualPitch`, `PlaybackService.kt`, `PlayerEngineHost.kt` | Live drag clears formant/EQ bands and sets pitch atomically for audio; video unchanged | H | JVM VERIFIED (V-47) | Device: drag Pitch from a voice preset on audio and video |
| BUG-33 | double pitch after format fallback | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` | Native pitch stays pending until the chain resets Sonic; test covers DefaultAudioSink order | H | JVM VERIFIED (V-44) | Device: 6ch/PCM8 fallback then stereo playback |
| BUG-34 | movie hash read when fingerprint off | `OnlineSubtitleController.kt`, `OnlineSubtitleDepsFactory.kt`, `VideoMetadata.kt` | Fingerprint setting read first; includeHash skips file hashing; cached no-hash metadata recomputed when enabled | M | JVM VERIFIED (V-53) |
| BUG-35 | play marked failed on DataStore error | `media/player-client/.../PlayerQueueController.kt` | setSession failures logged and swallowed after play starts | M | IMPLEMENTED | L2 compile (V-47) |
| BUG-37 | DataStore session write hidden failure tested | `PlayerQueueController.kt` `persistPlaySession` | Helper extracted; tests cover swallowed failure, logged failure, cancellation | M | JVM VERIFIED (V-52) | Device: play with broken storage |
| BUG-36 | UI/UX small fixes (overflow focus, empty save, RTL drawer) | `VideoPlayerScreen.kt`, `SettingsScreen.kt`, `AppDrawer.kt` | Inner anySheetOpen removed; clear confirm only with saved value; token password keyboard; RTL hairline side | M | IMPLEMENTED | Device: menu focus, settings save, Arabic drawer |
| BUG-38 | probe slot accounting | `data/library/.../BlockingProbeRunner.kt` `run` | A cancelled caller left its hung probe uncounted (reproduced), and a probe finishing at the deadline could keep a slot forever (found by source review, not reproduced); one atomic state now takes and releases each slot once; slot is reserved atomically at start and released by the probe on return (also after `Throwable`) | M | JVM VERIFIED (V-62: data/library 37 tests; V-63: 41 tests; V-56 host harness) | Device: hung probe soak |
| BUG-39 | pitch ownership | `PitchShiftAudioProcessor.kt` `PitchAudioProcessorChain` | reconfigure left voice/pitch bypassed | H | IMPLEMENTED | Host stubs before/after (V-59); add a chain test |
| BUG-40 | rename journal | `MutationOperations.kt` `renameInner` | journal is cleared when rename throws SecurityException | H | IMPLEMENTED | Add test; device consent cancel |
| BUG-41 | mixed delete, API 29 | `MediaActionsCoordinator.kt` | SAF files wait for the last consent | H | IMPLEMENTED | Host stubs before/after (V-60); add coordinator test |
| BUG-42 | consent launch failure | `MediaActionsCoordinator.kt` | locks and pending keys are released | M | IMPLEMENTED | Host stubs before/after (V-60); add coordinator test |
| BUG-43 | cache clear vs transcode | `TranscodeRepository.kt` `isProtectedOutput`, `DataGraph.kt` | finished output survives clear until deleted | H | IMPLEMENTED | Add test; device check |
| BUG-44 | review items M1-M3, M5-M7 | `AppNavHost.kt`, `AudioFx.kt`, `SubtitleApi.kt`, `AppRoot.kt`, `VideoControls.kt`, `AndroidMediaActions.kt` | partial-access banner on video only; video pitch reset; cancel stays cancel; newer external intent wins; seek preview uses swipe anchor; delete seams and API 29 lock | M | IMPLEMENTED | Gradle tests and device pass |
| BUG-45 | small review items | `ExternalSubtitle.kt`, `OutlineSubtitleView.kt`, `SubtitleFormats.kt`, `SubtitleSaver.kt`, `THIRD_PARTY_NOTICES.md` | VTT keywords, box spacing, JSON rejection, legacy media scan, license period | L | IMPLEMENTED | Gradle tests and device pass |
| BUG-46 | native pitch after runtime reload | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` `PitchAudioProcessorChain.applyPlaybackParameters` | `nativeExpected` also requires `shifter.active`: after `clearStaleFallback()` on an unconfigured path, Sonic keeps pitch until `onConfigure()` | H | JVM VERIFIED (V-64) | Device: reload then change speed/pitch |
| BUG-47 | rename journal stuck on in-place rename | `MutationOperations.kt` `recoverLocked` | MediaStore API 29+ keeps the key on rename; a candidate row with the same key and the final name now clears the journal | M | JVM VERIFIED (V-63) | Device: rename on API 29+ then refresh |
| BUG-48 | per-video subtitle reset ignored | `VideoSubtitleUiState.kt` `withStyleSavedForVideo` | Size/color equal to the global value clears the override (`null`) instead of keeping a stale value | M | JVM VERIFIED (V-64) | Device: clear size/color in the sheet |
| BUG-49 | journal dropped after failed durable effect | `MutationOperations.kt` `renameInner` | Journal kept when `renameKeyEffects` fails; the recorded-newKey recovery retries it | M | JVM VERIFIED (V-63) | Device: rename with failing subtitle effect |
| BUG-50 | subtitle background box | `OutlineSubtitleView.kt` `onDraw` | Background padding scales with `textSizePx` (not block height) and the flow shifts by one padding so the last box ends at the bottom margin | L | JVM VERIFIED (helper, V-64) | Device: multi-line background visual |
| BUG-51 | probe/transcode/delete edge items | `BlockingProbeRunner.kt`, `TranscodeRepository.kt`, `MediaActionsCoordinator.kt`, strings | Probe catches `Throwable` and reserves its slot atomically; finished outputs match canonical paths; delete cancel shows `delete_cancelled`; resumed bulk delete keeps the in-flight lock | L | JVM VERIFIED (V-63, V-65, V-66) | Device: hung probe, cache clear, consent resume |

## RISK — refactor / design risks needing re-check

| ID | Component | Path / symbol | Concern | Sev | Status | Next action |
|---|---|---|---|---|---|---|
| RISK-3 | pitch chain handoff | `media/audio-dsp/.../PitchShiftAudioProcessor.kt` | Playback-looper capture + generation guard needs soak under load | M | IMPLEMENTED | Device: speed/pitch changes under load |
| RISK-5 | EQ slider semantics | `feature/player-audio/.../AudioFxScreen.kt` | state-based Slider + BoxWithConstraints track; drag/enable behavior needs device pass | M | IMPLEMENTED | Device: BipolarBandSlider matrix |
| RISK-6 | focusable player Box | `feature/player-video/.../VideoPlayerScreen.kt` | focusable() added on the gesture Box: verify taps still toggle controls on device/TV | M | IMPLEMENTED | Device: tap + keyboard on TV emulator |
| RISK-7 | responsive chrome | VideoTopBar / MiniPlayerBar / SettingsScreen | BoxWithConstraints breakpoints and FlowRow need width/font-scale matrix | M | IMPLEMENTED | Device: 320/360dp portrait, Arabic, large font |
| RISK-8 | identity index cache | `media/subtitle/.../ExternalSubtitle.kt` | Identity-keyed bounded cache now holds `WeakReference` keys and prunes cleared slots; direct GC-release behavior is not unit-tested | L | IMPLEMENTED | L2 suite passed; add a GC test if the cache changes again |
| RISK-9 | NextLib Media3 ABI | `local-maven/.../nextlib-media3ext/0.8.4-fsmedia-s1` | POM declares media3-exoplayer 1.5.1 while the app runs 1.11.1; static check (V-36) found all 68 Media3 member references and all abstract renderer methods resolve against 1.11.1 (`shouldBeSkipped` resolves in `DecoderOutputBuffer`), so no LinkageError is expected; runtime behavior is still unverified | H | UNCONFIRMED | Run L3/L4 decode matrix (AC3/EAC3/DTS/TrueHD/HEVC-10bit/VP9) with R8; rebuild NextLib against 1.11.1 if any runtime error appears |
| RISK-10 | release source-offer text | `about_source_offer_url` + chat folder `nextlib-gpl/` | GPL corresponding source for NextLib is prepared (NextLib v0.8.4 + FFmpeg 6.0 + libvpx 1.13.0 + reconstructed build script, see VERIFICATION.md V-32) but is not yet published at `about_source_offer_url`; the original `tools/ffmpeg-s1/build_ffmpeg_s1.sh` was absent from the tree | M | UNCONFIRMED | Publish `nextlib-gpl/nextlib-media3ext-0.8.4-fsmedia-s1-corresponding-source.tar.gz` on the release host and confirm the URL |
| RISK-11 | transcode probes | `TranscodeServiceEnvironment.kt` | `probe.cancel()` cannot stop a blocked retriever/extractor; no stuck cap | M | OPEN | Move `BlockingProbeRunner` to a shared module (needs approval) |
| RISK-12 | file:// permission | `ExternalPlayViewModel.kt` | Any media permission passes; a wrong-type grant ends in a player error, not the access message | L | OPEN | Decide on device: selected videos may be readable by path |

## DEV — device-only verification

| ID | Component | Concern | Sev | Status | Next action |
|---|---|---|---|---|---|
| DEV-1 | RTL layout | Arabic strings + mirrored chrome after edits | M | IMPLEMENTED | Device locale ar pass |
| DEV-2 | insets | Sheets on API 26-35 range | M | IMPLEMENTED | Device keyboard show/hide matrix |
| DEV-3 | LoudnessEnhancer | OEM availability | L | IMPLEMENTED | Device toggle on affected hardware |
| DEV-4 | AUDIT-F3 playback/UI | Audio keep-speed on rebuild, text-renderer error attribution, History progress bars, A-B loop end resume, EQ bypass dim | M | IMPLEMENTED | L2 passed (V-29); device pass for A-B loop and EQ visuals |
| DEV-5 | transcode fail-fast probe | `ContextTranscodeEnvironment.hasPlatformAudioDecoder` (MediaExtractor + MediaCodecList) must return false on device without the audio decoder and true on supported files | H | JVM VERIFIED (V-40) | Device: AC3/EAC3/DTS/TrueHD file on hardware missing that decoder -> honest message, no service start; supported file still transcodes |

## DEBT — accepted / deferred

| ID | Item | Reason |
|---|---|---|
| DEBT-1 | `VideoPrefs.delayUs` kept in schema | Migration compatibility; removal separately scoped |
| DEBT-2 | `value_multiplier` duplicated string key (settings/core-ui) | Separate R classes per module; intentional |
| DEBT-3 | SeekFallbackPlayer transfer-validity (isValid paths) | Not unit-testable without live surfaces; device-verification item |
