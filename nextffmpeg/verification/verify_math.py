#!/usr/bin/env python3
"""Formal checks for the integer math in nextffmpeg's video paths.

The properties are proven for all inputs with the Z3 SMT solver. A compiled
copy of the production C++ header is also checked against the same models on a
grid of concrete inputs.

Run through verification/run.sh. Requires Python 3 and z3-solver.
"""

import subprocess
import sys
from pathlib import Path

from z3 import And, BitVec, BitVecVal, Implies, Int, Not, Or, Solver, URem, sat, unsat

ROOT = Path(__file__).resolve().parent
PROOFS = 0


def check(name, constraints):
    """Prove that constraints are valid (their negation is unsatisfiable)."""
    global PROOFS
    solver = Solver()
    solver.add(*[Not(c) for c in constraints])
    result = solver.check()
    if result != unsat:
        print(f"FAIL: {name} (counterexample exists: {result})")
        if result == sat:
            print(solver.model())
        sys.exit(1)
    PROOFS += 1
    print(f"PROVED: {name}")


# ---------------------------------------------------------------------------
# Models mirroring core/src/main/cpp/video_math.h and FfmpegAudioDecoder.
# ---------------------------------------------------------------------------

def z3_align(value, alignment):
    # Equivalent to the production bit-mask formula for non-negative values.
    return value + ((alignment - (value % alignment)) % alignment)


def python_align(value, alignment):
    return (value + alignment - 1) & ~(alignment - 1)


def python_normalize(degrees):
    normalized = ((degrees % 360) + 360) % 360
    return ((normalized + 45) // 90 % 4) * 90


def python_rotated_source(rotation, width, height, x, y):
    if rotation == 90:
        return y, height - 1 - x
    if rotation == 180:
        return width - 1 - x, height - 1 - y
    if rotation == 270:
        return width - 1 - y, x
    return x, y


def python_rotated_corner(rotation, corner_x, corner_y):
    # Mirrors RotatedSourceCorner in video_math.h.
    if rotation == 90:
        return corner_y, 1 - corner_x
    if rotation == 180:
        return 1 - corner_x, 1 - corner_y
    if rotation == 270:
        return 1 - corner_y, corner_x
    return corner_x, corner_y


def python_yuv_layout(width, height):
    y_stride = python_align(width, 32)
    uv_stride = python_align((width + 1) // 2, 16)
    return (y_stride, uv_stride, y_stride * height, uv_stride * ((height + 1) // 2))


def run_proofs():
    # NormalizeRotation over all integers.
    d = Int("d")
    normalized = ((d % 360) + 360) % 360
    result = ((normalized + 45) / 90 % 4) * 90
    check("NormalizeRotation returns one of {0, 90, 180, 270} for every integer",
          [Or(result == 0, result == 90, result == 180, result == 270)])
    check("NormalizeRotation is idempotent",
          [(((((((result % 360) + 360) % 360) + 45) / 90 % 4) * 90) == result)])
    check("NormalizeRotation intermediates stay inside signed 32-bit range",
          [And(normalized >= 0, normalized <= 359)])

    # Rotation maps every destination pixel to a valid source pixel and is a
    # bijection. The forward function is the helper used by both Surface and
    # thumbnail rendering; the inverse is written independently.
    width = Int("width")
    height = Int("height")
    x = Int("x")
    y = Int("y")
    sx = Int("sx")
    sy = Int("sy")
    for rotation in (0, 90, 180, 270):
        quarter = rotation in (90, 270)
        dst_w = height if quarter else width
        dst_h = width if quarter else height
        if rotation == 0:
            fx, fy = x, y
            ix, iy = sx, sy
        elif rotation == 90:
            fx, fy = y, height - 1 - x
            ix, iy = height - 1 - sy, sx
        elif rotation == 180:
            fx, fy = width - 1 - x, height - 1 - y
            ix, iy = width - 1 - sx, height - 1 - sy
        else:
            fx, fy = width - 1 - y, x
            ix, iy = sy, width - 1 - sx
        in_dst = And(width >= 1, height >= 1, x >= 0, x < dst_w, y >= 0, y < dst_h)
        check(f"rotation {rotation}: every destination pixel maps inside the source",
              [Implies(in_dst, And(fx >= 0, fx < width, fy >= 0, fy < height))])
        in_src = And(width >= 1, height >= 1, sx >= 0, sx < width, sy >= 0, sy < height)
        check(f"rotation {rotation}: every source pixel has a destination preimage",
              [Implies(in_src, And(ix >= 0, ix < dst_w, iy >= 0, iy < dst_h))])
        # Right inverse: forward(inverse(s)) == s.
        if rotation == 0:
            fx_of_i, fy_of_i = ix, iy
        elif rotation == 90:
            fx_of_i, fy_of_i = iy, height - 1 - ix
        elif rotation == 180:
            fx_of_i, fy_of_i = width - 1 - ix, height - 1 - iy
        else:
            fx_of_i, fy_of_i = width - 1 - iy, ix
        check(f"rotation {rotation}: inverse recovers every source pixel",
              [Implies(in_src, And(fx_of_i == sx, fy_of_i == sy))])
        # Left inverse: inverse(forward(d)) == d, hence injective.
        if rotation == 0:
            ix_of_f, iy_of_f = fx, fy
        elif rotation == 90:
            ix_of_f, iy_of_f = height - 1 - fy, fx
        elif rotation == 180:
            ix_of_f, iy_of_f = width - 1 - fx, height - 1 - fy
        else:
            ix_of_f, iy_of_f = fy, width - 1 - fx
        check(f"rotation {rotation}: inverse is the left inverse of the forward map",
              [Implies(in_dst, And(ix_of_f == x, iy_of_f == y))])

    # RotatedSourceCorner (texture coordinates of the OpenGL ES surface path)
    # names the source corner that RotatedSourcePixel produces for each corner
    # of the destination image, for every image size.
    cx = Int("cx")
    cy = Int("cy")
    is_corner = And(Or(cx == 0, cx == 1), Or(cy == 0, cy == 1))
    for rotation in (0, 90, 180, 270):
        quarter = rotation in (90, 270)
        dst_w = height if quarter else width
        dst_h = width if quarter else height
        # Destination corner pixel (x, y) for the corner (cx, cy).
        x = cx * (dst_w - 1)
        y = cy * (dst_h - 1)
        fx, fy = python_rotated_source(rotation, width, height, x, y)
        csx, csy = python_rotated_corner(rotation, cx, cy)
        check(f"rotation {rotation}: RotatedSourceCorner returns a corner (0 or 1)",
              [Implies(is_corner, And(Or(csx == 0, csx == 1), Or(csy == 0, csy == 1)))])
        check(f"rotation {rotation}: each destination corner pixel maps to the source corner "
              "RotatedSourceCorner reports",
              [Implies(And(is_corner, width >= 1, height >= 1),
                       And(fx == csx * (width - 1), fy == csy * (height - 1)))])

    # The bit-mask Align formula matches round-up alignment for all 32-bit values.
    for alignment in (16, 32):
        v = BitVec(f"align{alignment}", 32)
        mask = BitVecVal(alignment - 1, 32)
        bit_trick = (v + mask) & ~mask
        modular = v + URem(BitVecVal(alignment, 32) - URem(v, BitVecVal(alignment, 32)),
                           BitVecVal(alignment, 32))
        check(f"Align({alignment}) bit mask equals modular round-up for all 32-bit values",
              [bit_trick == modular])

    # YUV420 plane layout. Widths and heights are bounded by kMaxDimension.
    w = Int("w")
    h = Int("h")
    y_stride = z3_align(w, 32)
    uv_stride = z3_align((w + 1) / 2, 16)
    y_length = y_stride * h
    uv_length = uv_stride * ((h + 1) / 2)
    dims = And(w >= 1, h >= 1, w <= 8192, h <= 8192)
    check("YUV420: luma stride is aligned and covers every row",
          [Implies(And(w >= 1, w <= 8192), And(y_stride >= w, y_stride % 32 == 0))])
    check("YUV420: chroma stride is aligned and covers every chroma row",
          [Implies(And(w >= 1, w <= 8192), And(uv_stride * 2 >= w, uv_stride % 16 == 0))])
    check("YUV420: plane lengths cover the visible samples",
          [Implies(dims, And(y_length >= w * h, uv_length * 4 >= w * h))])
    check("YUV420: total buffer size fits in a signed 32-bit int up to 8192x8192",
          [Implies(dims, And(y_length + 2 * uv_length >= 0, y_length + 2 * uv_length <= 2147483647))])
    # Alignment cannot wrap for valid dimensions.
    check("YUV420: stride alignment does not overflow for dimensions up to 8192",
          [Implies(dims, And(y_stride <= w + 31, uv_stride <= (w + 1) / 2 + 15))])

    # Audio "output too small" encoding from ffmpeg_jni.cpp and its decode in
    # FfmpegAudioDecoder.kt: result = -(required + 100).
    required = Int("required")
    encoded = -(required + 100)
    check("audio too-small code stays below every decoder error code",
          [Implies(And(required >= 1, required <= 0x3FFFFFFF), encoded <= -101)])
    check("audio too-small code fits in a signed 32-bit int",
          [Implies(And(required >= 1, required <= 0x3FFFFFFF),
                   And(encoded >= -2147483648, encoded <= 2147483647))])
    check("audio too-small code round-trips the required size",
          [Implies(And(required >= 1, required <= 0x3FFFFFFF), -encoded - 100 == required)])


def check_conformance(binary):
    output = subprocess.run([binary], check=True, capture_output=True, text=True).stdout
    counts = {"N": 0, "R": 0, "C": 0, "Y": 0}
    for line in output.splitlines():
        parts = line.split()
        kind = parts[0]
        values = [int(v) for v in parts[1:]]
        counts[kind] += 1
        if kind == "N":
            degrees, expected = values
            actual = python_normalize(degrees)
            if actual != expected:
                print(f"FAIL conformance: normalize({degrees}) C++={expected} model={actual}")
                sys.exit(1)
        elif kind == "R":
            rotation, width, height, x, y, sx, sy = values
            expected = python_rotated_source(rotation, width, height, x, y)
            if expected != (sx, sy):
                print(f"FAIL conformance: rotate({rotation}, {width}x{height}, {x},{y}) C++=({sx},{sy}) model={expected}")
                sys.exit(1)
        elif kind == "C":
            rotation, corner_x, corner_y, sx, sy = values
            expected = python_rotated_corner(rotation, corner_x, corner_y)
            if expected != (sx, sy):
                print(f"FAIL conformance: corner({rotation}, {corner_x},{corner_y}) C++=({sx},{sy}) model={expected}")
                sys.exit(1)
        elif kind == "Y":
            width, height, y_stride, uv_stride, y_length, uv_length = values
            expected = python_yuv_layout(width, height)
            if expected != (y_stride, uv_stride, y_length, uv_length):
                print(f"FAIL conformance: yuv({width}x{height}) C++={(y_stride, uv_stride, y_length, uv_length)} model={expected}")
                sys.exit(1)
        else:
            print(f"FAIL conformance: unknown line {line!r}")
            sys.exit(1)
    print(f"CONFORMANCE: {counts['N']} rotations normalized, {counts['R']} pixel mappings, "
          f"{counts['C']} corner mappings and {counts['Y']} YUV layouts match the compiled production header")


def main():
    if len(sys.argv) != 2:
        print("usage: verify_math.py <conformance-binary>", file=sys.stderr)
        return 2
    run_proofs()
    check_conformance(sys.argv[1])
    print(f"ALL CHECKS PASSED: {PROOFS} Z3 proofs and compiled-header conformance")
    return 0


if __name__ == "__main__":
    sys.exit(main())
