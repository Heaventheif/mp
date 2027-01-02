#!/usr/bin/env python3
"""Generates raw RGB32 test frames (a moving coloured box on a colour gradient) on stdout."""
import struct
import sys

W, H, FPS, SECONDS = 320, 180, 15, 4
frame = bytearray(W * H * 4)
for n in range(FPS * SECONDS):
    t = n / FPS
    for y in range(H):
        for x in range(W):
            i = (y * W + x) * 4
            frame[i] = (x * 255) // W            # R
            frame[i + 1] = (y * 255) // H        # G
            frame[i + 2] = 64 if (x // 20 + y // 20) % 2 == 0 else 32  # B checkerboard
            frame[i + 3] = 255
    # moving box
    import math
    bx = int((W - 40) * (0.5 + 0.5 * math.sin(t / SECONDS * 6.283)))
    by = int((H - 40) * (0.5 + 0.5 * math.sin(t / SECONDS * 6.283 + 1.5)))
    for y in range(by, by + 40):
        for x in range(bx, bx + 40):
            i = (y * W + x) * 4
            frame[i] = 255
            frame[i + 1] = 255
            frame[i + 2] = 0
    sys.stdout.buffer.write(frame)
