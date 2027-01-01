#!/usr/bin/env bash
# Checks the Lean 4 proofs, compiles the Lean-generated C for the host, and runs
# the parser conformance test. Set LEAN_HOME to a Lean 4.37.1 toolchain.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
LEAN_HOME=${LEAN_HOME:-/tmp/toolchain/lean}
BUILD="$HERE/build"

[[ -x "$LEAN_HOME/bin/lake" ]] || { echo "Lean toolchain not found at $LEAN_HOME" >&2; exit 1; }
command -v gcc >/dev/null || { echo "gcc is required" >&2; exit 1; }

export PATH="$LEAN_HOME/bin:$PATH"

echo "== lake build (the Lean kernel checks every proof)"
(cd "$HERE/lean" && lake build NextFfmpegVerified.Export)

mkdir -p "$BUILD"
IR="$HERE/lean/.lake/build/ir/NextFfmpegVerified"
gcc -O2 -I"$LEAN_HOME/include" -I"$HERE/lean/.lake/build/ir" \
    -o "$BUILD/verified_parser_test" \
    "$HERE/c/verified_parser_test.c" \
    "$IR/BitReader.c" "$IR/H264.c" "$IR/AAC.c" "$IR/Export.c" \
    -L"$LEAN_HOME/lib/lean" -Wl,-rpath,"$LEAN_HOME/lib/lean" \
    -lleanshared -lpthread -ldl -lm
"$BUILD/verified_parser_test"
