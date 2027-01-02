#pragma once

#include <cstddef>

namespace nextffmpeg {

// Pure integer helpers shared by the video renderer and thumbnail reader.
// They live in a separate header so the verification project can compile and
// check the same code that ships in libnextffmpeg.so.

inline int Align(int value, int alignment) {
    // Unsigned arithmetic keeps the round-up well defined for every int input;
    // callers still validate dimensions before using it.
    const unsigned int unsignedValue = static_cast<unsigned int>(value);
    const unsigned int unsignedAlignment = static_cast<unsigned int>(alignment);
    return static_cast<int>((unsignedValue + unsignedAlignment - 1u) & ~(unsignedAlignment - 1u));
}

// Largest video or thumbnail dimension accepted by the native layer.
constexpr int kMaxVideoDimension = 8192;

inline bool IsValidVideoDimension(int width, int height) {
    return width > 0 && height > 0 && width <= kMaxVideoDimension && height <= kMaxVideoDimension;
}

// Rounds a clockwise rotation in degrees to the nearest multiple of 90 and
// maps the result into {0, 90, 180, 270}.
inline int NormalizeRotation(int degrees) {
    int normalized = ((degrees % 360) + 360) % 360;
    return ((normalized + 45) / 90 % 4) * 90;
}

// Maps a corner of the clockwise-rotated destination image to the source
// corner it shows. cornerX and cornerY are 0 for left/top and 1 for
// right/bottom; the results use the same convention. Consistent with
// RotatedSourcePixel, which maps single pixels.
inline void RotatedSourceCorner(int rotation, int cornerX, int cornerY, int* sx, int* sy) {
    switch (rotation) {
        case 90:
            *sx = cornerY;
            *sy = 1 - cornerX;
            break;
        case 180:
            *sx = 1 - cornerX;
            *sy = 1 - cornerY;
            break;
        case 270:
            *sx = 1 - cornerY;
            *sy = cornerX;
            break;
        default:
            *sx = cornerX;
            *sy = cornerY;
            break;
    }
}

// Maps a pixel (x, y) in the clockwise-rotated destination image back to its
// source pixel (sx, sy). width and height are the source image dimensions.
inline void RotatedSourcePixel(
    int rotation, int width, int height, int x, int y, int* sx, int* sy) {
    switch (rotation) {
        case 90:
            *sx = y;
            *sy = height - 1 - x;
            break;
        case 180:
            *sx = width - 1 - x;
            *sy = height - 1 - y;
            break;
        case 270:
            *sx = width - 1 - y;
            *sy = x;
            break;
        default:
            *sx = x;
            *sy = y;
            break;
    }
}

struct Yuv420Layout {
    int yStride;
    int uvStride;
    size_t yLength;
    size_t uvLength;
};

// Media3's VideoDecoderOutputBuffer expects 8-bit planar YUV420 with these
// aligned plane strides, even when the decoder output is 10-bit or 4:4:4.
inline Yuv420Layout GetYuv420Layout(int width, int height) {
    // Callers check IsValidVideoDimension first. Compute in 64-bit so the
    // multiplies cannot overflow on 32-bit devices.
    const int64_t safeWidth = width > 0 ? width : 0;
    const int64_t safeHeight = height > 0 ? height : 0;
    const int yStride = Align(static_cast<int>(safeWidth), 32);
    const int uvStride = Align(static_cast<int>((safeWidth + 1) / 2), 16);
    Yuv420Layout layout{};
    layout.yStride = yStride;
    layout.uvStride = uvStride;
    layout.yLength = static_cast<size_t>(static_cast<int64_t>(yStride) * safeHeight);
    layout.uvLength = static_cast<size_t>(static_cast<int64_t>(uvStride) * ((safeHeight + 1) / 2));
    return layout;
}

}  // namespace nextffmpeg
