#!/usr/bin/env bash
#
# Cross-compiles everything native that FFMedia3 ships, for the requested Android ABIs:
#
#   1. (ass only) FreeType, HarfBuzz, libunibreak (CMake) and FriBidi, libass (Meson);
#      (--with-dav1d) libdav1d (Meson), the video feature's FFmpeg is then built with it
#   2. FFmpeg once per feature that needs it, each build containing only that feature's
#      components (LGPL; no external libraries except libdav1d):
#         extractor  demuxers, parsers, bitstream filters and the bitmap subtitle decoders
#         audio   the audio decoders (and swresample)
#         video   the video decoders (and swscale)
#   3. The JNI libraries (CMake), one per feature:
#         libffmedia3_extractor.so, libffmedia3_audio.so, libffmedia3_video.so, libffmedia3_ass.so
#
# This is what lets a project ship only what it uses: an app that depends on the audio module
# alone gets libffmedia3_audio.so with FFmpeg's audio decoders and not one video decoder.
# FFmpeg's set of decoders is fixed when it is configured, so a library cannot share another's
# libavcodec and still leave decoders out; each feature therefore links its own FFmpeg build.
# The cost is that libavutil (and the common parts of libavcodec) are present once per library
# a project ships.
#
# The resulting .so files are copied into the Gradle modules' src/main/jniLibs/<abi>/
# directories so the library can be consumed without an NDK.
#
# Requirements: Android NDK (r26+), CMake >= 3.22, Ninja, Meson >= 1.1, pkg-config, make,
# and the source tarballs fetched by scripts/fetch-native-sources.sh.
#
# Usage:
#   scripts/build-native.sh [--abis "arm64-v8a armeabi-v7a x86 x86_64"] [--ndk DIR]
#                           [--sources DIR] [--jobs N] [--stage all|deps|ffmpeg|library]
#                           [--features "extractor audio video ass"] [--no-subtitles]
#                           [--with-dav1d] [--ffmpeg-extra-configure "FLAGS"]
#
# --features builds only these native libraries (default: all four); --no-subtitles is short for
# --features without "ass". The lists of FFmpeg components of each feature are the variables
# FFMPEG_<FEATURE>_... below; scripts/desktop-checks/ffmpeg_profiles_check.py checks that every
# name in them exists and is of the right kind, and that the decoders the code looks up are all
# in the build of their feature.
#
# --with-dav1d builds libdav1d and FFmpeg's libdav1d decoder; the library then decodes AV1 with
# it (FFmpeg's own AV1 decoder is the fallback). libdav1d's assembly optimisations are built for
# arm64-v8a only by default (x86 needs NASM); FFMEDIA3_DAV1D_ASM=ON or OFF overrides that for all
# ABIs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ABIS="arm64-v8a armeabi-v7a x86 x86_64"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${NDK_HOME:-}}}"
SOURCES_DIR="${ROOT}/native/sources"
JOBS="$(nproc 2>/dev/null || echo 2)"
STAGE="all"
FEATURES="extractor audio video ass"
SUBTITLES=ON   # kept for the --no-subtitles option and the steps below
FFMPEG_EXTRA_CONFIGURE=""
DAV1D=OFF
API=21

while [[ $# -gt 0 ]]; do
  case "$1" in
    --abis) ABIS="$2"; shift 2 ;;
    --ndk) NDK="$2"; shift 2 ;;
    --sources) SOURCES_DIR="$2"; shift 2 ;;
    --jobs) JOBS="$2"; shift 2 ;;
    --stage) STAGE="$2"; shift 2 ;;
    --features) FEATURES="$2"; shift 2 ;;
    --no-subtitles) FEATURES="${FEATURES/ ass/}"; shift ;;
    --with-dav1d) DAV1D=ON; shift ;;
    --ffmpeg-extra-configure) FFMPEG_EXTRA_CONFIGURE="$2"; shift 2 ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d'; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done

for feature in $FEATURES; do
  case "$feature" in
    extractor|audio|video|ass) ;;
    *) echo "Unknown feature: $feature (extractor, audio, video or ass)" >&2; exit 2 ;;
  esac
done
has_feature() { [[ " $FEATURES " == *" $1 "* ]]; }
SUBTITLES=$(has_feature ass && echo ON || echo OFF)
# libdav1d is of use to the video feature only.
if ! has_feature video; then DAV1D=OFF; fi
DAV1D_DECODERS=""
[[ "$DAV1D" == "ON" ]] && DAV1D_DECODERS=" libdav1d"
# The FFmpeg builds needed: one per feature that links FFmpeg.
FFMPEG_PROFILES=""
for profile in extractor audio video; do has_feature "$profile" && FFMPEG_PROFILES="$FFMPEG_PROFILES $profile"; done

if [[ -z "$NDK" ]]; then
  NDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/$(ls "${ANDROID_HOME:-${ANDROID_SDK_ROOT}}/ndk" 2>/dev/null | sort -V | tail -1)"
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64"
if [[ ! -x "$TOOLCHAIN/bin/clang" ]]; then
  echo "NDK toolchain not found at $TOOLCHAIN (set ANDROID_NDK_HOME)" >&2
  exit 1
fi
FFMPEG_SRC="$SOURCES_DIR/ffmpeg"
FREETYPE_SRC="$SOURCES_DIR/freetype"
HARFBUZZ_SRC="$SOURCES_DIR/harfbuzz"
FRIBIDI_SRC="$SOURCES_DIR/fribidi"
LIBASS_SRC="$SOURCES_DIR/libass"
LIBUNIBREAK_SRC="$SOURCES_DIR/libunibreak"
DAV1D_SRC="$SOURCES_DIR/dav1d"
for src in "$FFMPEG_SRC"; do
  [[ -d "$src" ]] || { echo "Missing sources: $src (run scripts/fetch-native-sources.sh)" >&2; exit 1; }
done
if [[ "$SUBTITLES" == "ON" ]]; then
  for src in "$FREETYPE_SRC" "$HARFBUZZ_SRC" "$FRIBIDI_SRC" "$LIBASS_SRC" "$LIBUNIBREAK_SRC"; do
    [[ -d "$src" ]] || { echo "Missing sources: $src (run scripts/fetch-native-sources.sh)" >&2; exit 1; }
  done
fi
if [[ "$DAV1D" == "ON" ]]; then
  [[ -d "$DAV1D_SRC" ]] || { echo "Missing sources: $DAV1D_SRC (run scripts/fetch-native-sources.sh)" >&2; exit 1; }
fi
for tool in cmake ninja pkg-config make; do
  command -v "$tool" >/dev/null 2>&1 || { echo "Missing tool: $tool" >&2; exit 1; }
done
if [[ "$SUBTITLES" == "ON" || "$DAV1D" == "ON" ]]; then
  command -v meson >/dev/null 2>&1 || { echo "Missing tool: meson (required for subtitle support and libdav1d)" >&2; exit 1; }
fi


# ----------------------------------------------------------------------------
# FFmpeg component selection. Only LGPL-compatible built-in components are used.
# Extend these lists if you need more codecs; every entry is a libavcodec/
# libavformat component name as printed by `configure --list-decoders` etc.
#
# Each list belongs to one feature's FFmpeg build (see the table at the top):
#   extractor : FFMPEG_DEMUXERS, FFMPEG_PARSERS, FFMPEG_BITSTREAM_FILTERS, FFMPEG_SUBTITLE_DECODERS
#   audio : FFMPEG_AUDIO_DECODERS
#   video : FFMPEG_VIDEO_DECODERS (+ libdav1d with --with-dav1d)
# ----------------------------------------------------------------------------
FFMPEG_VIDEO_DECODERS="h264 hevc vp8 vp9 av1 mpeg1video mpeg2video mpeg4 msmpeg4v1 msmpeg4v2 \
msmpeg4v3 h263 h263i h263p flv theora wmv1 wmv2 wmv3 vc1 rv10 rv20 rv30 rv40 mjpeg dvvideo \
indeo3 svq1 svq3 vp3 huffyuv ffvhuff qtrle cinepak vvc png"
FFMPEG_AUDIO_DECODERS="aac aac_latm mp3float mp2float mp1float mp3 mp2 mp1 flac vorbis opus ac3 eac3 alac wmav1 wmav2 wmapro \
dca truehd mlp amrnb amrwb gsm gsm_ms speex nellymoser twinvq shorten wavpack ape tak cook sipr ra_144 \
atrac1 atrac3 qdm2 pcm_alaw pcm_mulaw pcm_s8 pcm_s8_planar pcm_s16be pcm_s16be_planar pcm_s16le \
pcm_s16le_planar pcm_s24be pcm_s24le pcm_s24le_planar pcm_s32be pcm_s32le pcm_s32le_planar \
pcm_s64be pcm_s64le pcm_u8 pcm_u16be pcm_u16le pcm_u24be pcm_u24le pcm_u32be pcm_u32le \
pcm_f32be pcm_f32le pcm_f64be pcm_f64le pcm_lxf pcm_dvd pcm_bluray \
adpcm_4xm adpcm_adx adpcm_afc adpcm_agm adpcm_aica adpcm_argo adpcm_ct adpcm_dtk adpcm_ea \
adpcm_ea_maxis_xa adpcm_ea_r1 adpcm_ea_r2 adpcm_ea_r3 adpcm_ea_xas adpcm_g722 adpcm_g726 \
adpcm_g726le adpcm_ima_alp adpcm_ima_apc adpcm_ima_dat4 adpcm_ima_dk3 adpcm_ima_dk4 \
adpcm_ima_ea_eacs adpcm_ima_ea_sead adpcm_ima_iss adpcm_ima_moflex adpcm_ima_mtf adpcm_ima_oki \
adpcm_ima_qt adpcm_ima_rad adpcm_ima_smjpeg adpcm_ima_wav adpcm_ima_ws adpcm_ms adpcm_mtaf \
adpcm_psx adpcm_sbpro_2 adpcm_sbpro_3 adpcm_sbpro_4 adpcm_swf adpcm_thp adpcm_xa adpcm_xmd \
adpcm_yamaha"
FFMPEG_PARSERS="aac ac3 aac_latm flac mpegaudio opus vorbis h264 hevc vp8 vp9 av1 mpeg4video \
mpegvideo vc1 dca mlp dvbsub dvdsub mjpeg"
# Bitmap subtitles Media3 cannot parse itself (XSUB) or only with the palette of an index file
# (VobSub): they are decoded to pictures by native/ffmedia3/extractor/subtitle_decoder.cc. They are
# part of the demux build, whose library parses them while it reads a file.
FFMPEG_SUBTITLE_DECODERS="dvdsub xsub"
FFMPEG_BITSTREAM_FILTERS="h264_mp4toannexb hevc_mp4toannexb aac_adtstoasc extract_extradata \
mpeg4_unpack_bframes vp9_superframe av1_frame_merge av1_frame_split dump_extradata null"
FFMPEG_DEMUXERS="asf rm avi flv mpegts mpegps hls ogg wav flac aac ac3 eac3 mlp mp3 mov matroska \
mxf bink caf smjpeg wtv dv rawvideo m4v aiff au amr ape tta wv mmf gsm vivo nuv yuv4mpegpipe rl2 \
ass srt webvtt xwma oma h264 hevc vc1 dts"
comma() { echo "$1" | tr ' ' ',' | sed 's/,,*/,/g; s/^,//; s/,$//'; }

build_dir="$ROOT/build/native"
log() { printf '\n[ffmedia3-native] %s\n' "$*"; }

run_stage() { [[ "$STAGE" == "all" || "$STAGE" == "$1" ]]; }

for ABI in $ABIS; do
  case "$ABI" in
    arm64-v8a)   TRIPLE="aarch64-linux-android";    ARCH="aarch64"; CPU="armv8-a";  CPU_FAMILY="aarch64" ;;
    armeabi-v7a) TRIPLE="armv7a-linux-androideabi"; ARCH="arm";     CPU="armv7-a";  CPU_FAMILY="arm" ;;
    x86_64)      TRIPLE="x86_64-linux-android";     ARCH="x86_64";  CPU="x86-64";  CPU_FAMILY="x86_64" ;;
    x86)         TRIPLE="i686-linux-android";       ARCH="x86";     CPU="i686";    CPU_FAMILY="x86" ;;
    *) echo "Unsupported ABI: $ABI" >&2; exit 2 ;;
  esac
  PREFIX="$build_dir/$ABI/prefix"
  mkdir -p "$PREFIX"
  CC="$TOOLCHAIN/bin/$TRIPLE$API-clang"
  CXX="$TOOLCHAIN/bin/$TRIPLE$API-clang++"

  if [[ "$SUBTITLES" == "ON" || "$DAV1D" == "ON" ]] && run_stage deps; then
    if [[ "$SUBTITLES" == "ON" ]]; then
      log "[$ABI] FreeType, HarfBuzz, libunibreak (CMake)"
      cmake -S "$ROOT/native/cmake/deps" -B "$build_dir/$ABI/deps" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$API" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DFFMEDIA3_DEPS_PREFIX="$PREFIX" \
        -DFFMEDIA3_FREETYPE_SOURCE="$FREETYPE_SRC" \
        -DFFMEDIA3_HARFBUZZ_SOURCE="$HARFBUZZ_SRC" \
        -DFFMEDIA3_LIBUNIBREAK_SOURCE="$LIBUNIBREAK_SRC" >/dev/null
      cmake --build "$build_dir/$ABI/deps" -j "$JOBS"
      cmake --install "$build_dir/$ABI/deps" >/dev/null
    fi

    # The Meson cross file serves FriBidi, libass and libdav1d.
    CROSS_FILE="$build_dir/$ABI/meson-cross.ini"
    mkdir -p "$build_dir/$ABI"
    cat > "$CROSS_FILE" <<EOF
[binaries]
c = ['$CC']
cpp = ['$CXX']
ar = ['$TOOLCHAIN/bin/llvm-ar']
nm = ['$TOOLCHAIN/bin/llvm-nm']
strip = ['$TOOLCHAIN/bin/llvm-strip']
pkg-config = 'pkg-config'

[host_machine]
system = 'android'
cpu_family = '$CPU_FAMILY'
cpu = '$CPU'
endian = 'little'

[built-in options]
c_args = ['-fPIC', '-O2']
cpp_args = ['-fPIC', '-O2']
EOF
    export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
    export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"

    if [[ "$SUBTITLES" == "ON" ]]; then
      log "[$ABI] FriBidi (Meson)"
      rm -rf "$build_dir/$ABI/fribidi"
      meson setup "$build_dir/$ABI/fribidi" "$FRIBIDI_SRC" --cross-file "$CROSS_FILE" \
        --prefix "$PREFIX" --buildtype release --default-library static \
        -Ddocs=false -Dbin=false -Dtests=false >/dev/null
      ninja -C "$build_dir/$ABI/fribidi" install >/dev/null

      log "[$ABI] libass (Meson)"
      rm -rf "$build_dir/$ABI/libass"
      meson setup "$build_dir/$ABI/libass" "$LIBASS_SRC" --cross-file "$CROSS_FILE" \
        --prefix "$PREFIX" --buildtype release --default-library static \
        -Dfontconfig=disabled -Ddirectwrite=disabled -Dcoretext=disabled \
        -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled \
        -Dcheckasm=disabled -Dasm=disabled -Dlibunibreak=enabled \
        -Drequire-system-font-provider=false >/dev/null
      ninja -C "$build_dir/$ABI/libass" install >/dev/null
    fi

    if [[ "$DAV1D" == "ON" ]]; then
      # A static library. --libdir lib keeps it (and its pkg-config file) where the FFmpeg step
      # looks; without the option Meson may choose lib64 or lib/x86_64-linux-gnu.
      log "[$ABI] libdav1d (Meson)"
      case "${FFMEDIA3_DAV1D_ASM:-}" in
        ON|1) DAV1D_ASM=true ;;
        OFF|0) DAV1D_ASM=false ;;
        *) DAV1D_ASM=false; [[ "$ABI" == "arm64-v8a" ]] && DAV1D_ASM=true ;;
      esac
      rm -rf "$build_dir/$ABI/dav1d"
      meson setup "$build_dir/$ABI/dav1d" "$DAV1D_SRC" --cross-file "$CROSS_FILE" \
        --prefix "$PREFIX" --libdir lib --buildtype release --default-library static \
        -Denable_asm="$DAV1D_ASM" -Denable_tools=false -Denable_tests=false -Denable_examples=false \
        -Denable_docs=false -Denable_seek_stress=false
      ninja -C "$build_dir/$ABI/dav1d" install >/dev/null
    fi
    unset PKG_CONFIG_LIBDIR PKG_CONFIG_PATH
  fi

  if run_stage ffmpeg; then
    # One FFmpeg build per feature, with that feature's components only (see the table at the
    # top). Each is installed into its own prefix, which the JNI library of the feature links.
    for profile in $FFMPEG_PROFILES; do
      COMPONENTS=()
      uses_dav1d=0
      case "$profile" in
        extractor)
          COMPONENTS+=(--enable-demuxer="$(comma "$FFMPEG_DEMUXERS")" --enable-parser="$(comma "$FFMPEG_PARSERS")"
                       --enable-bsf="$(comma "$FFMPEG_BITSTREAM_FILTERS")" --enable-decoder="$(comma "$FFMPEG_SUBTITLE_DECODERS")") ;;
        audio)
          COMPONENTS+=(--enable-decoder="$(comma "$FFMPEG_AUDIO_DECODERS")") ;;
        video)
          COMPONENTS+=(--enable-decoder="$(comma "$FFMPEG_VIDEO_DECODERS$DAV1D_DECODERS")")
          [[ "$DAV1D" == "ON" ]] && uses_dav1d=1 ;;
      esac
      log "[$ABI] FFmpeg ($profile)"
      build="$build_dir/$ABI/ffmpeg-$profile"
      rm -rf "$build"
      mkdir -p "$build"
      unset PKG_CONFIG_LIBDIR PKG_CONFIG_PATH
      DAV1D_CONFIGURE=()
      PKG_CONFIG_TOOL=false
      if [[ "$uses_dav1d" == 1 ]]; then
        # FFmpeg finds libdav1d through pkg-config only (dav1d >= 1.0.0), so it is enabled here and
        # pointed at the prefix the dav1d step installed into.
        DAV1D_CONFIGURE=(--enable-libdav1d --pkg-config-flags=--static)
        # configure needs a real pkg-config to locate libdav1d
        PKG_CONFIG_TOOL=pkg-config
        export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
        export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
      fi
      # shellcheck disable=SC2086
      (cd "$build" && "$FFMPEG_SRC/configure" \
        --prefix="$PREFIX/ffmpeg-$profile" \
        --enable-cross-compile --target-os=android --arch="$ARCH" --cpu="$CPU" \
        --cc="$CC" --cxx="$CXX" --nm="$TOOLCHAIN/bin/llvm-nm" --ar="$TOOLCHAIN/bin/llvm-ar" \
        --ranlib="$TOOLCHAIN/bin/llvm-ranlib" --strip="$TOOLCHAIN/bin/llvm-strip" \
        --pkg-config="$PKG_CONFIG_TOOL" ${DAV1D_CONFIGURE[@]+"${DAV1D_CONFIGURE[@]}"} "${COMPONENTS[@]}" \
        --enable-pic --enable-small \
        --disable-programs --disable-doc --disable-htmlpages --disable-manpages \
        --disable-podpages --disable-txtpages --disable-debug \
        --disable-avdevice --disable-avfilter --disable-network \
        --disable-autodetect --disable-iconv --disable-x86asm --disable-inline-asm \
        --disable-everything \
        --enable-protocol=file \
        --extra-cflags="-Os -fPIC -ffunction-sections -fdata-sections" \
        --extra-ldflags="-Wl,--gc-sections" $FFMPEG_EXTRA_CONFIGURE) > "$build/configure.log" \
        || { cat "$build/configure.log"; tail -n 50 "$build/ffbuild/config.log"; exit 1; }
      unset PKG_CONFIG_LIBDIR PKG_CONFIG_PATH
      if [[ "$uses_dav1d" == 1 ]] && ! grep -q "CONFIG_LIBDAV1D_DECODER=yes" "$build/ffbuild/config.mak"; then
        echo "[$ABI] FFmpeg ($profile) did not pick up libdav1d (see $build/configure.log)" >&2
        exit 1
      fi
      make -C "$build" -j "$JOBS" > "$build/make.log"
      make -C "$build" install >> "$build/make.log"
    done
  fi

  if run_stage library; then
    log "[$ABI] libffmedia3_*.so ($FEATURES)"
    cmake -S "$ROOT/native/ffmedia3" -B "$build_dir/$ABI/ffmedia3" -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$API" \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$build_dir/$ABI/out" \
      -DFFMEDIA3_DEPS_PREFIX="$PREFIX" \
      -DFFMEDIA3_ENABLE_EXTRACTOR="$(has_feature extractor && echo ON || echo OFF)" \
      -DFFMEDIA3_ENABLE_AUDIO="$(has_feature audio && echo ON || echo OFF)" \
      -DFFMEDIA3_ENABLE_VIDEO="$(has_feature video && echo ON || echo OFF)" \
      -DFFMEDIA3_ENABLE_SUBTITLES="$SUBTITLES" \
      -DFFMEDIA3_ENABLE_DAV1D="$DAV1D" \
      -DFFMEDIA3_LIBASS_SOURCE="$LIBASS_SRC/libass" >/dev/null
    cmake --build "$build_dir/$ABI/ffmedia3" -j "$JOBS"
    cmake --install "$build_dir/$ABI/ffmedia3" >/dev/null
    # Ship stripped libraries; Android's Gradle plugin would otherwise strip at packaging time,
    # but keeping jniLibs small makes the source checkout usable as-is. Each library goes to the
    # Gradle module that declares its JNI class.
    for library in extractor audio video ass; do
      has_feature "$library" || continue
      module="ffmedia3-$library"
      built="$build_dir/$ABI/out/libffmedia3_$library.so"
      mkdir -p "$ROOT/$module/src/main/jniLibs/$ABI"
      "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded -o "$ROOT/$module/src/main/jniLibs/$ABI/libffmedia3_$library.so" "$built"
      printf '     %s: %s bytes\n' "libffmedia3_$library.so" "$(wc -c < "$ROOT/$module/src/main/jniLibs/$ABI/libffmedia3_$library.so")"
    done
  fi
done

log "Done."
