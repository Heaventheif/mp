#!/usr/bin/env bash
# Compiles the production video math header for the host and runs the Z3 proofs
# plus the C++ conformance check. Set PYTHON to a Python with z3-solver if the
# default interpreter does not have it.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
PYTHON=${PYTHON:-python3}
BUILD="$HERE/build"

command -v g++ >/dev/null || { echo "g++ is required" >&2; exit 1; }
"$PYTHON" -c 'import z3' 2>/dev/null || {
    echo "z3-solver is missing. Install it with: $PYTHON -m pip install z3-solver" >&2
    exit 1
}

mkdir -p "$BUILD"
g++ -std=c++17 -O2 -Wall -Wextra -I "$ROOT/core/src/main/cpp" \
    "$HERE/conformance.cpp" -o "$BUILD/conformance"
"$PYTHON" "$HERE/verify_math.py" "$BUILD/conformance"
