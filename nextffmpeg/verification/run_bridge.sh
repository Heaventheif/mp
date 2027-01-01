#!/usr/bin/env bash
# Host test for the C bridge and the minimal Lean runtime that Android links.
#
# It compiles the same generated parser C, runtime sources and bridge files as
# build_android_verified.sh, adds verification/c/verified_bridge_test.c, and
# runs the result. Use it after changing the bridge or the Lean parsers; it
# needs no Android NDK.
#
# Requirements:
#   LEAN_HOME  Lean 4.37.1 toolchain (include/lean)
#   LEAN_SRC   Lean 4.37.1 source tree (src/runtime/*.cpp)
#   The generated C from verification/run_lean.sh (or lake build)
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
LEAN_HOME=${LEAN_HOME:-/tmp/toolchain/lean}
LEAN_SRC=${LEAN_SRC:-/tmp/toolchain/lean-src}
BUILD="$HERE/build/host-bridge"
IR="$HERE/lean/.lake/build/ir/NextFfmpegVerified"

# shellcheck source=minimal_runtime.sh
source "$HERE/minimal_runtime.sh"

[[ -f "$IR/Export.c" ]] || { echo "Generated C not found. Run verification/run_lean.sh first." >&2; exit 1; }
[[ -f "$LEAN_SRC/src/runtime/alloc.cpp" ]] || { echo "Lean source tree not found at $LEAN_SRC" >&2; exit 1; }
command -v gcc >/dev/null || { echo "gcc is required" >&2; exit 1; }
command -v g++ >/dev/null || { echo "g++ is required" >&2; exit 1; }

check_generated_parsers "$IR"

rm -rf "$BUILD"
mkdir -p "$BUILD"
write_minimal_runtime_config "$BUILD" "$LEAN_HOME"

INCLUDES=(
    -I"$BUILD/include"
    -I"$LEAN_HOME/include"
    -I"$LEAN_SRC/src"
    -I"$LEAN_SRC/src/runtime"
)

# Like the Android archive and libnextffmpeg.so, the host build compiles with
# one section per function and discards unreferenced sections at link time.
# Parts of the runtime and the generated module initializers refer to the Lean
# core library, which is not part of the minimal runtime; they are never
# reached from the parsers and are removed by the linker.
SECTION_FLAGS=(-ffunction-sections -fdata-sections)

echo "== Compiling generated parser C"
for module in BitReader H264 AAC Export; do
    gcc -O2 -fPIC "${SECTION_FLAGS[@]}" "${INCLUDES[@]}" -I"$HERE/lean/.lake/build/ir" \
        -c "$IR/$module.c" -o "$BUILD/lean_$module.o"
done

echo "== Compiling minimal Lean runtime"
for source in "${MINIMAL_RUNTIME_SOURCES[@]}"; do
    g++ -O2 -fPIC "${SECTION_FLAGS[@]}" -std=c++20 -DNDEBUG "${INCLUDES[@]}" \
        -c "$LEAN_SRC/src/runtime/$source" -o "$BUILD/rt_${source%.cpp}.o"
done

echo "== Compiling C bridge"
for source in nextffmpeg_verified.cpp lean_runtime_init.cpp; do
    g++ -O2 "${SECTION_FLAGS[@]}" -std=c++17 "${INCLUDES[@]}" -c "$HERE/bridge/$source" -o "$BUILD/bridge_${source%.cpp}.o"
done

echo "== Building and running the bridge test"
gcc -O2 -pthread "${SECTION_FLAGS[@]}" "${INCLUDES[@]}" -I"$HERE/bridge" \
    -c "$HERE/c/verified_bridge_test.c" -o "$BUILD/verified_bridge_test.o"
# The runtime is C++, so the final link needs the C++ driver.
g++ -pthread -Wl,--gc-sections "$BUILD"/*.o \
    -o "$BUILD/verified_bridge_test" -lpthread -ldl -lm
"$BUILD/verified_bridge_test"
