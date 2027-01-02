# Verification of ffmedia3

This document describes how ffmedia3 is checked beyond ordinary unit tests, which properties
have been proved, and what the proofs do *not* cover. Everything here runs on a regular Linux
machine with a host build of FFmpeg; no device and no NDK are needed.

| What | Tool | What is proved or checked |
| --- | --- | --- |
| Frame handle table (`video/frame_table.c`) | CBMC | Bounds, exactly-once destruction, stale/forged handles are harmless |
| Font cmap parser (`ass/font_cmap.c`) | CBMC | Every read of an untrusted table stays inside the table; result invariants; binary search |
| H.264/HEVC packet conversion (`video/nal_stream.c`) | CBMC | Detection stays inside the packet; the conversion writes one start code per unit, inside its bound |
| Decoder lifecycle (playback thread ↔ decode thread ↔ native decoder) | TLA+/TLC | Frames destroyed exactly once, never referenced after destruction, flush/release always complete, no deadlock, lock discipline |
| Thumbnail reader (`ThumbnailReader`) | TLA+/TLC | The frame answered with is the one of its contract; every frame decoded is released exactly once; every request ends |
| Module split (`settings.gradle.kts`, the build files, the component lists) | TLA+/TLC on a model generated from the tree | The module graph is acyclic; every decoder the code names is in the FFmpeg build of its library; what an app ships is closed under the dependencies; a feature without its library falls back to the platform |
| Size arithmetic of the thumbnail scaler (`video/picture_size.c`) | Z3 | No signed overflow; the result fits the box, has even edges, is never scaled up, is tight and keeps the aspect ratio — for every input of the domain |
| Gradle modules | `scripts/desktop-checks/modules_check.py` | Each module compiles alone with only the dependencies it declares; its JUnit tests pass (108 tests) |
| Native libraries | `scripts/desktop-checks/native_split_check.sh` | Each of the four libraries links alone from its own sources with only the libraries of its feature (three with FFmpeg's, the subtitle one with static libass and no FFmpeg library) and exports nothing but `JNI_OnLoad` |
| JNI boundary | `jni_table_check.py`, `consumer_rules_check.py`, `scripts/check-jni.py` | Method tables, registered class and loaded library agree for every library; every class and callback native code reaches by name is kept |
| FFmpeg component lists | `ffmpeg_profiles_check.py` | Every component of `build-native.sh` exists in the FFmpeg source, needs no GPL or external library, and every decoder the code names is built |
| Thumbnail reader through JNI | `jvm_native_test.sh` | The Kotlin reader answers with the right frame of a real test video, through the real extractor and decoder |
| OpenGL ES renderer (`video/gl_renderer.cc`) | Host test under AddressSanitizer | GPU output equals a double-precision CPU model and ST 2084/HLG anchors |
| Demuxer, decoders, scaler, subtitles, fonts | Host tests under AddressSanitizer (`tests/`) | Seek starts at the key frame, thumbnails, chapters and attachments, float PCM, frame registry, AV1, subtitles, fonts |
| The CMake project (`native/ffmedia3/CMakeLists.txt`) | `scripts/desktop-checks/cmake_host_check.sh` | It configures and builds both host executables with libraries of the Debian layout (versioned library files, headers under `include/<multiarch>`), and they pass: the GL renderer test and one line rendered by the harness through the static libass |

`scripts/verify-all.sh` runs all of it and stores the logs; the recorded outcomes of the formal
checks are in `verify/results/`. The individual tools: `verify/run-cbmc.sh <cbmc>`,
`verify/run-tla.sh <tla2tools.jar>`, `verify/picture_size_z3.py <z3 package directory>`,
`verify/picture_size_mutations.py <z3 package directory>`,
`verify/picture_size_differential.py <tree> <z3 package directory>`,
`scripts/run_host_tests.sh` and `scripts/desktop-checks/cmake_host_check.sh`.

## 1. Frame handle table (CBMC)

Decoded frames cross JNI as 64-bit handles. Passing raw pointers would let a Java-side mistake
(releasing a frame twice, drawing a released frame, passing an arbitrary number) free or read
arbitrary memory. The table stores each pointer in a slot and issues
`handle = (generation << 32) | (slot + 1)`; a handle resolves only while its slot is occupied
*and* the generation matches. Releasing a slot bumps its generation on the next acquisition, so
an old handle can never match a new occupant.

`verify/frame_table_harness.c` proves, for **every** sequence of up to 6 table operations with
arbitrary 64-bit handles (live, stale, or never issued):

1. **Bounds** — every slot index is inside the table (CBMC array bounds and pointer checks).
2. **Exactly once** — every pointer the table accepted is destroyed exactly once: never twice
   (no double free) and, after the final clear, never zero times (no leak); nothing else is
   ever destroyed.
3. **Handle validity** — a handle resolves and releases only while it is the live handle of its
   slot; a stale or forged handle resolves to nothing, and a live handle never fails to release.

Result: 160 checks pass (1 s). The proof uses capacity 4; the logic does not depend on the
capacity (the SAT instance grows quickly with it). The destroy callback in the harness
deliberately does not clear the pointer, so the table must free its slots itself.

**Mutation tests** (the harness must fail when the property is broken):

| Mutation of `frame_table.c` | Result |
| --- | --- |
| `resolve()` ignores the generation | 1 of 154 checks fail |
| `release()` does not clear the slot | 5 of 154 checks fail |
| Handle issued without the `+ 1` offset (slot 0 aliases handle index 0) | 5 of 159 checks fail |

## 2. Font cmap parser (CBMC)

The libass font provider parses the `cmap` table of font files to learn which code points a font
covers. Fonts are untrusted input. `ass/font_cmap.c` has no dependencies so that it can be
proved directly; `verify/run-cbmc.sh` runs three harnesses:

* `cmap_harness.c` — **bounds**. For every table of a given length (all contents), every read
  stays inside the table. The table lives in a heap object of exactly its length, so a read past
  the logical length is an out-of-bounds access that CBMC rejects. Loops are unwound to the
  bounds implied by the table length and unwinding assertions prove no loop was cut short.
  Result: 219 (8 bytes), 225 (16), 225 (24), 231 (40) and 231 (72) checks pass, no bounds
  violation and no arithmetic overflow (`verify/results/cbmc-results.txt`).
  For tables up to 24 bytes the complete parser runs with the real range builder; for longer
  tables (40 and 72 bytes) the parser counts ranges instead of building them, which keeps the
  instance small (the 72-byte instance needs about 7 minutes and formula slicing to fit in
  memory). Format 0, the byte encoding, is only reachable for tables of at least 262 bytes and
  is not covered by the proof; its single loop reads `s[6 + c]` for `c < 256` behind that
  length check.
* `cmap_builder_harness.c` — **range invariants** for arbitrary sequences of 5 adds within
  Unicode: sorted, no overlap or adjacency, `start <= end`, and the binary search agrees with a
  linear scan for every code point (301 checks).
* `cmap_growth_harness.c` — the **growth path** (reallocation with doubling capacity) preserves
  the existing ranges (415 checks).

* `cmap_format12_harness.c` — **format 12 group semantics** with the real builder. The bounds
  proof only *counts* ranges for tables long enough to hold a format 12 sub-table, so it never
  looked at them: a group with glyph id 0 and `start == end` (one unmapped code point) used to
  be turned into a bogus 65,536-code-point range, beyond Unicode and out of order. For one group
  with unconstrained `start`, `end` and glyph id the harness proves that it yields at most one
  range, which is never empty and never beyond Unicode; that a lone null-glyph code point maps
  nothing; that with glyph id 0 the first code point is not covered; and that the last covered
  code point maps to a 16-bit glyph id. The format is concrete, so the instance is small. The
  same file runs as a plain native test over 200,000 pseudo-random groups when compiled without
  CBMC (`scripts/run_host_tests.sh`). The CBMC proof passes as well (256 checks,
  `verify/results/cbmc-results.txt`). Its configuration needs one detail: the harness calls the
  binary search `ff_cmap_ranges_contain()` over the result, and that loop must have an unwinding
  bound like every other loop — without it CBMC unwinds it indefinitely and the proof grows past
  4 GB without reaching the solver (with the bound it takes well under a second).

Since the parser only modifies its ranges through `ff_cmap_builder_add()`, the builder properties
hold for every table the parser accepts.

The proofs found and fixed real issues: an `end + 1` overflow for `end == UINT32_MAX` in the
adjacency test, out-of-Unicode ranges from malformed format 6/10 tables, and three signed
overflow sites in the format 12 arithmetic.

## 2b. H.264/HEVC packet format conversion (CBMC)

Containers do not keep the extradata and the samples of an H.264/HEVC track in the same flavour:
Media3's Matroska extractor, for example, hands out Annex B initialization data (start-code
delimited VPS/SPS/PPS) while the samples keep 4-byte length-prefixed NAL units — and FFmpeg,
configured for Annex B by the extradata, cannot parse a single such sample. `video/nal_stream.c`
detects a packet's flavour and converts length-prefixed packets to Annex B; it has no
dependencies so that it can be proved directly. `verify/nal_stream_harness.c` proves, for every
packet of a given length (all contents) and one prefix size at a time:

* **bounds**: the detection reads only bytes inside the packet, and the conversion writes only
  inside an output buffer of exactly `ff_nal_annexb_bound()` bytes (a heap object of that size,
  so any overflow is an out-of-bounds access that CBMC rejects);
* **value correctness**: detection returns only −1, 0 or 1..4; a zero (Annex B) implies the
  start-code predicate; and when detection accepts the harness's prefix size, the conversion
  accepts the very same buffer;
* **accounting**: a successful conversion writes exactly the input's NAL bytes plus one 4-byte
  start code per NAL unit.

A symbolic prefix size makes the instance grow past what the build machine can solve, so the
four sizes are proved as separate runs and their union covers the property. The detection order
itself — try the strict length-prefixed parse before the start code, because a 4-byte length
prefix of 256..511 begins with the bytes of a 3-byte start code — needs prefixes that do not
fit in the proved lengths and is therefore covered by review, not by the proof.

The integration is regression-tested end to end on the host (`ffmedia3_host_test media3mkv`):
the test feeds the decoder the exact Media3 Matroska flavour (Annex B extradata with
length-prefixed samples) and the MPEG-TS flavour (Annex B throughout), for HEVC 10-bit, HEVC
8-bit and H.264. Before the conversion existed, the first flavour decoded zero frames — the
failure a device showed as `ERROR_CODE_DECODING_FAILED` — while the second decoded normally;
disabling the conversion makes the test fail the same way again.

## 3. Decoder lifecycle (TLA+/TLC)

`verify/DecoderLifecycle.tla` models `FfmpegVideoDecoder` (Kotlin), its decode thread and the
native decoder as two processes:

* **P, the playback thread** — Media3's renderer: dequeues and queues input buffers, dequeues
  output buffers, releases them, and calls `flush()` and `release()`.
* **D, the decode thread** — takes the monitor `lock` for the whole decode of one input
  (send the packet, receive every frame), needs an output buffer for each frame and waits for
  one **while holding the lock** when the pool is empty, and gives up waiting only when
  `pendingFlush` or `released` is set.

The protocol under verification: P never takes `lock` to release an output buffer (it would
deadlock with D's wait); `flush()` and `release()` set their flags *before* waiting for the lock,
which always ends D's wait; and `release()` reclaims the frames of buffers the renderer still
holds (Media3's `DecoderVideoRenderer.releaseDecoder()` drops the held buffer without releasing
it), clearing the handles so that a later release by the renderer is a no-op.

**Invariants (safety):**

| Invariant | Meaning |
| --- | --- |
| `DestroyedOnce` | a frame is destroyed at most once (no double free) |
| `ReferencesValid` | nothing references a destroyed frame: output buffers, the decode thread and the codec queue only hold live frames |
| `NoFrameLeakAfterRelease` | after `release()` every decoded frame has been destroyed (no leak) |
| `BufferAccounting` | every buffer is in exactly one place; a buffer is in the pool exactly when its `inPool` flag says so (guards against returning a buffer twice); pooled buffers reference no frame |
| `LockDiscipline`, `DecodeOnce` | D holds the lock exactly while decoding an input, and sends each input exactly once |
| `FlushWaitsForDecode`, `ReleaseWaitsForDecode` (action properties) | `flush()` and `release()` call into the native decoder only while D is outside its critical section |

**Liveness:** `FlushCompletes` — a pending flush always completes although the renderer is *not*
assumed to release any buffer; `ReleaseCompletes` — a release always completes;
`AllFramesDestroyedAfterRelease`. Deadlock checking is enabled. Two models are checked:

| Model | States | Result |
| --- | --- | --- |
| `DecoderLifecycleMC.cfg` (release enabled, 2 buffers, 2 inputs, 3 frames) | 96,769 generated, 26,568 distinct | all invariants and properties hold, no deadlock (`verify/results/tlc-results.txt`) |
| `DecoderLifecycleFlush.cfg` (release disabled: makes "flush completes" exact, because a release also clears a pending flush) | 42,917 generated, 13,124 distinct | all invariants and properties hold, no deadlock |

The critical state — D holding the lock, waiting for a buffer, pool empty, flush or release
pending — is reachable in the model (checked with a temporary invariant that it is never
reached, which TLC violated).

**Mutation tests** (the specification must fail when the protocol is broken):

| Mutation of the protocol | Result |
| --- | --- |
| D ignores `pendingFlush` while waiting for a buffer | `FlushCompletes` violated |
| `release()` reclaims frames of held buffers but does not clear the handles | `ReferencesValid` violated (and, on the renderer's later release, a double destroy) |
| `flush()` commits without waiting for the lock | `FlushWaitsForDecode` violated |
| `release()` commits without waiting for the lock | `NoFrameLeakAfterRelease` violated |

Two pitfalls worth recording for anyone extending the model: a property written as
`P => <>Q` is evaluated at the *first* state of a behaviour and is vacuous there; it must be
`[](P => <>Q)`. And TLC's `-deadlock` flag *disables* deadlock checking. TLC does not check
liveness properties when a `SYMMETRY` declaration is used, so the model uses frame model values
without symmetry.

## 4. Renderer (host tests under sanitizers)

`scripts/host-tests.sh <ffmedia3_host_test> <media dir>` runs the real FFmpeg demuxer and
decoders under AddressSanitizer with leak detection: info, probe, audio, frame-handle safety,
video decode, thumbnails, cover art and seeking for every file in a directory
(`native/ffmedia3/host/host_test.cc`). The `handles` check exercises stale, repeated and forged
handles, the end of stream, the completion of unspecified colour metadata from the container's
transfer characteristic, and the reclaim of never-released frames by the decoder's destructor.

`native/ffmedia3/host/gl_host_test.cc` renders synthetic frames of every supported layout
(8-bit planar and semi-planar, 10/12/16-bit planar, P010; SDR, PQ, HLG; crops, rotations, padded
strides) through the real GLES 3 shader on Mesa's software renderer and compares every pixel with
a double-precision CPU model (≤ 2 levels for 8-bit, ≤ 1 level for deep formats), on both the
normalised and the integer texture paths. The comparison maps the frame's top row to the *last*
row the framebuffer reports (`glReadPixels` starts at the bottom, and texture row 0 is the first
row uploaded): the vertex shader flips the vertical coordinate so that the picture stands upright.
Rendering the reference and the renderer with opposite mappings fails the comparison, so an
orientation regression (a picture shown upside down) cannot pass unnoticed. Thirteen **anchors** with values derived from the ST 2084
and HLG definitions (not from the model) pin the tone mapping itself: PQ code 512 (92.7 cd/m²)
must display as 179, PQ code 603 (221 cd/m²) as 253, HLG signal 0.5 as 143, and grey must stay
grey under the BT.2020 → BT.709 matrix. These anchors caught three real bugs that the
shader-versus-model comparison could not see because the model shared them: a 100× over-exposure
of PQ, a gamut matrix with two coefficients swapped (its rows did not sum to 1, so white became
greenish), and 8-bit video-range constants applied to 10-bit frames (a green tint on greys under
PQ).

The `--render` mode decodes a real file end to end (demux → FFmpeg decode → GPU) and writes the
frame; for a 10-bit HEVC test clip the output matches `ffmpeg`'s RGB conversion within 4 levels in
flat regions and differs only at hard colour edges, where chroma upsampling differs.

## 5. JNI boundary checks (`scripts/check-jni.py`)

`scripts/check-jni.py <tree>` runs `scripts/desktop-checks/jni_table_check.py` (the
`RegisterNatives` tables against the Kotlin declarations of their modules, the registered class
and the loaded library) and additionally checks every `env->Call[Static]<Type>Method(...)` of the JNI sources against the
descriptor of the `GetMethodID`/`GetStaticMethodID` call that produced its method id: the number
of arguments must equal the number of parameters, `<Type>` must match the return type, and a
static method id may only be used with `CallStatic*Method` (an instance id only without
`Static`). The missing-argument check is what let the byte reader's `read(ByteBuffer, int)` be
called with the byte count missing — the JVM then read an arbitrary value for it. Method ids
that cannot be followed to a `GetMethodID` call in the same file are listed as unchecked, not
accepted silently. Run it with `check-jni.py - <jni source>...` for the call-site part alone.

`scripts/desktop-checks/consumer_rules_check.py <tree>` goes with it: the native side registers
its methods on one class per library (`ExtractorNative`, `AudioNative`, `VideoNative`,
`LibassNative`), so a minifying build must keep each of them with all of its members, which is
what the `consumer-rules.pro` file of the module shipping the library is for. The check pairs
every library under `native/ffmedia3/<feature>/` with the JNI class of `ffmedia3-<feature>` and
lists any class loaded by name from native code that no consumer rule keeps. The byte reader of
the extractor is called back by name as well (`GetMethodID` for `read`, `seek` and `size` on the
class of the object the demuxer is handed), which is why the rules keep every implementation of
`NativeReader`, not only the interface; the check finds the interface by the functions the native
code calls and requires both rules. Removing the rule for the implementations from the tree makes
it fail.

`scripts/desktop-checks/jni_table_check.py` compares more than the methods: the class each
library registers on (`kNativeClass`) must be the Kotlin class of its module, and the library
that class loads must be the one built into that module. A declaration that grew a parameter on
one side only is what it is for — `videoCreate` gained `lowLatency` during the split and the
Kotlin and the C++ side disagreed until the check was run.

## 6. Host regression tests (`tests/`, `scripts/run_host_tests.sh`)

`scripts/run_host_tests.sh <source dir> <FFmpeg prefix> <tests dir>` builds the tests in `tests/`
against any FFmpeg development package and runs them under AddressSanitizer with leak detection:

| Test | Checks |
| --- | --- |
| `test_font_cmap.c` | format 12/13 groups: a lone null-glyph code point maps nothing, ranges stay inside Unicode and in order, format 13 skips null-glyph groups |
| `host_test_fixes.cc` — AudioDecoder | a decoder whose constructor throws releases what it allocated (LeakSanitizer; the old code leaked the frame and packet), and a PCM round trip through `sendPacket`/`peekFrame` |
| `host_test_fixes.cc` — Demuxer | `probe()` refuses oversized sizes without reading, reading past the last packet reports `AVERROR_EOF` (which the JNI layer maps to 0), and a seek offset that would overflow is rejected while a valid seek still works |
| `host_test_fixes.cc` — Thumbnailer | size requests are clamped and never upscale, odd 10-bit frames scale, crop offsets of 16-bit samples are right, nonsense requests are refused |
| `host_test_fixes.cc` — AudioDecoder, float output | with `PcmOutput::kFloat` the decoder is configured for float samples and every frame it hands out is float (4 bytes per sample) |
| `host_test_fixes.cc` — Demuxer, chapters and attachments | a Matroska file written by the test (two chapters, one attached font) yields the chapter titles and extents in microseconds and the font's exact bytes; the attachment stream yields no media packets; a file without an attachment yields none |
| `host_test_fixes.cc` — FrameRegistry | each decoder owns its frame table: a handle of one decoder never resolves in another, a released table's slots are reused for the next decoder without its handles ever naming the new decoder's frames (the slot generations survive the reuse), and the registry hands out at most one table per decoder |
| `host_test_fixes.cc` — AV1 | twelve frames encoded on the host with SVT-AV1, muxed to IVF, demuxed and decoded with the decoder `preferredVideoDecoder()` picks — `libdav1d` when the FFmpeg build has it, otherwise the built-in `av1` (12 of 12 frames; skipped when the host FFmpeg has no AV1 encoder) |
| `host_test_fixes.cc` — `yuv_buffer.h` | for every size up to 512×512 and both layouts the chroma planes hold `(h + 1) / 2` rows; the previous `luma / 4` formula is too small exactly for odd heights |
| `host_test_fixes.cc sws old` / `sws new` | swscale really writes past a buffer sized the old way (measured with a sentinel region, since the system FFmpeg is not instrumented) and stays inside one sized by `yuv_buffer.h` |
| `host_test_fixes.cc` — `yuv_buffer.h` coded size | the coded size of a frame is summed without wrapping, also for crop values near 2⁶⁴; zero and negative edges and edges beyond 32768 are refused |
| `host_test_fixes.cc` — SSA header | the header handed to libass for an SSA track of a Matroska file written by the test: the events' own `Format:` line is replaced by the field order of the samples, and the styles' `Format:` line (which describes the `Style:` lines) is kept |
| `host_test_fixes.cc` — PCM encodings | the encoding reported for raw audio tracks is Media3's `C.ENCODING_PCM_*` (16-bit 2, 8-bit 3, float 4, 24-bit 21, 32-bit 22, A-law 64, µ-law 65) |
| `host_test_fixes.cc` — Thumbnailer, stream start | a video stream that starts 10 s into an MPEG-TS file yields the frame at the time asked for (the thumbnail time is added to the stream's start; with the start ignored the test fails) |
| `host_test_fixes.cc` — Demuxer, attachment limits | a 17 MiB attachment is refused and reported as refused while the demuxer keeps reading; attachments up to the 16 MiB limit are handed out whole (with the limit removed the test fails) |
| `host_test_fixes.cc` — VideoDecoder, catching up | of 100 encoded frames, a decoder told to discard everything before 1.04 s hands out the 75 frames from there on and none before (with the discard removed it hands out 100) |
| `host_test_subtitles.cc` | a VobSub and an XSUB subpicture encoded by FFmpeg's own encoders are decoded back into the picture, its place in the frame and its duration; a VobSub packet without the palette of an index file is still decoded (with a stand-in palette); a damaged packet is refused and the decoder stays usable; an unknown decoder name throws |
| `host_test_ass.cc` | an embedded font reaches libass: a track rendered before the font was added draws nothing, the same track draws once the font is registered, a track created later from the same session library finds the font without registering it, a track of another library does not, empty font data is refused, and nothing is visible outside an event's time. An event added in
the packet layout of containers (`ReadOrder,Layer,` and the remaining fields) is shown exactly
between the times given with it — this is how every subtitle of a container reaches libass — an
event whose `ReadOrder` is already in the track is dropped as libass does, and a negative time is
refused. A picture that is visible and identical to the previous one is reported as unchanged,
an invisible frame (before the event, after it, and the frame after that) never is |

**A seek starts at a key frame.** `Demuxer::seekToTime` promises that reading continues with the
key frame shown at or just before the position, which the frame at the position is predicted
from. libavformat alone does not do that for a format without an index: on an MPEG transport
stream it lands at the first packet whose *decode* time is at or after the target, and B-frames
give the key frame of a group a decode time below that of the frames shown before it, so the
landing lies past the key frame and decoding began in the middle of a group of pictures — damaged
frames after a seek in playback, and a wrong or damaged thumbnail. The demuxer now reads on from
the landing to the first key frame shown at or before the target, keeps the packets of the other
tracks it read on the way for the reader, and when that key frame is shown after the target it
lands earlier (half a second, then doubling up to eight times, then at the start of the file).
`host_test_fixes.cc` checks on a transport stream with B-frames that after a seek to each of
eight positions the first video packet is a key frame shown at or before the position, and that
the thumbnails at 2.000 s and 2.105 s have exactly the brightness of frames 50 and 53
(a damaged frame does not). The fault was found by the strict JVM test of section 12.

The Kotlin unit tests (`ffmedia3-*/src/test`, 108 in all) cover:

* the video decoder's input buffers (`VideoInputBuffersTest`): they must be *direct* buffers,
  because the native side reads packet bytes through `GetDirectBufferAddress()`, which is null
  for heap buffers — with Media3's `BUFFER_REPLACEMENT_MODE_NORMAL` every video packet was
  rejected and playback never started;
* the extractor reader's seek window (a full window is not served once the input has moved past
  it; a source that keeps returning nothing fails instead of spinning; after Media3 re-opened the
  source at another position the window of the old position is not served any more);
* the codec data conversion (FLAC with nothing but decoder parameters yields no extradata
  instead of throwing);
* the derived codec strings (`DerivedCodecsTest`): for HEVC, H.264 and VP9 they lead Media3's
  profile/level parser to the same profile and level as the string a container would have
  carried; for AV1 the string built from the `av1C` record (`av01.P.LLT.DD`) is parsed by Media3
  into the 8/10-bit Main profile and the level, and Media3 reports 12-bit, High and Professional
  streams — which no platform decoder it knows of handles — as unsupportable, so `DecoderMode.AUTO`
  routes them to software. A record wrapped in a complete `av1C` box is read past the box header;
  other versions, reserved profiles and unspecified levels derive nothing. The tests pin the bit
  positions of the record: bit 7 of byte 3 is the tier (`0x80`), bits 6 and 5 are 10-bit and
  12-bit (`0x40`, `0x20`) and bit 4 is monochrome — an earlier version read the tier and the bit
  depth from the wrong bits. VP9 strings come from a `vpcC` box body as well as from the WebM
  codec-private record (three one-byte `TLV` fields), and are written with two digits
  (`vp09.PP.LL.DD`);
* the Vorbis extradata (`CodecSpecificDataTest`): Xiph lacing of the identification and comment
  header lengths (including a length above 255, which is written as 255 plus the remainder), a
  synthesised minimal comment header when the extractor supplies none, and refusal of headers
  without the Vorbis magic;
* the audio output format tracking (`OutputFormatTrackerTest`): a format change is reported
  once per changed (sample rate, channel count, PCM encoding) triple and never for frames without
  a usable format;
* the embedded font registry of `ffmedia3-ass` (`EmbeddedFontRegistryTest`): every live decoder
  receives the fonts registered while it is live, a decoder created later is not handed fonts it
  cannot use, and a removed decoder receives nothing;
* SSA script detection (`SsaScriptDetectionTest`): a script is recognised by its first
  non-comment section header, also behind a byte order mark, and prose without a section is not;
* the script header built for libass (`ScriptHeaderTest`): the events section gets the field order
  container events are read in, the styles' `Format:` line is kept, and a header without an
  events section gets one;
* the events of a container sample (`ContainerEventsTest`): the `Dialogue: <start>,<end>,` line
  Media3's extractors prefix every sample with carries times relative to the sample's own time
  (the start is normally zero), so the two time fields are removed, the start is added to the
  sample time and the end becomes the duration; a line without the prefix is taken for FFmpeg's
  packet layout as it is; comments and events without text yield nothing; both timecode
  notations (`h:mm:ss:cc`, `h:mm:ss.cc`) are read;
* the prefix the FFmpeg extractor writes before every SSA sample (`SsaSamplePrefixTest`): it is
  the one Media3's own decoders expect, `Dialogue: 0:00:00:00,<duration>,` in the timecode form of
  Media3's Matroska extractor;
* the subtitle timing (`SubtitleTimingTest`): a delay moves every event time and every question
  asked of a subtitle, a speed of 1.25 shows the line written for 1.25 s when the video is at 1 s,
  the two mappings are each other's inverse, and times beyond the range of a 64-bit integer
  saturate instead of wrapping, and a delay taken off a time at the edge of the 64-bit range
  saturates as well (without it the last line of a track would be asked for the first frame);
* the decoder modes (`DecoderModesTest`): applying them to a player prepares the same items again
  from the current position, a player without items has its empty playlist cleared instead of
  failing, and in `PREFER_FFMPEG` the platform video renderers stand back for a format FFmpeg can
  decode but are asked for every other;
* the SSA timecodes (`SsaTimeTest`): both notations (`h:mm:ss:cc` and `h:mm:ss.cc`) are read with
  fractions of one to nine digits, each in its own unit; a time that is not one (letters, too few
  fields, more hours than any file has) yields nothing instead of an exception; and a container
  event given in milliseconds keeps its duration;
* the image sample size of the media reader (`ImageSampleSizeTest`): a picture larger than its box
  is sampled down by a power of two until halving it again would make it smaller than the box, a
  small picture is never enlarged, a picture of extreme proportions is not decoded in full for a
  small box, the box is capped at 4096 and an edge is never sampled below one pixel — so that a
  cover of tens of megapixels is not decoded whole;
* the thumbnail position (`ThumbnailPositionTest`): a position in milliseconds beyond the range of
  64-bit microseconds saturates instead of wrapping to a negative time, a negative one counts as
  zero, and the start time of the track and the offset are added without wrapping;
* the FFmpeg subtitle parser (`FfmpegSubtitleParserTest`): pictures that start together form one
  group lasting until the last of them ends, a picture the stream never ends has no duration
  (`C.TIME_UNSET`), the groups come in time order or, after a seek, from the target time on
  first, a picture's place is the fraction of the frame it occupies (a frame of unknown size is a
  PAL DVD frame), and XSUB is FFmpeg's while VobSub is Media3's as long as its track has the
  palette of an index file. Decoding itself needs the native library and is covered by the host
  test above;
* the thumbnail reader (`ThumbnailReaderTest`, with a scripted decoder): the frame at and around
  a target, a target before the first frame and after the last one, a frame without a time, the
  key-frame mode reading one packet, an offer the decoder refuses until it is drained, the packet
  and frame limits, and that every frame received is released exactly once and the answer was
  scaled before it was released.

The Kotlin sources cannot be compiled with Gradle here (no Android SDK in the sandbox), so
`scripts/desktop-checks/modules_check.py` compiles each module on its own with kotlinc against
`android.jar`, the Media3 AARs and the modules it declares, and runs JUnit on the JVM
(section 8). Three Android classes are stood in for that run (`MediaCodec.CryptoInfo`,
`TextUtils.isEmpty`, `Log.w`), whose stubs would otherwise throw; the tests themselves do not
depend on the stand-ins.
`scripts/desktop-checks/gradle_catalog_check.py <tree>` checks without Gradle that every
`libs.*` reference of the build scripts resolves to an entry of `gradle/libs.versions.toml` and
lists entries nothing uses (a reference left behind by a removed module fails the build).

`host_test_ass.cc` (the embedded-font test) is built only when a libass development package (its
static library — the system font provider uses libass-internal symbols) and the libass sources
are present: `run_host_tests.sh <source> <prefix> <tests> <libass source>/libass`. Fonts added to
a session belong to that session's `ASS_Library`; libass is not thread-safe, so every libass call
of the renderer is serialised by one process-wide mutex in `ass/ass_renderer.cc`. On Android
the renderer reuses the previous subtitle bitmap whenever libass reports a picture identical to
the previous one (`ass/ass_jni.cpp`), because the subtitle is asked for at every player iteration;
that path exists only in the Android build and has not been exercised on a device.

## 7. Page alignment (`scripts/check-page-alignment.sh`)

Android 15 devices with 16 KiB memory pages load a shared object whose `LOAD` segments are
aligned to 4 KiB only in a compatibility mode. `native/ffmedia3/CMakeLists.txt` links every
library with `-Wl,-z,max-page-size=16384`; `scripts/check-page-alignment.sh` reads the program
headers with `readelf -lW` of every `.so` under `ffmedia3-*/src/main/jniLibs/` and fails when a
`LOAD` segment is aligned to less than 16384 (or when the file is not a shared object). The
script was checked against two scratch libraries, one linked each way: the 4 KiB one is
reported, the other passes. The Android libraries themselves cannot be linked here (no NDK), so
the flag has not been verified on a built `libffmedia3_*.so`.

## 8. The module split (structural checks)

The library is one Gradle module per feature, each with at most one native library
(`docs/architecture.md`). That structure is what lets a project ship only what it uses, and it is
checked from the tree, not by reading it:

* `scripts/desktop-checks/modules_check.py` parses `settings.gradle.kts` and the build files,
  refuses a dependency on a module that is not included or a cycle between modules, and requires
  every package to belong to one module. It then compiles each module **alone**, with only the
  modules it declares on the classpath, in dependency order, and runs its JUnit tests (with the
  dependencies of the dependencies on the runtime classpath, as Gradle does). A module that used a
  class of a module it does not declare fails here exactly as it would in Gradle; during the
  split this found the extractor used by `MediaInfoReader`, the `Demuxer` type that the thumbnail
  module needed to declare, and a stale declaration of the extractor's JNI class. A module that
  declares JNI functions must load the library `scripts/build-native.sh` builds into it and must
  have a `consumer-rules.pro`.
* `scripts/desktop-checks/native_split_check.sh` builds each library on the desktop from its own
  sources with only the libraries of its feature (the extractor: `avformat`, `avcodec`,
  `avutil`; audio: `avcodec`, `swresample`; video: `avcodec`, `swscale`; subtitles: the static
  `libass`, `harfbuzz`, `fribidi`, `freetype` and `unibreak`, and no FFmpeg library), with
  `-Wl,--no-undefined` and the version script `jni_exports.map`, and checks with `nm` that the
  exported symbols are `JNI_OnLoad` alone. The subtitle library needs the static libass because
  its system font provider uses libass-internal symbols the shared library does not export. Two
  libraries can therefore be loaded into one process without one resolving the other's symbols,
  and no feature's code can quietly depend on another's.
* `scripts/desktop-checks/jni_table_check.py` and `consumer_rules_check.py` (section 5) pair the
  libraries with their modules.
* `scripts/desktop-checks/ffmpeg_profiles_check.py <tree> <FFmpeg source>` reads the component
  lists of `scripts/build-native.sh`, checks every name against the lists of the FFmpeg source
  (`libavcodec/allcodecs.c`, `libavformat/allformats.c`, `libavcodec/parsers.c`,
  `libavcodec/bitstream_filters.c`), refuses a component that needs GPL, non-free or external
  code (libdav1d excepted), and requires every decoder the code names — the decoder behind each
  MIME type in `audio_mime.cc` and `video_mime.cc`, and the subtitle decoders of
  `FfmpegSubtitleParser` — to be in the FFmpeg build of its library. On the first run it found two
  faults of the original library: the audio list named an `ac4` decoder that FFmpeg does not have
  (it demuxes AC-4 only), which would have stopped `configure`, and `video/divx` and `video/mp43`
  were mapped to a decoder `msmpeg4` that does not exist either (FFmpeg names them `msmpeg4v1`,
  `v2` and `v3`), so those formats had never been decodable.

## 9. Thumbnail reader (`verify/ThumbnailFrame.tla`, TLC)

`ThumbnailReader` (module `ffmedia3-thumbnail`) reads the packets of the video track from the
key frame at or before a requested time and decodes them until it has the frame shown at that
time. The specification models the reader against a decoder that outputs any order of frames with
any presentation times, and checks, for every request over all of them:

* **the answer**: with accurate seeking the first frame presented at or after the target, or the
  last one before it when the track ends first; without it the first frame. A frame without a
  presentation time counts as presented at the target (nothing is known about where it belongs);
* **ownership**: every frame received is held or released, never both; a frame is released at most
  once and only after it was received; the two frames kept for the answer are held; when the
  request is over, the answer was scaled into its bitmap before it was released, nothing is left
  held and every frame received was released;
* **termination**: every request ends (a frame limit of 1,500 and a packet limit of 5,000 bound
  the work; nothing waits for a frame that never comes).

Two models are checked: four frames with a request limited to two (the limit is reached) and the
same with the limit above the frame count (the track ends first), each over five presentation
times including "no time", four targets and both modes. Both keep every invariant and the
liveness property `[]<>done`. Four faults injected into copies of the specification are each
found: a frame kept and never released, a frame released twice, a request that never finishes
(deadlock), and the wrong frame answered. The Kotlin reader is unit-tested with a scripted decoder
for the same cases (`ThumbnailReaderTest`, 12 tests) and, through JNI with the real libraries, by
`jvm_native_test.sh` (section 12).

## 10. Module selection (`verify/FeatureSelection.tla`, TLC)

The model takes the modules, their dependencies, the library of each module and the FFmpeg
components of each library as constants. `verify/feature_selection_model.py` writes them from the
tree (the Gradle files, the Kotlin sources, `build-native.sh`, the MIME tables) into
`FeatureSelectionMC.tla`, and `verify/run-tla.sh` regenerates and compares that file first, so a
model that no longer matches the tree fails. On the tree as it is (9 modules, 4 libraries, 225
components in the profiles, 31 named by the code):

* the dependency graph has no cycle;
* a module has a native library exactly when it declares JNI functions;
* every component a module's code names is in the FFmpeg build of that module's library;
* an app that adds modules gets a set closed under the dependencies (the build resolves them),
  and a feature answers "ffmpeg" only when its library is packaged for the device, otherwise it
  answers with the platform decoders and never fails.

The behaviour is checked over all subsets of shipped modules and packaged libraries (3,776
states). A second model lets the app exclude a resolved module: TLC then produces the
counterexample the closure invariant forbids (excluding `ffmedia3-common` while
`ffmedia3-extractor` needs it), which `run-tla.sh` expects as the outcome of that model — the
invariant is not vacuous.

## 11. Size arithmetic of the thumbnail scaler (`verify/picture_size_z3.py`, Z3)

`ffmedia3_scaled_picture_size` (`native/ffmedia3/video/picture_size.c`) is pure integer
arithmetic: the size a picture is scaled to. It is proved for every input of its domain —
positive edges up to 2^15, aspect ratio parts up to 2^16, box edges up to 2^12 — to have:

* even edges of at least 2 pixels (or a false return);
* a result that fits the box;
* no scaling up: a picture that fits the box keeps its size, rounded to even edges;
* tightness: a picture that had to be scaled comes within 2 pixels of the box with one edge;
* the display aspect ratio within rounding: each edge is within 2 pixels of the exact scaled
  size;
* monotony: a larger box (up to 2 pixels more on each edge) never gives a smaller picture;
* and no signed overflow on the way, which C leaves undefined.

The proof uses two transcriptions of the function, because its quotients divide by a symbolic
64-bit denominator: with the division itself in the model neither Z3 nor CBMC decides a single
one of the properties in twenty minutes (CBMC does not finish its conversion to SAT).

1. **Bit-vectors, with the arithmetic of C** (32-bit `int`, 64-bit `int64_t`). Z3 proves a
   bound for each of the 66 values involved in the two calls of the monotony property (the
   request and the larger box), the inputs included: they are bounded by masking their high
   bits, which reaches their multiplier circuits. The bounds of the operands keep each of the 26
   products and each of the 4 sums below 2^63, and the divisions cannot overflow either (a
   non-negative dividend and a divisor of at least 2). So the code computes with ordinary
   integers, and a proof over integers is a statement about the code.
2. **Integers.** The only operation that is not the same as in the first model is the division.
   C truncates, and with the non-negative operands of the function the quotient is the unique
   `q` with `q * (2 * d) <= (2 * n + d) < (q + 1) * (2 * d)`. The model replaces every quotient
   by a value constrained exactly so, without any division, and Z3 proves each property for
   every input and every such value — the quotient of the code being one of them. Z3 also
   proves that the quotients are at most the box edge and the picture height, so their
   conversion to `int` keeps their values. The whole proof takes about fifteen seconds.

The step from the first model to the second is an argument about the semantics of C (two's
complement, truncating division), not a proof; the following checks keep the models honest:

* the script requires the integer model to be non-empty: 1920 x 1080 in a box of 640 x 480 must
  give the quotients 640 and 360, in both calls;
* `verify/picture_size_mutations.py` changes the transcribed function or a property in the
  proof script in eight ways — no clamp, the larger of the two scales, no rounding to even
  edges, multiples of 4, pictures below 2 x 2 accepted, the aspect bound halved, tightness on
  both edges, strict monotony — and requires the proof to report each one; it reports all
  eight. The check earned its place at once: the first version of the proof let its two calls
  share the names of their quotient variables, which made its hypotheses contradictory for
  every scaled picture, so that the properties held for them vacuously; the proof passed, and
  only the unclamped model passing it too revealed the fault;
* `verify/picture_size_differential.py` runs the C function (compiled with undefined-behaviour
  sanitising) and both models on 20,000 random inputs of the domain and requires bit-for-bit
  agreement; for the integer model it also requires the constrained quotients to have a
  solution for every input, equal to the quotient of the code;
* `tests/host_test_fixes.cc` checks the same properties on the C function for 621,264 inputs of
  the domain (`verify/picture_size_properties.inc` holds them once for both).

CBMC proves the other native modules (sections 1, 2 and 2b).

## 12. Kotlin through JNI with the real libraries (`scripts/desktop-checks/jvm_native_test.sh`)

The desktop checks of the Kotlin side compile and unit-test it without native code; this one
loads the host builds of `libffmedia3_extractor.so` and `libffmedia3_video.so` into the JVM and
runs `ThumbnailerNativeTest` strictly (`-Dffmedia3.requireNative=true`: a library that does not
load is a failure, not a skip). The test opens a transport stream of 100 frames (25 per second,
B-frames, a key frame every tenth) through `MediaInfoReader`, asks the thumbnail reader for the
frame at 0, 1, 40, 41, 105 ms and beyond the end, and requires the presentation time of the frame
the reader chose. The Android-only parts (bitmaps, surfaces) are compiled out of the host
libraries, so the test observes the chosen frame, not a bitmap.

Making this test strict is what exposed the seek fault of section 6: the first run had been
skipped silently (a plain JVM run cannot load the libraries), and the strict run then showed the
reader answering with the fourth frame for a request at the start.

## What is not proved

* CBMC checks all inputs only up to the stated bounds (operation count, table length); the
  frame-table proof is capacity-independent by construction, the parser proof covers tables up
  to the lengths listed. The NAL stream converter is proved for packets of up to 12 bytes (the
  harness is written for 24); a 24-byte run did not finish in ten minutes on this machine.
* The TLA+ models leave out three things the code does: `FfmpegVideoDecoder`'s
  `discardFramesBefore` (the catch-up hint, covered by a host test) is not in
  `DecoderLifecycle`; `ThumbnailFrame` abstracts sending and receiving into one step, so a
  refused `send`, `flush()` and a failed seek are not in it (the Kotlin reader handles them and
  is unit-tested, and the JVM test reads a real stream).
* The SSA sample size of `FfmpegExtractor.readPacket` (the `Dialogue:` prefix counts towards the
  size handed to `sampleMetadata`) is not exercised end to end: no host or JVM test plays an
  ASS/SSA track through the FFmpeg extractor. The libass library reference of
  `LibassSubtitleDecoderFactory` (a decoder's own handle, `libraryRetain`) is compiled and
  checked against the JNI table, but nothing here decodes a subtitle through the Kotlin factory.
* The TLA+ specifications are models written by hand of the Kotlin decoder, the thumbnail
  reader and the module structure; they prove the protocols, not the Kotlin source. The mapping
  from each model to the code is described in the specification header and in the class comment
  of `FfmpegVideoDecoder` and `ThumbnailReader`. The module model is the exception: its constants
  are generated from the tree and compared before every run.
* The Z3 proof of the size arithmetic is about transcriptions; the differential test and the
  host grid tie them to the C function on sampled inputs, not on all of them, and the step
  from the bit-vector model to the integer model is an argument about the semantics of C.
* The CBMC harnesses cover `video/frame_table.c`, `video/nal_stream.c` and `ass/font_cmap.c`.
  The C++ wrapper around the frame table (`video/frame_registry.h`: one table per decoder) is
  covered by a host test instead, and so are the audio and video decoders, the demuxer and the
  thumbnails.
* The audio adapter's run-ahead bound (`FfmpegMediaCodecAdapter.MAX_QUEUED_OUTPUT_BUFFERS`, the
  back-pressure that keeps the renderer from decoding the whole buffered stream ahead) follows
  from the way `MediaCodecRenderer` feeds input; it has not been measured on a device.
* The time a container sample is shown at is recorded when the sample is queued
  (`TimedLibassDecoder`), because `SimpleSubtitleDecoder.decode` is not given it; only the
  parsing of the sample is unit-tested (`ContainerEventsTest`), not the hand-over itself, and no
  subtitle of a container has been played end to end here — only the native side of it
  (`host_test_ass`).
* The demuxer lock of the FFmpeg extractor (`FfmpegExtractor`) follows from Media3's threading:
  the seek map is consulted on the playback thread (`SeekMap.getSeekPoints`) while the loading
  thread reads packets through the same demuxer (`ExtractingLoadable.load()`; after a seek it
  calls `extractor.seek()` before it reads again). That was established by reading the Media3
  sources, not by a test that runs both threads against each other.
* The proofs cover the frame table, the cmap parser, the NAL stream conversion, the lifecycle
  protocol, the thumbnail reader's selection and ownership, the module structure and the size
  arithmetic. They do not cover FFmpeg, libass, FreeType or the GLES driver, and nothing has been
  run on a device: the host renderer checks use Mesa's software implementation of OpenGL ES 3.
* The key-frame-aligned seek (section 6) is checked on MPEG transport streams with B-frames, the
  format on which libavformat's own seek lands past the key frame; other formats without an index
  (MPEG-PS) rely on the same code and were not exercised, and the playback path after a seek
  (`FfmpegExtractor.seek`) was not run with a player.
* The module split was verified on the desktop: each module compiled alone, each library linked
  alone, the Kotlin thumbnail path through the host libraries. The Gradle build of the eight
  modules (AARs, R8 with the consumer rules), the NDK cross-compilation of the four libraries and
  the per-feature FFmpeg builds of `scripts/build-native.sh` were not run here.
* The bitmap subtitle path is verified at both ends separately: the FFmpeg decoder by
  `host_test_subtitles.cc`, and the grouping, ordering and placement of its results by
  `FfmpegSubtitleParserTest`. The two are joined in `FfmpegSubtitleParser.parse`, which creates
  the Android `Bitmap` and so cannot run in the JVM tests; the JNI functions of that path
  (`subtitleDecode` and the cue accessors) are compiled and linked against the native core on
  the host and checked against their Kotlin declarations by `check-jni.py`, but no subtitle was
  decoded through them here, and the `dvdsub` and `xsub` decoders have to be in the FFmpeg build
  for it (`FFMPEG_SUBTITLE_DECODERS` in `scripts/build-native.sh`; libraries built before that
  list existed do not have them, and the parser factory then leaves those formats alone).
* Changing the decoder modes while a player runs, moving subtitles with a `SubtitleTiming` and
  the frame skipping while catching up have unit and host tests but have not been run on a
  device.
* The JNI layer (`native/ffmedia3/*/*_jni.cpp`) is covered statically and, for the thumbnail
  path, at run time with the host libraries (section 12). Statically: argument lists by
  `scripts/check-jni.py`, registration tables, registered class and loaded library against the
  Kotlin declarations by `scripts/desktop-checks/jni_table_check.py` (the half of `check-jni.py`
  that otherwise needs `javap`, which is not installed here), and the sources are compiled for
  both the Android and the host branch (`scripts/desktop-checks/syntax_check.sh` and
  `... --android`; the Android branch uses a `jni.h` adjusted to the NDK's thread-attach signature
  and stub headers for bitmaps and `ANativeWindow`). The audio and video playback paths through
  JNI (the `MediaCodec` adapter, the decode thread, OpenGL rendering) and the Android-only code
  paths need a device.
* The consumer ProGuard rules were not exercised: R8 did not run here (no Android SDK), so it is
  not shown that a minified build of an application keeps what the native side looks up — only
  that the rules name those classes.
* The dav1d build integration (`scripts/build-native.sh --with-dav1d`) was checked without an NDK:
  dav1d 1.6.0 was built with the same Meson options for the host, and FFmpeg 9.0.3's `configure`
  was run against that build with the flags the script passes — it enables `libdav1d` and links
  `-ldav1d` into libavcodec. The Android cross-compilation itself (and libdav1d's assembly for
  arm64-v8a) has not been run.
* The 32-bit memory model (`armeabi-v7a`) was not run because the multilib headers are not
  installed on the build machine; the table code uses 64-bit arithmetic for the handle fields
  and is independent of `size_t` width.
