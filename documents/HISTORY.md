# fs_media — History

Append-only. One line per closed issue; phases as dated blocks.

## 2026-12-24 — P0-P3 review-fix phase (source 1.8.3, test package 5)

Phase: implemented the full 5-unit review plan in the source tree and re-bound
the external test package. No L2+ verification was possible in this environment
(ENV-1), so no issue closed to a verified status; nothing archived from ISSUES.md
yet. Delivery: patched source archive + separate tests archive.

- 87 files changed, 15 files added, 1 file removed (`lgpl2_1_license.txt`,
  superseded by `lgpl3_license.txt`). Full map in CHANGES.md.
- Test package: 3 tests updated, 7 new, 1 new module (`feature/player-video`),
  runner + manifest re-bound (packageVersion 5).
- Static checks completed in-session: diff inventory (V-1), brace balance (V-2),
  resource-reference resolution incl. one found-and-fixed miss (V-3), XML
  well-formedness (V-4), test bindings (V-5), manifest hash match (V-6), and a
  real execution of the runner's binding stage against the delivered archives
  (V-13, PASSED).
- Not run and not claimed: lint/detekt, Gradle compile, test-package execution,
  instrumentation, device, release (V-7..V-12, all blocked or not run per
  AGENT.md).

Closed-issue archive:

- TEST-2 (Tests/run-tests.py `verify_binding`): the delivered runner's version
  regex could not match this source's `versionName = if (...) baseVersionName ...`
  declaration, so binding always failed; fixed with a `val baseVersionName` fallback
  and verified by executing the real `verify_binding()` against the delivered
  archives (V-13).

Remaining findings stay in ISSUES.md under their category with status
`IMPLEMENTED`, `BLOCKED`, `UNCONFIRMED`, or device-pending.

Historical verification snapshots: none before this phase (first report
baseline created here).

## 2026-12-24 — P0-P3 remediation phase (source 1.8.3, test package 6)

Phase: an external audit proved the previous phase's tree did not compile
(11 main-source compile errors across 6 files, 3 test compile errors, 1
inverted test). This phase implemented the full remediation plan: Priority 0
(all compile/test blockers), Priority 1 units 1.1-1.5, Priority 2 responsive
chrome, Priority 3 tests + manifest re-bind + repo hygiene. Delivery: patched
source archive + separate tests archive (package 6).

- Test package: 4 test files fixed/updated, 6 new regression test files added,
  data/prefs config gained Robolectric; manifest re-bound to package 6 with the
  new feature/settings build hash (all 30 hashes verified in-tree).
- Static checks this phase: defect re-verification of all 15 audit findings
  (V-14, all confirmed real before fixing), tokenizer-level balance on 35
  files (V-16), resource resolution (V-17), test bindings (V-18),
  architecture check (V-19, passes with :domain:library added to
  feature/settings), manifest hash re-verification (V-20).
- V-15 records the correction: the prior phase's V-2..V-6 badges were
  regex-level checks that passed while the tree did not compile; they must not
  be cited as compile evidence.
- Not run and not claimed: Gradle compile, test-package execution,
  instrumentation, device, release (ENV-1 / AGENT.md).

Closed-issue archive (this phase): none — the compile blockers are tracked as
TEST-3/TEST-4 in ISSUES.md at IMPLEMENTED, because compilation (their
strongest verification) has not run here (ENV-1); source-review evidence only
(V-14). Nothing else reached a verified status either.

Remaining findings stay in ISSUES.md (TEST-3/TEST-4, BUG-9..BUG-15,
RISK-5..RISK-8 new this phase; earlier items unchanged).

## 2026-12-24 — Review follow-up + L2 verification (source 1.8.3, test package 7)

Phase: fixed the five remaining review defects, fixed compile/test blockers
found by a real Gradle run, and executed the full external test package with a
temporary JDK 21 + Android SDK 37.1 toolchain.

- Review defects fixed: Arabic mojibake strings (`settings` x2, `player-audio`
  voice_retry_sent), OutlineSubtitleView ignore branch forward-cursor deletion,
  ExternalSubtitle weak-keyed identity cache, SeekFallbackPlayer clearing old
  player output before re-attach, AppRoot externalPlay clear gated on live
  connection (V-21).
- Compile blockers found and fixed: ExternalSubtitleChoicePersister `scope`
  not a property, MutationOperations `substringAfterLast` empty char literal,
  VideoPlayerScreen missing `key`/`type` imports (V-22, V-23, V-24).
- Test package fixes: ExternalSubtitleTest raw escaping, AudioFxViewModelTest
  Bundle range array, VideoOutputTrackerTest KDoc `*/` and Robolectric context;
  manifest bumped to package 7 (V-25, V-26).
- L2 evidence: `:app:compileDebugKotlin` BUILD SUCCESSFUL (V-24); official
  `Tests/run-tests.py --gradle-arg=--max-workers=1` passed with binding OK and
  343 tests, 0 failed, 0 skipped (V-27). L3/L4/L5 remain NOT RUN.

Closed-issue archive:

- ENV-1 (toolchain): sandbox lacked Gradle/Android SDK; temporary `/tmp`
  toolchain installed and L2 run executed (V-24, V-27); not persistent.
- TEST-1 (runner execution): full 13-module run passed (V-27).
- TEST-3 (build blockers): all earlier compile errors plus new follow-up
  compile errors now compile successfully (V-24, V-27).
- TEST-4 (test blockers): ExternalSubtitleTest escape and all other test
  blockers fixed; full suite passed (V-27).
- RISK-1 (OutlineSubtitleView never compiled): module now compiles (V-24,
  V-27); visual device check remains in BUG-6 / DEV items.
- BUG-16 (Arabic strings mojibake): repaired at byte level (V-21, V-27).
- BUG-17 (ignoreEmbeddedStyling forward cursor over reverse deletions): ascending
  range drain implemented (V-21, V-24).
- BUG-18 (ExternalSubtitle strong list retention): WeakReference keys plus
  prefix-only Index (V-21, V-27).
- BUG-19 (video transfer left old player output attached): old output cleared
  through matching clearVideo variant (V-21, V-24).
- BUG-20 (externalPlay cleared while disconnected): clear now requires
  `conn.isConnected.value` (V-21, V-24).

## 2026-12-24 — audit follow-up (AUDIT-F3)

- Deep-audit P0/P1 fixes implemented in the source tree (DSP frame carry and
  sonicPitch claim, audio rebuild speed, Text renderer attribution, History
  navigation, service auth guard, nonce/rename guards, durable modifiedAt,
  migration flag, RTL subtitle box and positioned cues, preferred sub language
  and sibling subtitle folders, pitch single-writer, UTF-16 HTML, A-B loop,
  progress inset, EQ bypass dim, nav state cleanup; see CHANGES.md).
- L2 rerun: binding OK (package 7), BUILD SUCCESSFUL, 347 tests, 0 failed,
  0 skipped (V-29). Both earlier new-test failures were fixed before this pass.
- Static metadata check: all NextLib and dav1d `.so` LOAD segments align to
  0x4000 (16 KB); libvpx VP8/VP9 is statically linked inside NextLib's
  libavcodec.so, so its notice is valid although no media3-decoder-vp9 exists
  (V-30). NextLib Media3 1.5.1 vs 1.11.1 ABI risk remains UNCONFIRMED (RISK-9).
- Open after this phase: BUG-21 (transcode fallback decoders), BUG-22 (retry
  banner), RISK-9, RISK-10, visual P2/P3 features, L3/L4/L5 not run.

- 2026-12-26 RISK-2 (license texts): bundled `res/raw` texts had not been diffed upstream; compared and no change needed (only formatting and one SPDX URL variant differ) (V-57).
