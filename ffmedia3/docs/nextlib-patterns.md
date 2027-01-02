# Design patterns adopted from nextlib

[`anilbeesetti/nextlib`](https://github.com/anilbeesetti/nextlib) ("NextLib is a library for
adding ffmpeg codecs to Media3", GPL-3.0) was studied **as a conceptual reference only**. No code
was copied; this note records the design patterns found in its architecture, what ffmedia3
already did equivalently, and what was adapted. The study covered the JNI layer
(`ffvideo.cpp`, `ffaudio.cpp`, `ffcommon`), the Media3 bridge (`FfmpegVideoDecoder`,
`FfmpegVideoRenderer`, `DrainingDecoder`, `DecoderManager`), the build system (one Gradle setup
task that builds FFmpeg plus dav1d, libass and their dependencies for four ABIs) and the
documentation of decoder switching and extraction.

## Summary

| nextlib pattern | ffmedia3 before | Adaptation |
| --- | --- | --- |
| Opaque native decoder handle and an explicit lifecycle API (initialise, reset, release, send, receive, render, release frame) | Same design (`FfmpegNative`, `RegisterNatives`) | Kept |
| Frame ownership: the Java output buffer owns the decoded `AVFrame` through a `decoderPrivate` handle, no pixel copy across JNI, bit depth and colour metadata preserved | Same design | Kept; handles are now validated by a generation-tagged table (proved with CBMC) |
| **Never drop input on `EAGAIN`**: when `avcodec_send_packet` reports a full output queue, frames are moved to a pending list and the same packet is sent again | The packet was dropped and reported as an error, which corrupts streams with inter-frame dependencies (VP9 reference frames, AV1) | **Adopted** in `VideoDecoder::sendPacket` |
| **Reclaim frames the renderer still holds on release**: every output buffer is tracked, and after the decode thread has stopped `release()` frees the native frames of queued *and held* buffers and clears the handles, so a later release by the renderer is harmless | Only queued output was released; Media3's `DecoderVideoRenderer.releaseDecoder()` drops the held buffer without releasing it, so one decoded frame (several MB at 1080p 10-bit) leaked on every decoder release | **Adopted** in `FfmpegVideoDecoder` (`allOutputs`, `releaseNativeFrame`), plus a pool-membership flag so a buffer can never be returned to the pool twice |
| **Container colour hints at decoder creation**: for HDR10 the colour metadata that the decoder leaves unspecified is completed with BT.2020/PQ/limited | Frames with unspecified metadata were displayed as SDR | **Adopted**: the container's transfer characteristic is passed to `videoCreate` |
| Decode thread with a lock, bounded input/output pools, a flush flag checked after decoding, output-pool exhaustion as backpressure, and the end-of-stream input re-queued until the end-of-stream output arrives | Equivalent structure; the end of stream is drained in one pass | Kept; the lock protocol is now **modelled and proved with TLA+/TLC** |
| Surface lifecycle: reacquire the native window only when the surface object changes, release it on release | EGL surface is recreated on surface change by `GlRenderer::ensureSurface` | Kept |
| Interlaced flags (`isInterlaced`, `isTopFieldFirst`) handed to the renderer | Not handled (frames are treated as progressive) | Not adopted; a documented limitation |
| HDR10 output: `sws_scale_frame` tone maps on the CPU and PQ output is capped at 1280 pixels "until GPU tone mapping is available" | GPU path | ffmedia3 keeps 10-bit precision in 16-bit GPU textures and tone-maps PQ/HLG in the fragment shader; the tone mapping is pinned by anchors derived from ST 2084/HLG |
| Media3's 8-bit planar YUV output mode | Not used (private-frame surface mode only) | Kept |
| Runtime switching between hardware and FFmpeg decoders (`DecoderManager`), FFmpeg demuxing of progressive media, `codecs`-aware platform capability checks | `DecoderMode` chosen at renderer construction; FFmpeg extractor | The extractor now emits the RFC 6381 `codecs` string (profile and level) for H.264/HEVC so that `DecoderMode.AUTO` falls back to software only when the platform lacks the exact profile (HEVC Main 10); runtime switching was not adopted |
| dav1d bundled for AV1 | FFmpeg's native `av1` decoder, which fails on many streams | Not bundled (it would add a Meson cross build); `scripts/build-native.sh --with-dav1d` builds it as an optional part of the FFmpeg build, and `preferredVideoDecoder()` in `native/ffmedia3/video/video_mime.cc` uses it for AV1 whenever the FFmpeg build contains it |
| Regression tests in C++ under `src/test/cpp` with fixture media | Host harness under ASan (`native/ffmedia3/host`) | Kept; the harness now covers frame-handle safety and end-to-end GPU rendering |

## What was not adopted, and why

* **Runtime decoder switching** was first left out as an application-level feature; it has
  since been adopted in a form that needs no track selector hook (see below).
* **dav1d** is not bundled by default because it adds a Meson-based cross build and a large
  dependency. It is available as an option of the FFmpeg build (`--with-dav1d`), and the decoder
  choice at runtime prefers it over FFmpeg's own `av1` decoder, whose limits the README lists.
* **CPU tone mapping**: the GPU path avoids the resolution cap and keeps the CPU free for
  decoding.

## Second study: nextlib and nextffmpeg

A later pass compared ffmedia3 with nextlib and with a second library, nextffmpeg (whose archive
ships no licence file), in the same way: by reading, with no code taken. What it adopted:

| Idea | Found in | ffmedia3 implementation |
| --- | --- | --- |
| Shared objects aligned for 16 KiB memory pages | both | `-Wl,-z,max-page-size=16384` in `native/ffmedia3/CMakeLists.txt`; `scripts/check-page-alignment.sh` verifies a built library |
| Not decoding frames the player will not show while catching up after a seek or a stall | nextffmpeg | `FfmpegVideoRenderer` passes the playback position to `VideoDecoder::setDiscardBefore`; FFmpeg's `AVDISCARD_NONREF` skips non-reference frames, reference frames are released at once |
| Subtitle delay and speed changed while playing | nextlib | `SubtitleTiming`, applied by the text renderer's decoder (`TimedSubtitleDecoder`) |
| Decoder mode changed while playing | both | `DecoderModes` and `FfmpegRenderersFactory.setDecoderModes`; `DecoderModes.applyTo(player)` prepares the current item again in place |
| Subtitles decoded by FFmpeg | nextlib | `native/ffmedia3/extractor/subtitle_decoder.cc` and `FfmpegSubtitleParser`, for what Media3 1.11.2 cannot parse itself: XSUB (DivX) and VobSub without the palette of an index file |
| Thumbnail times counted from the start of the video stream | both | `thumbnail.cc` adds the stream's start time |

Not adopted: decoding PGS and DVB with FFmpeg (Media3's own parsers handle them), FFmpeg's text
subtitle decoders (they need the timings of FFmpeg's demuxers, and Media3 parses text), mbedTLS
(nextlib's TLS for its network stack; ffmedia3 leaves networking to Media3's `DataSource`) and
Lean proofs (ffmedia3's TLA+ and CBMC models cover its critical paths).

## Licence

nextlib is GPL-3.0; ffmedia3 is Apache 2.0 with LGPL FFmpeg. Only ideas were taken, from both
libraries: an automated comparison found none of the lines added in the second study in either
library, apart from Media3 `import` lines, Media3 interface signatures and one generic C++
allocation line.
