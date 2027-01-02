# Architecture

FFMedia3 adds FFmpeg's decoders and demuxers and libass rendering to Media3. It is organised as
one Gradle module per feature, each with at most one native library, so that a project depends
on — and ships — only the features it uses. This note describes the layers, what each module is
responsible for, the rules the modules follow and how those rules are checked.

## The layers

```
app
 └── renderers factory / media source factory / MediaInfoReader
      ├── Kotlin modules (one per feature) ── JNI classes, one per native library
      │      └── native/ffmedia3/<feature>/ ── C/C++, linked into libffmedia3_<feature>.so
      │             └── an FFmpeg build of its own, with the components of the feature
      └── Media3 (player, renderers, extractors, text renderers)
```

Three kinds of code, in three directories:

| Layer | Where | What |
| --- | --- | --- |
| Kotlin API | `ffmedia3-<module>/src/main/java/io/ffmedia3/<module>/` | the public types of the feature and the Media3 integration (renderers, extractor, readers) |
| JNI | `io.ffmedia3.<module>.internal.<Module>Native` in Kotlin; `native/ffmedia3/<feature>/<feature>_jni.cpp` in C++ | the method tables, handle conversion and exceptions; no decoding logic |
| Native features | `native/ffmedia3/<feature>/*.cc`, `common/` | demuxing, decoding, scaling, rendering; written against FFmpeg, independent of JNI |

## Modules and responsibilities

| Module | Responsible for | Depends on | Native library |
| --- | --- | --- | --- |
| `ffmedia3-common` | The vocabulary the other modules share: `DecoderMode` and `DecoderModes` (which decoders to use, changeable at run time), `CodecSpecificData` (codec private data in the layout Media3 expects), `FfmpegDecoderNames`, the FFmpeg error codes, `EmbeddedFontConsumer`, and `NativeLibraryLoader` (loads a feature's library once per process and remembers the outcome). No native code, no FFmpeg, and no ExoPlayer: a project that only reads media information or extracts does not pull the player in. | Media3 `media3-common` | — |
| `ffmedia3-text` | The text renderer interfaces (`TextRendererFactory`, `TextRenderersFactory`), `SubtitleTiming` (moving subtitles while playing) and the plain-text SSA renderer. They are ExoPlayer renderers, which is why they are not in the common module. | common; ExoPlayer | — |
| `ffmedia3-extractor` | Reading containers FFmpeg knows and Media3 does not: `FfmpegExtractor` (the Media3 `Extractor`), `FfmpegExtractorsFactory`, the bitmap subtitle decoding while reading (`FfmpegSubtitleParser`), and the public `Demuxer` API for everything else that reads a file. | common | `libffmedia3_extractor.so`: demuxers, parsers, bitstream filters, `dvdsub`, `xsub` |
| `ffmedia3-media` | Information about a file without a player: `MediaInfoReader` (container, streams, chapters, metadata, attachments, cover art through the platform's image decoder). Owns the byte sources (`FileReader`, `DataSourceReader`, `ParcelReader`). | extractor (through `Demuxer`) | — |
| `ffmedia3-thumbnail` | Frames as bitmaps: `Thumbnailer` composes the extractor (seeking and reading the video track) and the video module's one-shot decoder (`FfmpegFrameDecoder`), selecting the frame of the requested time and owning the frames it decodes. Exposes `thumbnail`/`thumbnails` as extensions of `MediaInfoReader`. | extractor, media, video | — |
| `ffmedia3-audio` | FFmpeg audio decoding inside Media3's audio path: `FfmpegAudioRenderer` (a `MediaCodecAudioRenderer` whose codec list includes FFmpeg's decoders), `FfmpegMediaCodecAdapter` (decodes where a `MediaCodec` would), `FfmpegAudioRenderers` (adds the renderer to any renderers factory). | common | `libffmedia3_audio.so`: audio decoders, swresample |
| `ffmedia3-video` | FFmpeg video decoding: `FfmpegVideoRenderer` (a `DecoderVideoRenderer` drawing through OpenGL ES 3), `FfmpegVideoDecoder` (frame-threaded decoding, frame registry), `FfmpegFrameDecoder` (one-shot decoding), `FfmpegVideoRenderers` (adds the renderer to any renderers factory and places it by decoder mode). | common | `libffmedia3_video.so`: video decoders, swscale |
| `ffmedia3-ass` | libass rendering of ASS/SSA: `LibassTextRendererFactory`, the decoder, embedded fonts, the font registry. `useLibassSubtitles` installs it on any factory that takes a `TextRendererFactory`. | common, text | `libffmedia3_ass.so`: libass (no FFmpeg: the module depends on no extractor or decoder) |
| `ffmedia3-all` | The aggregate (`FfmpegRenderersFactory`, `FfmpegMediaSources`, `FfmpegMedia3`): composes the modules above; contains no logic of its own. Artifact `io.ffmedia3:ffmedia3`. | all | — |

## Rules the modules follow

1. **A module imports only what it declares.** A module's sources import packages of its own
   module or of a module it names as a dependency in its `build.gradle.kts`; transitive
   dependencies are not used directly. `modules_check.py` compiles every module alone, with only
   its declared dependencies on the classpath, so an undeclared use fails there exactly as it
   would in Gradle.
2. **The graph is acyclic and closed.** No module depends, directly or indirectly, on itself;
   `ffmedia3-all` is the only module that depends on the feature modules as a group. The
   dependency graph is modelled in `verify/FeatureSelection.tla` from the build files and checked
   with TLC.
3. **Packages are not split.** Every package belongs to one module (`io.ffmedia3.audio` is the
   audio module's, and so on); the aggregate keeps the root package `io.ffmedia3`.
4. **A native library belongs to exactly one module.** The JNI class is
   `io.ffmedia3.<module>.internal.<Module>Native`, it loads `ffmedia3_<module>` and the library
   registers its methods on that class. `jni_table_check.py` compares the three; the library is
   built into that module's `jniLibs`.
5. **A library exports nothing but `JNI_OnLoad`** (`jni_exports.map`, `-Wl,--no-undefined`): the
   libraries cannot reach into each other's symbols, so each can be replaced, or left out,
   independently. `native_split_check.sh` links each library alone from its own sources and
   checks its exported symbols.
6. **Native code is written against FFmpeg, not JNI.** The JNI shells convert handles, check
   arguments and translate exceptions (`common/jni_support.h`); the features themselves
   (`Demuxer`, `VideoDecoder`, `FrameScaler`, `GlRenderer`, `AssRenderer`, ...) have no JNI
   dependency and are tested on the desktop against a host FFmpeg.
7. **A feature whose library is missing degrades, it does not fail.** `NativeLibraryLoader`
   loads a library once; when it cannot be loaded (not packaged for the device's ABI, or its
   initialisation failed), the feature's entry point reports it unavailable
   (`FfmpegAudio.isAvailable`), renderers claim no format, the extractor recognises no file, and
   Media3's own components take over.
8. **Each library has its own FFmpeg build.** FFmpeg's set of decoders is fixed by
   `configure`, so a library cannot share another's `libavcodec` and still leave decoders out.
   `scripts/build-native.sh` configures FFmpeg once per profile (extractor, audio, video) with
   only that profile's components; `ffmpeg_profiles_check.py` checks the lists against the FFmpeg
   source and against the decoders the code names.

## How a request flows

**Playback.** The app hands `FfmpegRenderersFactory` to `ExoPlayer.Builder`. The factory asks
`FfmpegAudioRenderers.build` and `FfmpegVideoRenderers.build` for the FFmpeg renderers and adds
Media3's own for the rest; which renderer takes a format follows from their order and from
`DecoderMode`. The audio renderer hands packets to `FfmpegMediaCodecAdapter`, which calls
`AudioNative`; the video renderer hands them to `FfmpegVideoDecoder`, which decodes on its own
thread through `VideoNative` and draws frames with OpenGL. The media sources come from
`FfmpegMediaSources`: Media3's extractors first, `FfmpegExtractor` for a container they do not
recognise.

**Thumbnails.** `MediaInfoReader.thumbnail` opens the file's demuxer, `Thumbnailer` seeks the
video track to the key frame before the requested time, reads the track's packets through
`Demuxer.readPacket`, offers them to `FfmpegFrameDecoder` (low latency: no frame threading), and
keeps the first frame presented at or after the requested time (the last one before it when the
track ends first). The frame is scaled by the video library (`FrameScaler`, whose size
arithmetic is proved with Z3) and returned as a `Bitmap`; every frame decoded is released.

## Extension points

* **A renderers factory of the app** composes the modules it needs: `FfmpegAudioRenderers.build`
  and `FfmpegVideoRenderers.build` add the FFmpeg renderers around the factory's own (the README
  shows the audio case).
* **A text renderer factory** is anything implementing `TextRenderersFactory`;
  `useLibassSubtitles` installs libass on any of them.
* **A byte source** for the demuxer is anything implementing `NativeReader` (a file, a Media3
  `DataSource`, an in-memory buffer); `MediaInfoReader` wraps the common ones.
* **FFmpeg components** are added to the lists of `scripts/build-native.sh`; the MIME-type tables
  (`audio_mime.cc`, `video_mime.cc`, `stream_mime.cc`) decide which decoder a format uses.

## Verification hooks in the code

The structure is what makes the library checkable without a device:

* pure arithmetic is isolated in files without JNI or FFmpeg (`picture_size.c`, `frame_table.c`,
  `nal_stream.c`, `font_cmap.c`) so that CBMC and Z3 can prove it for all inputs;
* the frame-handling protocols are small classes with narrow interfaces (`ThumbnailReader`
  behind `VideoPackets`/`FrameDecoder`), specified in TLA+ and unit-tested with fakes;
* the Kotlin/JNI boundary is declared once per library and cross-checked in both directions
  (method tables, registered class, loaded library, keep rules).
