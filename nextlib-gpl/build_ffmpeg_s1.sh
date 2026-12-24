#!/usr/bin/env bash
# Rebuild the NextLib 0.8.4-fsmedia-s1 native libraries from the bundled
# upstream sources (NextLib v0.8.4, FFmpeg 6.0, libvpx 1.13.0).
#
# This script was reconstructed from the configure flags embedded in the
# shipped libavcodec.so binaries and from NextLib's upstream ffmpeg/setup.sh.
# Only arm64-v8a and x86_64 are built. FFmpeg is configured without
# avformat/demuxers/network and with only the AC3/MLP parsers and the
# 21 decoders used by the app.
#
# Requirements: Linux x86_64 host, JDK 17, Android SDK, NDK 28.2.13676358
# (set ANDROID_NDK_HOME), CMake 3.22.1, yasm (included in the NDK toolchain),
# make, curl (only if re-downloading sources).
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
SRC_DIR="$HERE/source"
BUILD_DIR="${BUILD_DIR:-$HERE/build-s1}"
ANDROID_NDK_HOME="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to NDK 28.2.13676358}"
ANDROID_ABIS="arm64-v8a x86_64"
ANDROID_API=21
HOST_TAG=linux-x86_64
TOOLCHAIN_PREFIX="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST_TAG"
# FFmpeg x86_64 needs yasm on PATH (shipped in the NDK toolchain).
export PATH="$TOOLCHAIN_PREFIX/bin:$PATH"
JOBS=${JOBS:-$(nproc 2>/dev/null || echo 4)}
PKG_CONFIG=/usr/bin/pkg-config

ENABLED_DECODERS="vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd h264 hevc mpeg2video mpegvideo libvpx_vp8 libvpx_vp9"

FFMPEG_VERSION=6.0
VPX_VERSION=1.13.0
NEXTLIB_VERSION=0.8.4

mkdir -p "$BUILD_DIR"
tar -xzf "$SRC_DIR/nextlib-v$NEXTLIB_VERSION.tar.gz" -C "$BUILD_DIR"
tar -xzf "$SRC_DIR/ffmpeg-$FFMPEG_VERSION.tar.gz" -C "$BUILD_DIR"
tar -xzf "$SRC_DIR/libvpx-$VPX_VERSION.tar.gz" -C "$BUILD_DIR"

FFMPEG_DIR="$BUILD_DIR/ffmpeg-$FFMPEG_VERSION"
VPX_DIR="$BUILD_DIR/libvpx-$VPX_VERSION"
OUTPUT_DIR="$BUILD_DIR/nextlib-$NEXTLIB_VERSION/ffmpeg/output"

build_libvpx() {
  pushd "$VPX_DIR" >/dev/null

  local VPX_AS="${TOOLCHAIN_PREFIX}/bin/llvm-as"
  for ABI in $ANDROID_ABIS; do
    local EXTRA_BUILD_FLAGS TOOLCHAIN
    case $ABI in
    arm64-v8a)
      EXTRA_BUILD_FLAGS="--force-target=armv8-android-gcc"
      TOOLCHAIN=aarch64-linux-android${ANDROID_API}-
      ;;
    x86_64)
      EXTRA_BUILD_FLAGS="--force-target=x86_64-android-gcc --disable-sse2 --disable-sse3 --disable-ssse3 --disable-sse4_1 --disable-avx --disable-avx2 --enable-pic --disable-neon --disable-neon-asm"
      VPX_AS="${TOOLCHAIN_PREFIX}/bin/yasm"
      TOOLCHAIN=x86_64-linux-android${ANDROID_API}-
      ;;
    esac

    CC="${TOOLCHAIN_PREFIX}/bin/${TOOLCHAIN}clang" \
      CXX="${TOOLCHAIN_PREFIX}/bin/${TOOLCHAIN}clang++" \
      LD="${TOOLCHAIN_PREFIX}/bin/${TOOLCHAIN}clang" \
      AR="${TOOLCHAIN_PREFIX}/bin/llvm-ar" \
      AS="$VPX_AS" \
      STRIP="${TOOLCHAIN_PREFIX}/bin/llvm-strip" \
      NM="${TOOLCHAIN_PREFIX}/bin/llvm-nm" \
      ./configure \
      --prefix="$BUILD_DIR/external/$ABI" \
      --libc="${TOOLCHAIN_PREFIX}/sysroot" \
      --enable-vp8 \
      --enable-vp9 \
      --enable-static \
      --disable-shared \
      --disable-examples \
      --disable-docs \
      --enable-realtime-only \
      --enable-install-libs \
      --enable-multithread \
      --disable-webm-io \
      --disable-libyuv \
      --enable-better-hw-compatibility \
      --disable-runtime-cpu-detect \
      $EXTRA_BUILD_FLAGS

    make clean
    make -j"$JOBS"
    make install
  done
  popd >/dev/null
}

build_ffmpeg() {
  pushd "$FFMPEG_DIR" >/dev/null

  local COMMON_OPTIONS=""
  for decoder in $ENABLED_DECODERS; do
    COMMON_OPTIONS="$COMMON_OPTIONS --enable-decoder=$decoder"
  done

  for ABI in $ANDROID_ABIS; do
    local TOOLCHAIN CPU ARCH
    case $ABI in
    arm64-v8a)
      TOOLCHAIN=aarch64-linux-android${ANDROID_API}-
      CPU=armv8-a
      ARCH=aarch64
      ;;
    x86_64)
      TOOLCHAIN=x86_64-linux-android${ANDROID_API}-
      CPU=x86_64
      ARCH=x86_64
      ;;
    esac

    # libvpx was installed as a static library with a pkg-config file.
    export PKG_CONFIG_PATH="$BUILD_DIR/external/$ABI/lib/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}"

    ./configure \
      --prefix="$BUILD_DIR/$ABI" \
      --enable-cross-compile \
      --arch="$ARCH" \
      --cpu="$CPU" \
      --cross-prefix="${TOOLCHAIN_PREFIX}/bin/$TOOLCHAIN" \
      --nm="${TOOLCHAIN_PREFIX}/bin/llvm-nm" \
      --ar="${TOOLCHAIN_PREFIX}/bin/llvm-ar" \
      --ranlib="${TOOLCHAIN_PREFIX}/bin/llvm-ranlib" \
      --strip="${TOOLCHAIN_PREFIX}/bin/llvm-strip" \
      --extra-cflags="-O3 -fPIC -I$BUILD_DIR/external/$ABI/include" \
      --extra-ldflags="-L$BUILD_DIR/external/$ABI/lib" \
      --pkg-config="$PKG_CONFIG" \
      --target-os=android \
      --enable-shared \
      --disable-static \
      --disable-doc \
      --disable-programs \
      --disable-everything \
      --disable-vulkan \
      --disable-avdevice \
      --disable-avformat \
      --disable-postproc \
      --disable-avfilter \
      --disable-symver \
      --enable-swresample \
      --enable-libvpx \
      --enable-version3 \
      --extra-ldexeflags=-pie \
      --disable-debug \
      --disable-parsers \
      --disable-bsfs \
      --enable-parser=ac3 \
      --enable-parser=mlp \
      $COMMON_OPTIONS

    make clean
    make -j"$JOBS"
    make install

    mkdir -p "$OUTPUT_DIR/lib/$ABI" "$OUTPUT_DIR/include/$ABI"
    cp "$BUILD_DIR/$ABI"/lib/*.so "$OUTPUT_DIR/lib/$ABI/"
    cp -r "$BUILD_DIR/$ABI"/include/* "$OUTPUT_DIR/include/$ABI/"
  done
  popd >/dev/null
}

build_libvpx
build_ffmpeg

echo "Done. Native libraries are in: $OUTPUT_DIR"
echo "To build the AAR, set media3ext/build.gradle.kts abiFilters to"
echo "listOf(\"arm64-v8a\", \"x86_64\") and ndkVersion to the installed NDK,"
echo "then run: ./gradlew :media3ext:assembleRelease"
