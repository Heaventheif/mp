# NextFFmpeg

NextFFmpeg is an Android library that adds FFmpeg software decoders to Jetpack Media3 / ExoPlayer and gives apps a single-open reader for media information and thumbnails.

It is built for players like Next Player: drop in a renderers factory, point the player at the media source factory, and keep the rest of your Media3 code unchanged.

## What it provides

- **Audio decoders** through FFmpeg: Vorbis, Opus, FLAC, ALAC, MP3, MP2, MP1, AAC, AC-3, E-AC-3, DTS, TrueHD, MLP, PCM μ-law / A-law / DVD, AMR-NB, AMR-WB, WMA1/2.
- **Video decoders** through FFmpeg: H.264, HEVC (8-bit and 10-bit Main/Main 10), VP8, VP9, AV1 (dav1d on ARM64, FFmpeg's built-in decoder as fallback), MPEG-1/2/4 and WMV2.
- **HDR:** PQ (HDR10) and HLG frames are tone mapped to SDR for Surface output, YUV output and thumbnails. Dolby Vision profile 7 streams with an HDR10-compatible base layer are decoded as their 10-bit HEVC base layer.
- **Subtitles**:
  - ASS and SSA are rasterised by libass with real styling, fonts, outlines, shadows, positioning and overlapping lines. They become bitmap cues, so stock Media3 `SubtitleView` and `TextRenderer` draw them; no custom overlay is needed.
  - Sidecar ASS/SSA scripts are rendered lazily: only the frame for the current playback time is rasterised, at the real video output size. Memory use does not grow with the number of events.
  - SubRip, WebVTT, TTML, TX3G, PGS, VobSub and DVB stay on Media3's own parsers and renderer.
- **Media information and thumbnails** from a file path or content `Uri` with one open FFmpeg session. Thumbnail decoding seeks and reads from the same open container; it does not reopen the source.

## Requirements

- Android `minSdk 23`, compile SDK 36
- Media3 `1.11.2` (the library exposes Media3 types, so keep the app on the same version)
- The Media3 APIs used here are marked `@UnstableApi`; annotate app call sites with `@OptIn(UnstableApi::class)`.

## Add the library

The library is split into `core` and selectable native packs. `core` holds the Kotlin API, the JNI sources and the Media3 integration, and packages no native library. Each pack adds one native build with the decoders it needs. Add **one main pack**, and optionally `pack-ass`.

| Use case | Required modules |
|----------|------------------|
| MediaCodec only (no FFmpeg) | `core` |
| H.264 + AAC + MP4/MKV essentials | `core` + `pack-lite` |
| HEVC 8/10-bit + H.264 + AAC | `core` + `pack-hevc` |
| AV1 + HEVC + H.264 + AAC | `core` + `pack-av1` |
| Every decoder + libass | `core` + `pack-full` |
| ASS/SSA subtitles only, next to any pack | main pack + `pack-ass` |

When this repository is included as a Gradle project:

```kotlin
dependencies {
    implementation(project(":core"))
    implementation(project(":pack-hevc"))   // pick one main pack
    // implementation(project(":pack-ass")) // optional libass renderer
}
```

Published artifacts use the group `com.nextffmpeg`:

```kotlin
dependencies {
    implementation("com.nextffmpeg:core:0.1.0")
    implementation("com.nextffmpeg:pack-av1:0.1.0")
}
```

Each pack depends on `core` with `api`, so `core` comes with it. A pack contains one private copy of `libavcodec.so` and the other FFmpeg shared libraries built for its profile, plus `libnextffmpeg.so`. Load one main pack at a time: two packs ship libraries with the same names and cannot be loaded together. With `core` alone, [FfmpegLibrary.isAvailable] returns false and the factory uses MediaCodec only. Without libass (`pack-full` or `pack-ass`), ASS/SSA tracks fall back to Media3's text parser.

### Migrating from the single-module AAR

The former `:nextffmpeg` module is now `:core` plus packs. To keep the previous behavior:

1. Replace `implementation(project(":nextffmpeg"))` with `implementation(project(":pack-full"))` (it brings `:core` with it).
2. Update the package names in build commands: `:nextffmpeg:` becomes `:core:` or `:pack-full:`.
3. Run the native build for the selected profile before assembling the pack: `./gradlew nativeBuild -PnextffmpegProfile=full`.
4. To drop libass or some decoders, switch the pack as shown in the table above. No Kotlin API changed: `DecoderManager`, `FfmpegRenderersFactory`, `FfmpegMediaSourceFactory`, `FfmpegMediaSession` keep their signatures.

## Player setup

```kotlin
@OptIn(UnstableApi::class)
fun createPlayer(context: Context): ExoPlayer {
    val renderersFactory = FfmpegRenderersFactory(context)
    val mediaSourceFactory = FfmpegMediaSourceFactory(context)

    return ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(mediaSourceFactory)
        .build()
}
```

`FfmpegRenderersFactory` defaults to `EXTENSION_RENDERER_MODE_ON`: platform decoders are tried first and FFmpeg handles tracks they cannot. That keeps hardware decoding for formats the device supports.

Pair `FfmpegRenderersFactory` with `FfmpegMediaSourceFactory`. The media source factory routes sidecar ASS/SSA files to the lazy `FfmpegAssRenderer`, and the renderers factory forwards the real video output size to it.

### Switching decoders at runtime

`DecoderManager` changes the video or audio decoder category without replacing the player. Set it on the factory, build the player with a `DefaultTrackSelector`, then call `attach` before `prepare`:

```kotlin
val decoderManager = DecoderManager()
val factory = FfmpegRenderersFactory(context).setDecoderManager(decoderManager)
val player = ExoPlayer.Builder(context, factory).build()
decoderManager.attach(player)

// Later, on the player's application thread:
decoderManager.selectVideoDecoder(DecoderMode.FFMPEG)
decoderManager.selectAudioDecoder(DecoderMode.HARDWARE)

// Before releasing the player:
decoderManager.detach()
```

`DecoderMode` has `AUTO`, `HARDWARE`, `SYSTEM`, `SOFTWARE` and `FFMPEG`. `AUTO` prefers hardware MediaCodec, then software MediaCodec, then FFmpeg. Switching between MediaCodec categories stops and prepares the player to release the active codec. Switching to or from `FFMPEG` keeps the player state and position. `activeVideoMode` and `activeAudioMode` report the mode of the decoder the player initialized; a platform codec that Media3 marks neither hardware nor software counts as `SYSTEM`.

With a manager, platform renderers stay ahead of the FFmpeg renderers whatever `setPreferFfmpeg` or `setExtensionRendererMode` was set to, because `AUTO` must try hardware decoding first. The manager selects the FFmpeg renderers itself.

`setFfmpegVideoEnabled(false)`, `setFfmpegAudioEnabled(false)` and `EXTENSION_RENDERER_MODE_OFF` are honoured together with a manager: the missing FFmpeg renderer is not built, the platform renderers of that type stay enabled for every mode, and selecting `DecoderMode.FFMPEG` for it throws an `IllegalStateException` with a message that names the setting. One `FfmpegRenderersFactory` can build several players; each player follows the modes of the manager it was attached with.

```kotlin
// Use FFmpeg before platform decoders (software playback priority).
FfmpegRenderersFactory(context).setPreferFfmpeg(true)

// Or turn off one of the two renderer types.
FfmpegRenderersFactory(context)
    .setFfmpegAudioEnabled(false)
    .setFfmpegVideoEnabled(true)

// The inherited Media3 switch still disables both additions.
FfmpegRenderersFactory(context)
    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
```

If the app already builds its own `DefaultMediaSourceFactory`, you can add only the subtitle support and reuse the rest of your setup:

```kotlin
val mediaSourceFactory = existingFactory
    .setSubtitleParserFactory(FfmpegSubtitleParserFactory())
```

### Adding the renderers manually

```kotlin
val exoPlayer = ExoPlayer.Builder(context)
    .setRenderersFactory(
        object : DefaultRenderersFactory(context) {
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                super.buildAudioRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    audioSink, eventHandler, eventListener, out,
                )
                out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) {
                super.buildVideoRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
                )
                out.add(FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener))
            }
        },
    )
    .build()
```

## Subtitles

`FfmpegMediaSourceFactory` enables Media3's subtitle parsing during extraction and passes in `FfmpegSubtitleParserFactory`.

- **Sidecar ASS/SSA:** add a normal Media3 subtitle configuration with `MimeTypes.TEXT_SSA`. `FfmpegMediaSourceFactory` extracts the script as one raw sample, and `FfmpegAssRenderer` loads it into libass once. On each render call it draws only the current time at the real video output size (capped at 1920×1080, throttled to about 10 frames per second). When libass reports that the image did not change, the same bitmap is kept and no new cues are posted. Seek does not re-read or re-parse the script: the extractor re-emits the sample it read on the first load. The renderer reports that it has ended once the script sample stream is read, like Media3's `TextRenderer`, so playback reaches `Player.STATE_ENDED` while a sidecar track is selected.
- **Embedded ASS/SSA:** (for example Matroska tracks) use the same factory. The parser reads the format line and style header that Media3 puts in `Format.initializationData`. Each embedded event is rendered on its own. If two embedded events overlap, Media3 shows both bitmap cues at the same time instead of compositing them into one bitmap.
- **Styled cues:** libass renders into transparent bitmaps cropped to the subtitle bounds. A `Cue` records the original position, size and height as fractions, so the bitmap scales with the video surface.
- **Fonts:** Android system fonts (`/system/fonts`, `/product/fonts`, `/system_ext/fonts`) are loaded into libass as fallback fonts, including Roboto and Noto families. ASS `[Fonts]` sections are extracted by libass. Pass a custom list if the app ships fonts in another directory:

  ```kotlin
  FfmpegSubtitleParserFactory(fontPaths = listOf("/data/user/0/app/files/fonts/Extra.ttf"))
  ```

- **Other formats:** SRT, WebVTT, MP4 WebVTT, TTML, TX3G, PGS, VobSub and DVB are delegated to `DefaultSubtitleParserFactory`. If the native library is not present, ASS/SSA also falls back to Media3's text SSA parser.

For embedded ASS, animations are sampled at the midpoint of each event span. Sidecar ASS redraws with the current playback time. Static styling, layout, outlines, shadows, colors, fonts and multiple simultaneous lines use libass layout. Karaoke sweeps and moving transforms are not animated frame by frame.

## Audio format changes during playback

A stream can change its sample rate or channel count mid-playback (for example an HLS ad break). The native decoder emits PCM in blocks with their own sample rate and channel count, and the Kotlin decoder records the output shape for each buffer. `FfmpegAudioRenderer` watches each buffer before it reaches the `AudioSink`. When the shape changes, it reconfigures the sink and signals a discontinuity before the first buffer with the new shape is written.

## Media information and thumbnails

```kotlin
FfmpegMediaSession.open(context, uri).use { session ->
    val info = session.mediaInfo()

    println("${info.formatLongName} — ${info.durationMs} ms, ${info.bitRate} bit/s")
    info.primaryVideoStream?.let {
        println("${it.codecName} ${it.width}x${it.height} @ ${it.frameRate} fps, rotation ${it.rotationDegrees}")
    }
    info.audioStreams.forEach { println("${it.codecName}, ${it.channels} ch, ${it.sampleRate} Hz") }
    info.subtitleStreams.forEach { println("${it.codecName}, bitmap=${it.isBitmapSubtitle}") }

    // Negative time picks one third of the duration. The frame is decoded from
    // the already-open container and scaled to fit, with rotation applied.
    val thumbnail: Bitmap? = session.thumbnailAt(
        timeMs = info.durationMs / 3,
        maxWidth = 640,
        maxHeight = 360,
    )
}
```

`FfmpegMediaSession` also accepts a path (`open(path)`) or a `File` (`open(file)`). Content Uris are opened once through `ContentResolver`; the native session keeps a duplicate of the descriptor, so the caller may close its descriptor immediately. `thumbnailAt` reuses the same `AVFormatContext` and keeps the thumbnail decoder open between calls. The session is thread-safe, and `close()` releases the file, decoder and native memory.

`FfmpegMediaInfo` exposes `formatName`, `formatLongName`, `durationMs`, `bitRate`, `sizeBytes`, `videoStreams`, `audioStreams`, `subtitleStreams`, `primaryVideoStream`, `primaryAudioStream`, `chapters` and `metadata`. Stream types are `VideoStream`, `AudioStream` and `SubtitleStream`, all implementing `MediaStream`.

## Codec mapping

`FfmpegLibrary.getCodecName(mimeType)` maps Media3 MIME types to FFmpeg decoder names. `FfmpegLibrary.supportsFormat(mimeType)` checks that the loaded pack actually contains that decoder, and `FfmpegLibrary.listAvailableDecoders()` returns the sorted names of every decoder in the loaded pack (from `av_codec_iterate`). `FfmpegLibrary.isAssAvailable()` reports whether libass rendering is present (the loaded main pack or `pack-ass`). The video decoder uses `libdav1d` for AV1 when the native build includes dav1d, and `av1` otherwise. `FfmpegLibrary.getVersion()` returns the FFmpeg build identifier. The renderers use these checks when Media3 asks which formats they support.

```kotlin
val decoders = FfmpegLibrary.listAvailableDecoders()
val hasHevc = FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_H265)
```

## Performance

- `FfmpegVideoDecoder` uses fixed input and output buffer pools (`DrainingDecoder`). Flush clears the pools and resets the native decoder. End-of-stream input is decoded repeatedly until all delayed frames are emitted.
- Frames before the output start time (seek catch-up) are dropped in C++ before any conversion or copy. During catch-up, `skip_loop_filter` and `skip_frame = AVDISCARD_NONREF` are enabled, then restored when the target time is reached.
- The surface path caches the non-HDR RGBA converter and reuses it for every frame. Only HDR (PQ/HLG) frames use the color-managed swscale path.
- Converted frames are drawn to the video `Surface` through an EGL window surface and OpenGL ES 2: the image is uploaded to a texture and a fullscreen quad rotates and scales it on the GPU. This releases the Surface producer when the decoder is disabled, so `DecoderManager` can switch to MediaCodec on the same `SurfaceView` or `TextureView`. When EGL or OpenGL ES is unavailable or fails on a device, frames are copied into the locked window buffer by the CPU instead; that path keeps the Surface connected until the Surface is destroyed, so a later switch to MediaCodec needs a new Surface.
- A frame whose decoder output carries no timestamp gets the time of its input packet, or the previous frame time, so the renderer never sees `C.TIME_UNSET`.
- Frame threads default to the number of fast CPU cores (max frequency within 80% of the highest) and are capped at 8. Pass `threads` to `FfmpegVideoRenderer` to override it.
- To measure a device on one fixed file, read the `NextFFmpeg` log tag. For every converted frame the native code logs `video timing pts_us=... decode_ms=... convert_ms=... skipped=...`. `decode_ms` is the `avcodec_receive_frame` time, `convert_ms` is conversion, rotation, copy and surface post, and `skipped` is the number of frames dropped before conversion since the previous line:

  ```bash
  adb logcat -s NextFFmpeg
  adb shell dumpsys meminfo <package>   # memory after playback
  ```

## Testing

```bash
./gradlew :core:testDebugUnitTest
```

The JVM unit tests cover the decoder manager mode rules, the renderer wrapping for runtime decoder switching, the draining decoder, codec mapping, the verified parser wrappers, the native handle reaper (the reaper test forces a garbage collection and checks that the handle is released), the ASS renderer's sample stream handling, the ASS cue layout and the subtitle parser's size limit. They do not need an Android device or the native library. A GitHub Actions workflow runs these tests, debug builds of `core` and every pack, the JNI signature check and the profile config check on each push and pull request; the workflow needs the Android SDK on the runner and does not build the native libraries.

Instrumented tests run on a device or emulator:

```bash
./gradlew :core:connectedDebugAndroidTest
```

They check the reaper on the Android runtime, the JNI bridge to the verified parsers (single- and multi-threaded), and that `ExoPlayer` reaches `STATE_ENDED` and shows a bitmap cue when a generated audio file is played with a sidecar ASS subtitle. The tests that call into native code are skipped when the test APK has no `libnextffmpeg.so`; build the native libraries first to run them.

Two checks need no Android SDK. `verification/run_bridge.sh` compiles the C bridge with the same minimal Lean runtime as the Android archive and runs `verification/c/verified_bridge_test.c`, including a concurrent initialization from several threads. `verification/run.sh` proves the video math with Z3 (see below).

`verification/jni_signature_check.py` compares every `external fun` in `FfmpegNative.kt` and `FfmpegAssNative.kt` with its `JNIEXPORT` definition. A changed parameter type is otherwise only reported on a device, when the JVM resolves the native method:

```bash
python3 verification/jni_signature_check.py \
    core/src/main/java/dev/nextplayer/ffmpeg/FfmpegNative.kt \
    core/src/main/java/dev/nextplayer/ffmpeg/FfmpegAssNative.kt core/src/main/cpp
```

After the native libraries are built, `verification/check_pack_symbols.py` checks every profile output directory: the expected shared libraries are present, `libass.so` is present only in `full` and `ass`, the FFmpeg libraries are absent from `ass`, and the JNI libraries export only the entry points of their profile:

```bash
python3 verification/check_pack_symbols.py native/ffmpeg/output
```

Add profile names after the directory to check only those profiles, for example `hevc`. The JNI library `libnextffmpeg.so` is built by the pack module's CMake step, so copy the libraries from the pack AAR (`jni/<abi>/`) into the profile directory before running the check.

The profile configs can be checked without the NDK with `--print-config`:

```bash
for profile in lite hevc av1 full ass; do
  bash native/build.sh --profile="$profile" --print-config >/dev/null
done
```

## Building from source

The native build compiles FFmpeg, dav1d and libass for one profile and the selected ABIs. Each pack's CMake build then compiles the JNI bridge against that profile. The native build is not run by default because it needs an Android NDK and the Meson/Ninja tools.

Prerequisites on Linux or macOS:

- JDK 17 or newer for Gradle
- Android SDK with NDK `27.3.13750724` (or another NDK set through `ANDROID_NDK_VERSION`) and CMake `3.22.1`
- `make`, `curl`, `tar`, `pkg-config`, `python3`
- `meson` and `ninja` (`python3 -m pip install --user meson ninja`)
- `ANDROID_HOME` set, or `sdk.dir` in `local.properties`

The build uses one script and one config per profile:

```bash
# Build one profile (default full) for all ABIs:
./gradlew nativeBuild -PnextffmpegProfile=hevc

# Or call the script directly. ABIS and --print-config are supported:
./native/build.sh --profile=hevc --abis="arm64-v8a"
./native/build.sh --profile=all

# Native libraries, JNI bridge and AAR in one invocation. The JNI build runs
# after nativeBuild and packages the ABIs it produced for that profile.
./gradlew nativeBuild :pack-hevc:assembleRelease -PnextffmpegProfile=hevc

# Build core and a pack, and run JVM unit tests.
./gradlew :core:testDebugUnitTest :pack-full:assembleRelease -PnextffmpegProfile=full
```

Profiles live in `native/profiles/<profile>.conf`. Each file lists the decoders, parsers and demuxers, and whether to build dav1d and libass:

| Profile | Module | FFmpeg | dav1d | libass |
|---------|--------|--------|-------|--------|
| `lite` | `pack-lite` | H.264, AAC, MP3, FLAC, Opus, Vorbis, PCM; MP4/MKV/MP3/AAC/FLAC/OGG/WAV/subtitle demuxers | no | no |
| `hevc` | `pack-hevc` | `lite` + HEVC, AC-3, E-AC-3, DTS; AVI/FLV/MPEG-TS demuxers | no | no |
| `av1` | `pack-av1` | `hevc` + AV1, VP8, VP9, `libdav1d`; WebM/IVF demuxers | yes | no |
| `full` | `pack-full` | every decoder, parser and demuxer of the original build | yes | yes |
| `ass` | `pack-ass` | none (no FFmpeg libraries) | no | yes |

Each profile has its own build directory and output directory, so profiles do not share stale FFmpeg configs. Output lives under `native/ffmpeg/output/<profile>/<abi>/` and holds the shared libraries directly plus `include/`. Each pack detects its profile output and packages only the ABIs that exist, even if only one ABI is shipped. `ABIS`, the profile and the NDK version are inputs of the `nativeBuild` task. An unsupported ABI or profile name fails during Gradle configuration. The script pins:

- FFmpeg `9.0.1`, configured with `--disable-everything` plus only the decoders, parsers and demuxers of the profile; file and pipe protocols only
- dav1d `1.5.1` as a static AV1 decoder linked into `libavcodec.so` in profiles with `WITH_DAV1D=1` (ARM64 uses its assembly; x86_64 needs `nasm` for assembly and builds without it otherwise)
- FFmpeg compiled with `-O3`; `--enable-small` is not used because it trades speed for size
- libass `0.17.5` with FreeType, FriBidi and HarfBuzz; no Fontconfig; built only in profiles with `WITH_ASS=1`
- 16 KB page-size alignment for Android 15+ devices

The JNI bridge sources live in `core/src/main/cpp`. `core/src/main/cpp/pack.cmake` is shared by all packs: each pack's `CMakeLists.txt` sets its profile, library name and ASS flag. A main pack builds `libnextffmpeg.so`; `pack-ass` builds `libnextffmpeg_ass.so` and ships `libass.so`. FFmpeg and libass are linked as shared libraries (LGPL compliance and simpler updates). See each project for its license terms.

## Formal verification

Two independent checks live in `verification/`.

### Lean 4 verified bitstream parsers

The H.264 and AAC header parsers are written in Lean 4 and proven with the Lean kernel. Lean generates the C code with its C backend, and `libnextffmpeg.so` links that code through a small JNI bridge.

Files:

- `verification/lean/NextFfmpegVerified/BitReader.lean`: bounds-safe bit reader, `ue(v)` and `se(v)` Exp-Golomb codes.
- `verification/lean/NextFfmpegVerified/H264.lean`: NAL unit header, RBSP emulation-prevention removal, fixed SPS header fields, AVCDecoderConfigurationRecord header.
- `verification/lean/NextFfmpegVerified/AAC.lean`: ADTS header fields and frame length checks.
- `verification/lean/NextFfmpegVerified/Export.lean`: C entry points and packed 64-bit result layout.
- `verification/bridge/`: plain C facade and the minimal Lean runtime initialization used on Android.
- `verification/build_android_verified.sh`: builds `libnextffmpeg_verified.a` for `arm64-v8a` and `x86_64`.

The proofs use only the Lean 4 kernel (`omega`, `decide`, structural induction, `Nat`/`UInt8` lemmas). They do not need Mathlib. What is proven for every input:

- the bit reader never reads past the byte array; every successful read moves forward and stays inside the buffer;
- `readBits n` consumes exactly `n` bits and returns a value below `2^n`;
- `ue(v)` rejects codes with 32 or more leading zeros and returns a value below `2^32 - 1`; `se(v)` fits in a signed 32-bit integer;
- the NAL header type and `nal_ref_idc` stay in their bitfield ranges, and the forbidden-zero-bit is rejected;
- RBSP unescaping terminates and never returns more bytes than its input;
- a successful SPS parse consumes 25 bits to the end of the input and keeps `seq_parameter_set_id` below `2^32 - 1`;
- an ADTS parse keeps the channel configuration below 8, the sampling index at most 12, and requires the frame length to cover the header and fit in the supplied buffer.

Run the Lean proofs and the host parser test (18 checks):

```bash
LEAN_HOME=/path/to/lean-4.37.1 bash verification/run_lean.sh
```

Build the Android static archives (needs the Lean 4.37.1 toolchain, the Lean 4.37.1 source tree for `src/runtime`, and the Android NDK):

```bash
LEAN_HOME=/path/to/lean-4.37.1 LEAN_SRC=/path/to/lean4-src bash verification/build_android_verified.sh
```

Then rebuild the AAR. `CMakeLists.txt` links `libnextffmpeg_verified.a` when it exists.

Kotlin API (`FfmpegVerified`):

```kotlin
val nal = FfmpegVerified.parseH264NalHeader(byteArrayOf(0x67))
// nal.nalUnitType == 7, nal.nalRefIdc == 3

val sps = FfmpegVerified.parseH264SpsHeader(rbsp)   // profile, constraints, level, spsId
val adts = FfmpegVerified.parseAacAdtsHeader(frame) // frameLength, sample rate, channels
val rbsp = FfmpegVerified.unescapeH264Rbsp(nalPayload)
```

Each function returns `null` for invalid or truncated input. The verified archive needs no extra shared library on Android: it uses a minimal Lean runtime compiled without mimalloc, IO, or optional dependencies. Only the fixed header fields are parsed, not the full SPS syntax or slice data. The Lean code is not on the playback path; FFmpeg still decodes the media.

The runtime is initialized once with `std::call_once`, and every thread that enters the bridge initializes its thread-local runtime state (`verification/bridge/lean_runtime_init.cpp`). The generated module initializers are not run: they only call the runtime initialization and the initializer of the Lean core library, which is not part of the minimal runtime. The parser code defines no module-level constants, so there is nothing they would set up. `verification/minimal_runtime.sh` lists the runtime sources, is shared by the Android and host builds, and fails the build if the generated C ever defines module-level constants. Parts of the runtime and the generated initializers refer to the core library and are only removed by the linker: link the archive with `-ffunction-sections`, `-fdata-sections` and `--gc-sections`, as `CMakeLists.txt` does.

Run the host test of the bridge and the minimal runtime (11 checks, needs the generated C from `run_lean.sh`):

```bash
LEAN_HOME=/path/to/lean-4.37.1 LEAN_SRC=/path/to/lean4-src bash verification/run_bridge.sh
```

### Z3 checks for the video math header

`verification/verify_math.py` proves integer properties of `nextffmpeg/src/main/cpp/video_math.h` (rotation, the corner mapping used for OpenGL ES texture coordinates, alignment, YUV layout, audio return codes) with the Z3 SMT solver and checks the compiled C++ header against the same models.

```bash
python3 -m pip install z3-solver
bash verification/run.sh
```

## Limitations

- FFmpeg video decoding and the conversion to RGBA use the CPU; only the final rotation and scaling run on the GPU. Use the default priority (`ON`) for hardware decoding when available; use `setPreferFfmpeg(true)` only when software decoding is wanted.
- HDR10 (PQ) and HLG are tone mapped to SDR with FFmpeg's swscale color management. HDR10+ and Dolby Vision dynamic metadata and enhancement layers are not applied.
- YUV output mode for `VideoDecoderOutputBufferRenderer` does not apply display rotation; the Surface mode does.
- `FfmpegMediaSession` supports local files and `content:` / `android.resource:` Uris. The bundled FFmpeg build has no network protocols, so `http:`, `https:` and similar Uris are rejected with a clear `IOException`. Stream those through Media3's data sources instead.
- DRM-protected tracks are reported as unsupported to Media3.
- The Lean-verified parsers cover H.264 NAL/SPS headers and AAC ADTS headers only. They are not a full H.264 or AAC decoder. The Android archive is built for `arm64-v8a` and `x86_64`, not `armeabi-v7a`.
- The Lean `libnextffmpeg_verified.a` archives are build outputs (ignored by Git). Without them the AAR still builds, but the `FfmpegVerified` native functions are absent.
- ASS animations and karaoke effects are not rendered frame by frame; each event span uses a midpoint snapshot.
- Sidecar ASS/SSA scripts render overlapping events into one composite bitmap per time interval. Embedded Matroska ASS events render one sample at a time, so overlapping embedded events become separate cues.
- Embedded fonts from Matroska attachments are only available when the extractor surfaces them as `BinaryFrame` metadata. Stock Media3 extraction currently does not do that; use ASS `[Fonts]` sections or put fonts in a directory and pass it to `FfmpegSubtitleParserFactory`.

## Project layout

```
core/src/main/java/dev/nextplayer/ffmpeg/        Kotlin API and Media3 integration
core/src/main/cpp/                               JNI sources, pack.cmake and EGL surface output
core/src/test/, core/src/androidTest/            JVM unit tests and instrumented tests
pack-lite/, pack-hevc/, pack-av1/, pack-full/    Main packs: CMake build + native libraries
pack-ass/                                        Optional libass pack (no FFmpeg)
native/build.sh                                  Profile-aware FFmpeg, dav1d, libass build
native/profiles/<profile>.conf                   Decoder, parser, demuxer and feature lists
verification/lean/                               Lean 4 proofs and exported parsers
verification/bridge/                             C facade and minimal Lean runtime init
verification/c/                                  host tests for generated C and the bridge
verification/                                    Z3 proofs, Lean runner, bridge host test, pack symbol check
```
