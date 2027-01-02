// A straight-alpha RGBA image, 8 bits per channel, rows top to bottom. This matches Android's
// Bitmap.Config.ARGB_8888 memory layout when the pixels are premultiplied.
#pragma once

#include <cstdint>
#include <vector>

namespace ffmedia3 {

struct RgbaImage {
    int width = 0;
    int height = 0;
    std::vector<uint8_t> pixels;
};

}  // namespace ffmedia3
