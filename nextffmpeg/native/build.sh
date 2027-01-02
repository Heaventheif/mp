#!/usr/bin/env bash
# Builds the native libraries for one FFmpeg profile (pack) and Android ABIs.
#
# Usage:
#   ./native/build.sh --profile=hevc --abis="arm64-v8a"
#   ./native/build.sh --profile=all
#   ./native/build.sh --profile=hevc --print-config
#
# Profiles live in native/profiles/<profile>.conf. Each profile builds its
# own FFmpeg configuration, and uses dav1d and libass only when the config
# asks for them. Output goes to native/ffmpeg/output/<profile>/<abi>/:
#   libavcodec.so libavformat.so libavutil.so libswresample.so libswscale.so
#   libass.so            (only when WITH_ASS=1)
#   include/             (headers for native debugging)
#
# Requirements: bash, make, curl, tar, pkg-config, python3, meson, ninja and
# an Android SDK with the NDK for the version in gradle/libs.versions.toml.
# Set ANDROID_HOME (or local.properties). --print-config needs none of them.
#
# Environment:
#   ABIS="arm64-v8a armeabi-v7a x86_64"  Android ABIs to build (default: all three)
#   ANDROID_API=23                       Minimum Android API level (default: 23)
#   JOBS=4                               Parallel build jobs (default: nproc)
set -euo pipefail

NATIVE_DIR=$(cd "$(dirname "$0")" && pwd)
ROOT_DIR=$(cd "$NATIVE_DIR/.." && pwd)
PROFILES_DIR="$NATIVE_DIR/profiles"
SOURCES_DIR="$NATIVE_DIR/ffmpeg/sources"

FFMPEG_VERSION=9.0.1
DAV1D_VERSION=1.5.1
LIBASS_VERSION=0.17.5
FREETYPE_VERSION=2.14.1
FRIBIDI_VERSION=1.0.16
HARFBUZZ_VERSION=14.4.0

usage() {
    cat <<'EOF'
Usage: native/build.sh [--profile=<name>|all] [--abis="<abi> ..."] [--print-config]

  --profile=<name>  Profile from native/profiles/<name>.conf (default: full)
  --profile=all     Build lite, hevc, av1, full and ass one after another
  --abis="..."      Android ABIs, space separated (default: all three)
  --print-config    Print the resolved profile and FFmpeg flags, then exit
EOF
}

PROFILE=full
ABIS_ARG=
PRINT_CONFIG=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --profile=*) PROFILE="${1#*=}" ;;
        --profile)
            shift
            PROFILE="${1:-}"
            ;;
        --abis=*) ABIS_ARG="${1#*=}" ;;
        --abis)
            shift
            ABIS_ARG="${1:-}"
            ;;
        --print-config) PRINT_CONFIG=1 ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Unknown argument: $1" >&2
            usage >&2
            exit 1
            ;;
    esac
    shift
done

[[ -n "$PROFILE" ]] || { echo "Missing value for --profile" >&2; exit 1; }

if [[ "$PROFILE" == "all" ]]; then
    for profile in lite hevc av1 full ass; do
        args=(--profile="$profile")
        [[ -n "$ABIS_ARG" ]] && args+=(--abis="$ABIS_ARG")
        [[ "$PRINT_CONFIG" == 1 ]] && args+=(--print-config)
        "$0" "${args[@]}"
    done
    exit 0
fi

CONFIG="$PROFILES_DIR/$PROFILE.conf"
if [[ ! -f "$CONFIG" ]]; then
    known=$(find "$PROFILES_DIR" -maxdepth 1 -name '*.conf' -exec basename {} .conf \; | sort | tr '\n' ' ')
    echo "Unknown profile '$PROFILE'. Available profiles: $known" >&2
    exit 1
fi

# Defaults, then the profile overrides them.
FFMPEG_BUILD=0
WITH_DAV1D=0
WITH_ASS=0
FFMPEG_DECODERS=""
FFMPEG_PARSERS=""
FFMPEG_DEMUXERS=""
# shellcheck source=/dev/null
source "$CONFIG"

ABIS=${ABIS_ARG:-${ABIS:-"arm64-v8a armeabi-v7a x86_64"}}
ANDROID_API=${ANDROID_API:-23}
JOBS=${JOBS:-$(nproc 2>/dev/null || echo 4)}

# Writes the FFmpeg configure flags for this profile into FFMPEG_OPTIONS.
ffmpeg_options() {
    FFMPEG_OPTIONS=()
    local d p
    for d in $FFMPEG_DECODERS; do FFMPEG_OPTIONS+=("--enable-decoder=$d"); done
    for p in $FFMPEG_PARSERS; do FFMPEG_OPTIONS+=("--enable-parser=$p"); done
    for d in $FFMPEG_DEMUXERS; do FFMPEG_OPTIONS+=("--enable-demuxer=$d"); done
}

ffmpeg_options

if [[ "$PRINT_CONFIG" == 1 ]]; then
    echo "profile: $PROFILE"
    echo "abis: $ABIS"
    echo "ffmpeg: $FFMPEG_BUILD"
    echo "dav1d: $WITH_DAV1D"
    echo "ass: $WITH_ASS"
    echo "decoders: $FFMPEG_DECODERS"
    echo "parsers: $FFMPEG_PARSERS"
    echo "demuxers: $FFMPEG_DEMUXERS"
    echo "ffmpeg_options: ${FFMPEG_OPTIONS[*]}"
    exit 0
fi

BUILD_DIR="$NATIVE_DIR/ffmpeg/build/$PROFILE"
OUTPUT_DIR="$NATIVE_DIR/ffmpeg/output/$PROFILE"

ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$ANDROID_HOME" && -f "$ROOT_DIR/local.properties" ]]; then
    ANDROID_HOME=$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" | tail -1)
fi
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK directory}"
ANDROID_NDK_VERSION=${ANDROID_NDK_VERSION:-$(sed -n 's/^ndk = "\(.*\)"/\1/p' "$ROOT_DIR/gradle/libs.versions.toml")}
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$ANDROID_NDK_VERSION"

case "$(uname -s)" in
    Linux) HOST_PLATFORM=linux-x86_64 ;;
    Darwin) HOST_PLATFORM=darwin-x86_64 ;;
    *) echo "Build on Linux or macOS." >&2; exit 1 ;;
esac
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST_PLATFORM"

for tool in curl tar make pkg-config python3; do
    command -v "$tool" >/dev/null || {
        echo "Missing build tool '$tool'." >&2
        exit 1
    }
done
if [[ "$FFMPEG_BUILD" == 1 || "$WITH_DAV1D" == 1 || "$WITH_ASS" == 1 ]]; then
    for tool in meson ninja; do
        command -v "$tool" >/dev/null || {
            echo "Missing build tool '$tool'." >&2
            echo "Install meson and ninja with: python3 -m pip install --user meson ninja" >&2
            exit 1
        }
    done
fi
[[ -x "$TOOLCHAIN/bin/clang" ]] || {
    echo "Android NDK $ANDROID_NDK_VERSION was not found in $ANDROID_HOME/ndk." >&2
    exit 1
}

export PKG_CONFIG_PATH=
unset PKG_CONFIG_PATH || true

fetch() {
    local url=$1 dest=$2
    [[ -d "$dest" ]] && return 0
    mkdir -p "$(dirname "$dest")"
    local staging
    staging=$(mktemp -d "$SOURCES_DIR/.download.XXXXXX")
    echo "Downloading $(basename "$url")"
    curl -fL --retry 3 --connect-timeout 20 "$url" -o "$staging/archive" || {
        rm -rf "$staging"
        echo "Download failed: $url" >&2
        return 1
    }
    tar -xf "$staging/archive" -C "$staging"
    rm -f "$staging/archive"
    local extracted
    extracted=$(find "$staging" -mindepth 1 -maxdepth 1 -type d | head -1)
    [[ -n "$extracted" ]] || { rm -rf "$staging"; echo "Archive had no top-level directory: $url" >&2; return 1; }
    mv "$extracted" "$dest"
    rm -rf "$staging"
}

set_abi_vars() {
    case "$ABI" in
        arm64-v8a)   NATIVE_CPU=aarch64; FFMPEG_ARCH=aarch64; FFMPEG_CPU=armv8-a; TRIPLE=aarch64-linux-android ;;
        armeabi-v7a) NATIVE_CPU=arm;     FFMPEG_ARCH=arm;     FFMPEG_CPU=armv7-a; TRIPLE=armv7a-linux-androideabi ;;
        x86_64)      NATIVE_CPU=x86_64;  FFMPEG_ARCH=x86_64;  FFMPEG_CPU=x86-64;  TRIPLE=x86_64-linux-android ;;
        *) echo "Unsupported ABI: $ABI" >&2; exit 1 ;;
    esac
    CC="$TOOLCHAIN/bin/${TRIPLE}${ANDROID_API}-clang"
    CXX="$TOOLCHAIN/bin/${TRIPLE}${ANDROID_API}-clang++"
    AR="$TOOLCHAIN/bin/llvm-ar"
    RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
    NM="$TOOLCHAIN/bin/llvm-nm"
    STRIP="$TOOLCHAIN/bin/llvm-strip"
    PREFIX="$BUILD_DIR/external/$ABI"
}

write_meson_cross_file() {
    local cross=$1
    cat > "$cross" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
pkg-config = '$(command -v pkg-config)'

[properties]
needs_exe_wrapper = true
pkg_config_libdir = '$PREFIX/lib/pkgconfig'

[host_machine]
system = 'android'
cpu_family = '$NATIVE_CPU'
cpu = '$NATIVE_CPU'
endian = 'little'
EOF
}

# Builds a Meson dependency as a static PIC library. The build installs into
# the per-profile, per-ABI prefix so pkg-config only sees target libraries.
build_meson() {
    local name=$1 source=$2 library=$3
    shift 3
    for ABI in $ABIS; do
        set_abi_vars
        local build="$BUILD_DIR/$name/$ABI"
        local cross="$BUILD_DIR/$name/$ABI.meson"
        mkdir -p "$BUILD_DIR/$name" "$PREFIX/lib/pkgconfig"
        if [[ -f "$build/.installed" ]]; then continue; fi
        write_meson_cross_file "$cross"
        echo "== Building $name for $ABI ($PROFILE)"
        rm -rf "$build"
        PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" \
            meson setup "$build" "$source" --cross-file="$cross" --prefix="$PREFIX" \
            --libdir=lib --buildtype=release --default-library="$library" \
            --wrap-mode=nodownload -Db_staticpic=true -Dprefer_static=true \
            -Dc_link_args=-Wl,-z,max-page-size=16384 \
            -Dauto_features=disabled "$@" >/dev/null
        ninja -C "$build" -j"$JOBS" >/dev/null
        ninja -C "$build" install >/dev/null
        touch "$build/.installed"
    done
}

# Builds dav1d as a static library linked into libavcodec.so. It is the fast
# AV1 decoder on ARM64; x86_64 builds without asm because nasm is optional.
build_dav1d() {
    local source="$SOURCES_DIR/dav1d-$DAV1D_VERSION"
    for ABI in $ABIS; do
        set_abi_vars
        local build="$BUILD_DIR/dav1d/$ABI"
        local cross="$BUILD_DIR/dav1d/$ABI.meson"
        mkdir -p "$BUILD_DIR/dav1d" "$PREFIX/lib/pkgconfig"
        if [[ -f "$build/.installed" ]]; then continue; fi
        write_meson_cross_file "$cross"
        local asm=true
        if [[ "$ABI" == "x86_64" ]] && ! command -v nasm >/dev/null; then asm=false; fi
        echo "== Building dav1d for $ABI ($PROFILE)"
        rm -rf "$build"
        PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" \
            meson setup "$build" "$source" --cross-file="$cross" --prefix="$PREFIX" \
            --libdir=lib --buildtype=release --default-library=static \
            --wrap-mode=nodownload -Db_staticpic=true -Dprefer_static=true \
            -Dc_link_args=-Wl,-z,max-page-size=16384 \
            -Denable_asm="$asm" -Denable_tests=false -Denable_tools=false \
            -Denable_examples=false -Denable_docs=false >/dev/null
        ninja -C "$build" -j"$JOBS" >/dev/null
        ninja -C "$build" install >/dev/null
        touch "$build/.installed"
    done
}

build_ffmpeg() {
    local options=("${FFMPEG_OPTIONS[@]}")
    if [[ "$WITH_DAV1D" == 1 ]]; then
        options+=("--enable-libdav1d")
    fi

    for ABI in $ABIS; do
        set_abi_vars
        local build="$BUILD_DIR/ffmpeg/$ABI"
        local install="$BUILD_DIR/ffmpeg-install/$ABI"
        if [[ -f "$build/.installed" ]]; then continue; fi
        mkdir -p "$build"
        echo "== Configuring FFmpeg $FFMPEG_VERSION for $ABI ($PROFILE)"
        pushd "$build" >/dev/null
        local arch_flags=()
        if [[ "$ABI" == "x86_64" ]]; then
            arch_flags+=("--disable-x86asm")
        fi
        PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" \
        "$SOURCES_DIR/ffmpeg-$FFMPEG_VERSION/configure" \
            --prefix="$install" \
            --enable-cross-compile \
            --arch="$FFMPEG_ARCH" \
            --cpu="$FFMPEG_CPU" \
            --target-os=android \
            --cc="$CC" --cxx="$CXX" --ar="$AR" --ranlib="$RANLIB" --nm="$NM" --strip="$STRIP" \
            --pkg-config="$(command -v pkg-config)" --pkg-config-flags=--static \
            --enable-shared --disable-static --disable-doc --disable-programs --disable-debug \
            --disable-everything --disable-autodetect --disable-network \
            --disable-avdevice --disable-avfilter --disable-symver \
            --enable-avformat --enable-avcodec --enable-swresample --enable-swscale \
            --enable-protocol=file,pipe \
            --extra-cflags="-O3 -fPIC" \
            --extra-ldflags="-Wl,-z,max-page-size=16384" \
            --extra-ldexeflags=-pie \
            "${arch_flags[@]}" "${options[@]}" > configure.log
        echo "== Building FFmpeg for $ABI ($PROFILE)"
        make -j"$JOBS" >/dev/null
        make install >/dev/null
        touch "$build/.installed"
        popd >/dev/null
    done
}

mkdir -p "$SOURCES_DIR" "$BUILD_DIR" "$OUTPUT_DIR"

if [[ "$FFMPEG_BUILD" == 1 ]]; then
    fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" "$SOURCES_DIR/ffmpeg-$FFMPEG_VERSION"
    # Every decoder, parser and demuxer must exist, need no external library
    # the build does not provide, and follow the Media3/Android coverage
    # decisions in native/media3_coverage.conf (FFmpeg fills gaps only).
    python3 "$NATIVE_DIR/check_media3_overlap.py" --ffmpeg-src "$SOURCES_DIR/ffmpeg-$FFMPEG_VERSION" --root "$ROOT_DIR"
fi
if [[ "$WITH_DAV1D" == 1 ]]; then
    fetch "https://code.videolan.org/videolan/dav1d/-/archive/$DAV1D_VERSION/dav1d-$DAV1D_VERSION.tar.bz2" "$SOURCES_DIR/dav1d-$DAV1D_VERSION"
fi
if [[ "$WITH_ASS" == 1 ]]; then
    fetch "https://github.com/libass/libass/releases/download/$LIBASS_VERSION/libass-$LIBASS_VERSION.tar.xz" "$SOURCES_DIR/libass-$LIBASS_VERSION"
    fetch "https://github.com/freetype/freetype/releases/download/VER-$FREETYPE_VERSION/freetype-$FREETYPE_VERSION.tar.xz" "$SOURCES_DIR/freetype-$FREETYPE_VERSION" || \
        fetch "https://download.savannah.gnu.org/releases/freetype/freetype-$FREETYPE_VERSION.tar.xz" "$SOURCES_DIR/freetype-$FREETYPE_VERSION"
    fetch "https://github.com/fribidi/fribidi/releases/download/v$FRIBIDI_VERSION/fribidi-$FRIBIDI_VERSION.tar.xz" "$SOURCES_DIR/fribidi-$FRIBIDI_VERSION"
    fetch "https://github.com/harfbuzz/harfbuzz/releases/download/$HARFBUZZ_VERSION/harfbuzz-$HARFBUZZ_VERSION.tar.xz" "$SOURCES_DIR/harfbuzz-$HARFBUZZ_VERSION"
fi

if [[ "$WITH_ASS" == 1 ]]; then
    build_meson freetype "$SOURCES_DIR/freetype-$FREETYPE_VERSION" static \
        -Dharfbuzz=disabled -Dzlib=disabled -Dpng=disabled -Dbrotli=disabled -Dbzip2=disabled
    build_meson fribidi "$SOURCES_DIR/fribidi-$FRIBIDI_VERSION" static \
        -Ddocs=false -Dbin=false -Dtests=false
    build_meson harfbuzz "$SOURCES_DIR/harfbuzz-$HARFBUZZ_VERSION" static \
        -Dtests=disabled -Dutilities=disabled -Dsubset=disabled -Draster=disabled \
        -Dvector=disabled -Dgpu=disabled -Dglib=disabled -Dgobject=disabled -Dcairo=disabled \
        -Dicu=disabled -Dgraphite2=disabled -Dcoretext=disabled -Ddirectwrite=disabled
    build_meson libass "$SOURCES_DIR/libass-$LIBASS_VERSION" shared \
        -Dtest=disabled -Dprofile=disabled -Dfontconfig=disabled -Dlibunibreak=disabled \
        -Drequire-system-font-provider=false
fi

if [[ "$WITH_DAV1D" == 1 ]]; then
    build_dav1d
fi
if [[ "$FFMPEG_BUILD" == 1 ]]; then
    build_ffmpeg
fi

for ABI in $ABIS; do
    set_abi_vars
    mkdir -p "$OUTPUT_DIR/$ABI/include"
    if [[ "$FFMPEG_BUILD" == 1 ]]; then
        for lib in libavcodec libavformat libavutil libswresample libswscale; do
            cp "$BUILD_DIR/ffmpeg-install/$ABI/lib/$lib.so" "$OUTPUT_DIR/$ABI/"
        done
        cp -R "$BUILD_DIR/ffmpeg-install/$ABI/include/." "$OUTPUT_DIR/$ABI/include/"
    fi
    if [[ "$WITH_ASS" == 1 ]]; then
        cp "$BUILD_DIR/external/$ABI/lib/libass.so" "$OUTPUT_DIR/$ABI/"
        cp -R "$BUILD_DIR/external/$ABI/include/ass" "$OUTPUT_DIR/$ABI/include/"
    fi
done

echo "Native libraries for profile '$PROFILE' are ready in $OUTPUT_DIR"
