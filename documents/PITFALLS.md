# fs_media — Pitfalls

Reminders for future agents. Each entry: the mistake class, the guard to apply.

## RTL / Arabic resources

- **Invisible RTL marks break naive text tools.** Editing `values/strings.xml`
  (Arabic default locale) with line-based editors or multi-step text replacements
  silently corrupts directional marks.
  Guard: byte-level edits via Python (`open(path,'rb')` + `bytes.replace`),
  verify with a UTF-8 render check; never rely on visual inspection alone.

## Kotlin source and test syntax

- **KDoc containing `*/` in a glob closes the comment early.** Writing
  `setVideo*/clearVideo*` inside `/** ... */` left the rest as top-level code
  and broke compilation. Guard: avoid `*/` inside KDoc; use `setVideo*() / ...`.

- **Kotlin raw strings do not escape backslashes.** `{\an8}` inside `"""..."""`
  is the correct ASS text; writing `{\\an8}` passes two backslashes and fails
  the expected string. Guard: check raw-string tests with the compiler.

- **`substringAfterLast` missing value is a String, not `''`.** Empty character
  literals do not compile. Guard: use `""`.

- **Robolectric views need a real Context.** `SurfaceView(null)` and
  `TextureView(null)` can fail; use `RuntimeEnvironment.getApplication()`.

- **Bundle-based fixture must match the parser contract.** Equalizer parsing
  requires both `freqs` and `range`; a fixture with only `freqs` never exits
  the retry loop. Guard: construct fixtures from the parser's actual keys.

## Test package binding

- **Any change to a module's `build.gradle.kts` (even a comment) invalidates
  `Tests/manifest.json` hashes.** The runner then refuses to overlay.
  Guard: after touching any build file, recompute sha256 and update the manifest
  entry (and bump `packageVersion`) in the same change unit.

- **New test module = three registrations.** A module dir under
  `Tests/tests/` is inert unless the module appears in `manifest.json`
  `modules`, `run-tests.py` `TEST_CONFIGS`, and `MODULE_TASKS`.
  Guard: add all three in one edit; count them in the session checklist.

- **A binding regex must be tested against the real build file text.** The
  delivered runner assumed a literal `versionName = "x.y.z"`; this project
  computes it (`versionName = if (...) baseVersionName ...`), so binding failed
  on every run, silently masquerading as a source problem.
  Guard: when writing any extractor for a build file, run it against the actual
  file and add a fallback; execute `verify_binding()` for real before delivery
  (see VERIFICATION.md V-13).

## Compose / insets

- **Double insets.** Combining `imePadding()` + `navigationBarsPadding()` with
  adjustResize double-counts on API 30+. Guard: ADJUST_NOTHING above API 30,
  RESIZE below; audit every sheet that stacks insets modifiers.

- **StateFlow Boolean vs nullable.** A `StateFlow<Boolean>` starts `false`, not
  "unknown" — so gating on it can stop playback before the preference loads.
  Guard: model unknown states explicitly (`Boolean?` with null = unknown, only
  explicit values decide). See `shouldPauseOnScreenOff`.

## Queue semantics

- **Navigate after the queue is accepted, not when the tap happens.** Acting on
  the tap (stale queue, hidden duplicates collapsed differently) causes the
  black-screen dead end. Guard: navigation waits for `onQueued(ok)`; queue
  built from the same collapsed list the user sees (`collapseCopies`).

## Subtitle rendering

- **Reverse-order deletions need a reverse-capable builder.** Deleting ranges
  sorted descending is correct only with `SpannableStringBuilder.delete`;
  appending with a forward `StringBuilder` cursor after a reverse sort requires
  descending indices and corrupts output. Guard: forward sort + forward cursor
  for plain text, or reverse delete on `SpannableStringBuilder` for spans.

- **A bounded identity cache must not retain the keys strongly.** Storing
  `List<Entry>` in both the cache key and the index kept old subtitle lists
  alive. Guard: hold `WeakReference` keys and keep only the computed index.

- **Filled-glyph outline copies thin out Arabic ligatures.** Drawing the outline
  by re-drawing the text with a stroke pen keeps stroke weight.
  Guard: STROKE join/width on the outline pass; never fill-and-offset.

- **`{\an8}` must anchor top.** A bottom-anchored renderer overlays an8
  subtitles on bottom dialogue. Guard: implement the full nine-position
  anchoring map; an.row != 0 takes the vertical branch.

## Native / JNI

- **A crash flag set by the dying process cannot be cleared by that process.**
  `retryLoad()` only clears the in-process marker after a benign load failure.
  Guard: after any real SIGSEGV, expect a process restart before retry works;
  surface a "Retry native engine" action, not silent recovery claims.

## License compliance

- **Never paraphrase or truncate license texts.** Bundled licenses must be
  authoritative upstream copies, complete, with copyright lines intact.
  Guard: fetch from the canonical source (gpl3/lgpl3/bsd/mit/apache), diff
  against upstream before release; classification (LGPL-2.1+ vs 3.0+) must match
  the actual bundled library variant.

## Scope discipline

- **No tests inside app modules.** `src/test` in an app module violates the
  separation policy and pollutes the delivery archive.
  Guard: every test goes to the external `Tests/` overlay; the delivery ZIP
  must show no `src/test/` (checked with `unzip -l`).

- **Kotlin R classes are per-module.** A string key existing in core/ui does
  not make `R.string.<key>` resolve in feature/settings.
  Guard: after adding UI code that renders strings, run the module-local
  reference check (see VERIFICATION.md V-3) before handoff.

## Static checks without a compiler

- **Regex-level balance/reference checks are NOT compile evidence.** The prior
  phase's "ALL BALANCED OK / TEST BINDINGS OK" badges passed while the tree had
  11 compile errors (Int vs Float, missing imports, unresolvable refs) and an
  inverted test. (VERIFICATION.md V-15.)
  Guard: label every non-compiler check as L1-shape-only; verify claimed fixes
  by direct reading of the exact symbols; demand a Gradle compile before any
  "compiles" claim.

- **When a plan cites exact defects, re-verify each against the real source
  before fixing.** This phase confirmed all 15 audit findings real first
  (V-14), then fixed — no fix was applied on trust.

## View / surface ownership (Media3)

- **Moving an output must detach it from the OLD player too.** Updating only
  the tracker and calling `newPlayer.setVideo*` leaves the old player still
  attached to the surface. Guard: clear the old player's matching `clearVideo*`
  variant before re-attaching on the new player.

- **Never reconstruct a Surface from another view's output.** `Surface(it)`
  does not even compile for a TextureView; `Surface(it.surfaceTexture)` would
  throw pre-layout, leak native surfaces (nothing releases them), and steal a
  surface lifecycle ExoPlayer owns (it attaches its own listeners).
  Guard: track the attached OUTPUT VARIANT (sealed WeakReference refs), replay
  the same variant on rebuild, and override ALL clearVideo* forms — clearing
  only when the cleared target matches.

- **Spanned cue text must stay CharSequence end to end.** `cue.text.toString()`
  compiles and silently wipes every Media3 embedded span (colors, italics,
  ruby) even when ignoreEmbeddedStyling = false.
  Guard: copy into SpannableStringBuilder(text), delete marker ranges in
  REVERSE offset order (span bounds then adjust themselves), map tag-span
  offsets through the deletions.

## Compose state capture

- **pointerInput keyed on a stable key freezes its captured values.** Keying
  on freqText while capturing enabled/onReset kept the double-tap reset dead
  (initial enabled=false) forever.
  Guard: rememberUpdatedState for anything the gesture lambda reads.

- **rememberSliderState seeds once.** External value changes (preset switch,
  reset) never move the thumb without an explicit sync LaunchedEffect.
  Guard: sync when not dragging; also update state.value inside onValueChange.

## Data integrity

- **A cache "clear" is not atomic with its producers.** Deleting the
  transcoded_media dir while Transformer writes into it corrupts playback.
  Guard: inject an isFileProtected predicate from the app graph (keeps module
  boundaries pure) and skip live files.

- **Persisted URIs must be granted first.** Swallowing a persistable-permission
  SecurityException and storing the tree anyway writes a dead URI that fails
  every future scan.
  Guard: checked grant result -> persist + refresh on success, error message
  on failure.

## Audit follow-up guards

- PCM processors must carry trailing partial frames across `queueInput` calls;
  dropping `inBytes % bytesPerFrame` bytes swaps channels into static. Guard:
  carry buffer cleared in onFlush/onReset/destroy.
- Never cache a requested parameter (e.g. `sonicPitch`) before the async post
  is accepted; a null handler or a quit looper would otherwise short-circuit all
  later identical requests.
- Decoder-error attribution must exclude Text/Subtitle renderers as well as
  Video, or a bad subtitle can trigger a full audio-transcode job.
- A glide/seek delta hint and its commit must both be clamped to the media
  bounds; otherwise the UI shows impossible targets.
- Verify license/notice claims against the actual archives (AAR contents,
  strings of bundled `.so`), not against build scripts alone.

## Test and build environment

- **`FakePlayer` values map is a `ConcurrentHashMap`.** Passing `"key" to null`
  throws NullPointerException; omit the key instead. Guard: only add non-null
  initial values in `FakePlayer.create`.

- **Gradle 9.9.4 default 1.5 GiB daemon can be OOM-killed in 4 GiB sandboxes.**
  Run with `--max-workers=1 -Dorg.gradle.jvmargs=-Xmx1024m
  -XX:MaxMetaspaceSize=384m -Pkotlin.daemon.jvmargs=-Xmx512m` (V-39/V-40).

- **The source tree must include `gradle/wrapper/gradle-wrapper.jar`.** Without
  it `./gradlew` fails before Gradle starts; generate it with Gradle 9.9.4
  (`wrapper` task in a temp project) and keep only the jar (V-37).

## Fix-prompts phase reminders

- Millibels vs dB: 100 mB = 1 dB; +6 dB is 600 mB, never 6000. Use `PREAMP_MAX_MB` from `:core:model`.
- `Equalizer.getCenterFreq()` is milliHz; the service already divides by 1000, so the UI gets Hz.
- Never delete SAF items before a MediaStore consent returns OK; keep in-flight locks latched while consent is pending.
- Blocking MediaMetadataRetriever probes cannot be timed out with `withTimeoutOrNull` around a child job; use `BlockingProbeRunner` (detached job + capped stuck probes).
- Do not re-enter `applyPlaybackParameters` synchronously from `onConfigure`; gate native pitch with `nativePitchPending` instead.
- A `pkill -f` pattern that appears in the same shell command kills the shell; use a bracket pattern such as `KotlinCompile[D]aemon`.
- On 4 GiB sandboxes kill stale Kotlin/Gradle daemons and run tests with the reduced memory flags; test JVMs are capped at 768m by `run-tests.py`.
## Lessons from the compared attempt (fs.zip)

- **`kspDebugKotlin` needs metaspace.** With `-XX:MaxMetaspaceSize=320m` the
  `core:database` KSP step failed with `OutOfMemoryError: Metaspace`; use
  `-XX:MaxMetaspaceSize=448m` with `-Xmx768m`.
- **Robolectric custom shadows written in Kotlin `companion object` with
  `@JvmStatic @Implementation` are not registered.** Use a Java shadow class
  (e.g. `ShadowFsEnvironment` for `Environment.isExternalStorageManager()`,
  which throws under Robolectric) or constructor seams in the production class
  (`deleteRequestFactory`, `safDelete`, `sdkInt`, `uriFactory`).
- **Inject system calls at the boundary.** MediaStore consent requests and SAF
  document deletion cannot run on the JVM; constructor lambdas make the delete
  ordering testable without a device.
- **Do not edit Tests/ while a run-tests.py run is in flight.** The runner
  overlays Tests/ onto a temporary copy per run, so new or edited files can
  land in the next module's copy and cause confusing results.
- **Zip extraction in this sandbox can lose or set executable bits.** Set
  `chmod +x gradlew` in the delivered tree.
