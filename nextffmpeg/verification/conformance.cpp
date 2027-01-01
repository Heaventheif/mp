// Prints the output of the production video math helpers in
// core/src/main/cpp/video_math.h so verify_math.py can compare the
// compiled C++ code with the formal models in Z3.

#include <climits>
#include <cstdint>
#include <cstdio>
#include <set>
#include <utility>
#include <vector>

#include "../core/src/main/cpp/video_math.h"

using nextffmpeg::Align;
using nextffmpeg::GetYuv420Layout;
using nextffmpeg::NormalizeRotation;
using nextffmpeg::RotatedSourceCorner;
using nextffmpeg::RotatedSourcePixel;

int main() {
    std::vector<int> degrees;
    for (int d = -1200; d <= 1200; ++d) degrees.push_back(d);
    for (int d : {INT_MIN, INT_MIN + 1, -721, -405, -406, 405, 406, INT_MAX - 1, INT_MAX}) {
        degrees.push_back(d);
    }
    for (int d : degrees) {
        std::printf("N %d %d\n", d, NormalizeRotation(d));
    }

    const int rotations[] = {0, 90, 180, 270};
    for (int rotation : rotations) {
        for (int width = 1; width <= 17; ++width) {
            for (int height = 1; height <= 17; ++height) {
                const bool quarter = rotation == 90 || rotation == 270;
                const int dstWidth = quarter ? height : width;
                const int dstHeight = quarter ? width : height;
                for (int y = 0; y < dstHeight; ++y) {
                    for (int x = 0; x < dstWidth; ++x) {
                        int sx = -1;
                        int sy = -1;
                        RotatedSourcePixel(rotation, width, height, x, y, &sx, &sy);
                        std::printf("R %d %d %d %d %d %d %d\n", rotation, width, height, x, y, sx, sy);
                    }
                }
            }
        }
    }

    for (int rotation : rotations) {
        for (int cornerY = 0; cornerY <= 1; ++cornerY) {
            for (int cornerX = 0; cornerX <= 1; ++cornerX) {
                int sx = -1;
                int sy = -1;
                RotatedSourceCorner(rotation, cornerX, cornerY, &sx, &sy);
                std::printf("C %d %d %d %d %d\n", rotation, cornerX, cornerY, sx, sy);
            }
        }
    }

    std::set<std::pair<int, int>> sizes;
    for (int v = 1; v <= 130; ++v) {
        sizes.emplace(v, v);
        sizes.emplace(v, 1);
        sizes.emplace(1, v);
        sizes.emplace(v, 2 * v + 1);
    }
    for (int v : {479, 480, 1919, 1920, 1921, 3839, 3840, 3841, 4095, 4096, 4097, 8191, 8192}) {
        sizes.emplace(v, 1080);
        sizes.emplace(1920, v);
        sizes.emplace(v, v);
    }
    for (const auto& [width, height] : sizes) {
        const auto layout = GetYuv420Layout(width, height);
        std::printf("Y %d %d %d %d %zu %zu\n", width, height, layout.yStride, layout.uvStride,
                    layout.yLength, layout.uvLength);
    }
    return 0;
}
