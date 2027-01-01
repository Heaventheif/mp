#!/usr/bin/env bash
# Builds the verified Lean 4 parsers and the minimal Lean runtime for Android.
#
# Output per ABI: native/ffmpeg/output/<abi>/lib/libnextffmpeg_verified.a
# The archive is linked into libnextffmpeg.so by core/src/main/cpp/pack.cmake.
#
# Requirements:
#   ANDROID_HOME (or local.properties sdk.dir) with the NDK for gradle/libs.versions.toml
#   LEAN_HOME    Lean 4.37.1 toolchain (bin/lake, bin/lean, include/lean)
#   LEAN_SRC     Lean 4.37.1 source tree (src/runtime/*.cpp, src/include headers)
#   ABIS         default: "arm64-v8a x86_64"
#
# The runtime is compiled without mimalloc (LEAN_MIMALLOC undefined) so it uses
# the Android C library allocator and needs no extra native dependency.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
LEAN_HOME=${LEAN_HOME:-/tmp/toolchain/lean}
LEAN_SRC=${LEAN_SRC:-/tmp/toolchain/lean-src}
ABIS=${ABIS:-"arm64-v8a x86_64"}
ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$ANDROID_HOME" && -f "$ROOT/local.properties" ]]; then
    ANDROID_HOME=$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)
fi
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK directory}"
ANDROID_NDK_VERSION=${ANDROID_NDK_VERSION:-$(sed -n 's/^ndk = "\(.*\)"/\1/p' "$ROOT/gradle/libs.versions.toml")}
NDK="$ANDROID_HOME/ndk/$ANDROID_NDK_VERSION/toolchains/llvm/prebuilt/linux-x86_64/bin"
ANDROID_API=${ANDROID_API:-23}

[[ -x "$NDK/clang" ]] || { echo "NDK $ANDROID_NDK_VERSION not found under $ANDROID_HOME/ndk" >&2; exit 1; }
[[ -x "$LEAN_HOME/bin/lake" ]] || { echo "Lean toolchain not found at $LEAN_HOME" >&2; exit 1; }
[[ -f "$LEAN_SRC/src/runtime/alloc.cpp" ]] || { echo "Lean source tree not found at $LEAN_SRC" >&2; exit 1; }

LEAN_PROJECT="$HERE/lean"
WORK="$HERE/build/android-verified"

# shellcheck source=minimal_runtime.sh
source "$HERE/minimal_runtime.sh"

echo "== Building Lean proofs and generating C"
(cd "$LEAN_PROJECT" && PATH="$LEAN_HOME/bin:$PATH" lake build NextFfmpegVerified.Export)

IR="$LEAN_PROJECT/.lake/build/ir/NextFfmpegVerified"
check_generated_parsers "$IR"

# Disable mimalloc in the runtime and in generated code.
write_minimal_runtime_config "$WORK" "$LEAN_HOME"

INCLUDES=(
    -I"$WORK/include"
    -I"$LEAN_HOME/include"
    -I"$LEAN_SRC/src"
    -I"$LEAN_SRC/src/runtime"
)

for ABI in $ABIS; do
    case "$ABI" in
        arm64-v8a) TRIPLE=aarch64-linux-android ;;
        x86_64)    TRIPLE=x86_64-linux-android ;;
        *) echo "Unsupported ABI: $ABI (verified archive is built for arm64-v8a and x86_64)" >&2; exit 1 ;;
    esac
    CC="$NDK/${TRIPLE}${ANDROID_API}-clang"
    CXX="$NDK/${TRIPLE}${ANDROID_API}-clang++"
    OBJ="$WORK/$ABI"
    rm -rf "$OBJ"
    mkdir -p "$OBJ"

    echo "== Compiling verified parser C for $ABI"
    for module in BitReader H264 AAC Export; do
        "$CC" -O2 -fPIC -ffunction-sections -fdata-sections "${INCLUDES[@]}" \
            -I"$LEAN_PROJECT/.lake/build/ir" \
            -c "$IR/$module.c" -o "$OBJ/lean_$module.o"
    done

    echo "== Compiling minimal Lean runtime for $ABI"
    for source in "${MINIMAL_RUNTIME_SOURCES[@]}"; do
        "$CXX" -O2 -fPIC -ffunction-sections -fdata-sections -std=c++20 -DNDEBUG \
            "${INCLUDES[@]}" -c "$LEAN_SRC/src/runtime/$source" -o "$OBJ/rt_${source%.cpp}.o"
    done

    echo "== Compiling C bridge for $ABI"
    for source in nextffmpeg_verified.cpp lean_runtime_init.cpp; do
        "$CXX" -O2 -fPIC -ffunction-sections -fdata-sections -std=c++17 \
            "${INCLUDES[@]}" -c "$HERE/bridge/$source" -o "$OBJ/bridge_${source%.cpp}.o"
    done

    OUT_DIR="$ROOT/native/ffmpeg/output/$ABI/lib"
    mkdir -p "$OUT_DIR"
    "$NDK/llvm-ar" rcs "$OUT_DIR/libnextffmpeg_verified.a" "$OBJ"/*.o
    echo "== Wrote $OUT_DIR/libnextffmpeg_verified.a"
done

echo "Verified archive build finished."
