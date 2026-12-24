# NextLib media3ext 0.8.4-fsmedia-s1 — binary and corresponding source

This folder holds the NextLib binary used by FS MEDIA and the source code
needed to comply with the GNU General Public License v3.0 (GPL-3.0).

## Binary

- `binary/nextlib-media3ext-0.8.4-fsmedia-s1.aar`
  - SHA-256: `21ff8e777c1e06ba7e72c87383261ed0250fde125d087cabdbb727c28c40fa43`
  - Matches the checksum in `gradle/verification-metadata.xml` of the FS MEDIA source.
  - Contains `arm64-v8a` and `x86_64` only: `libavcodec.so`, `libavutil.so`,
    `libswresample.so`, `libswscale.so`, `libmedia3ext.so`.
- `binary/nextlib-media3ext-0.8.4-fsmedia-s1.pom`
  - SHA-256: `5ee31b9d8b5ffff806b3c5efa094c61e6742ebe473d90757fccad2cd96aff43c`
  - Declares GPL-3.0 and the original NextLib dependency versions.

## Source

`source/` holds the unmodified upstream source archives:

| Component | Version | License | Archive | SHA-256 |
|---|---|---|---|---|
| NextLib | v0.8.4 | GPL-3.0 | `nextlib-v0.8.4.tar.gz` | `8a0b5a1341af2461375a5d186ac7c7d58cd23a7a0cea52ddb8d263b7f87a925e` |
| FFmpeg | 6.0 | GPL-3.0 (build uses `--enable-version3`) | `ffmpeg-6.0.tar.gz` | `f4ccf961403752c93961927715f524576d1f4dd02cd76d8c76aed3bbe6686656` |
| libvpx | 1.13.0 | BSD-3-Clause | `libvpx-1.13.0.tar.gz` | `cb2a393c9c1fae7aba76b950bb0ad393ba105409fe1a147ccd61b0aaa1501066` |

Upstream origins:
- NextLib: https://github.com/anilbeesetti/nextlib (tag `v0.8.4`)
- FFmpeg: https://ffmpeg.org/releases/ffmpeg-6.0.tar.gz
- libvpx: https://github.com/webmproject/libvpx (tag `v1.13.0`)

mbedtls and the FFmpeg avformat/demuxer/network code are **not** part of this
build and are not included.

## What changed relative to upstream NextLib v0.8.4

- The Java/Kotlin layer and `libmedia3ext.so` are identical to NextLib v0.8.4.
- FFmpeg 6.0 native libraries are rebuilt for `arm64-v8a` and `x86_64` only
  (upstream builds four ABIs).
- FFmpeg is configured with only the AC3 and MLP parsers, no BSF, no
  avformat/demuxers/protocols, and the same 21 decoders as upstream:
  `vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca
  mlp truehd h264 hevc mpeg2video mpegvideo libvpx_vp8 libvpx_vp9`.
  libvpx 1.13.0 is built as a static library and linked into `libavcodec.so`.
- No source file of NextLib, FFmpeg, or libvpx was modified.

The exact configure flags are embedded in the shipped `libavcodec.so` and are
reproduced in `build_ffmpeg_s1.sh`.

## How to rebuild

Requirements: Linux x86_64 host, JDK 17, Android SDK with NDK 28.2.13676358
and CMake 3.22.1, `make`, `pkg-config`, `yasm` (included in the NDK toolchain).

```bash
export ANDROID_NDK_HOME=/path/to/android-sdk/ndk/28.2.13676358
bash build_ffmpeg_s1.sh
```

The script unpacks the three archives into `build-s1/`, builds libvpx and
FFmpeg, and writes the native libraries to
`build-s1/nextlib-0.8.4/ffmpeg/output/{lib,include}/<abi>/`.

Then build the AAR from `build-s1/nextlib-0.8.4`:

1. In `media3ext/build.gradle.kts`, set
   `abiFilters += listOf("arm64-v8a", "x86_64")` and set `ndkVersion` to
   `28.2.13676358`.
2. Run `./gradlew :media3ext:assembleRelease` with JDK 17 and the Android SDK.

Note: the original build script (`tools/ffmpeg-s1/build_ffmpeg_s1.sh`) was not
present in the FS MEDIA source tree. This script was reconstructed from the
configure flags stored inside the shipped `.so` files and from NextLib's
upstream `ffmpeg/setup.sh`. The build machine paths differ from the ones in
the shipped binaries, but those strings do not change code behavior.

## License

NextLib and the FFmpeg build are licensed under GPL-3.0. The full license text
is in `LICENSE-GPL-3.0.txt`. libvpx is licensed under BSD-3-Clause; see the
license file inside its source archive. NextLib's upstream `LICENSE` is inside
`nextlib-v0.8.4.tar.gz`.
