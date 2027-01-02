#include "picture_size.h"

// Rounds (a * b) / (c * d) to the nearest integer. Every argument is positive and, within the
// domain ffmedia3_scaled_picture_size accepts, the products stay below 2^63 (proved for every
// input of the domain with Z3, verify/picture_size_z3.py).
static int rounded_quotient(int64_t a, int64_t b, int64_t c, int64_t d) {
    const int64_t numerator = a * b;
    const int64_t denominator = c * d;
    return (int) ((2 * numerator + denominator) / (2 * denominator));
}

// The domain the arithmetic is proved on (verify/picture_size_z3.py): no intermediate value of
// the function overflows a signed 64-bit integer within it.
enum {
    kMaxPictureEdge = 32768,   // FFmpeg keeps coded edges below 2^15
    kMaxRatioPart = 65536,     // sample aspect ratios below 2^17
    kMaxBoxEdge = 4096,        // the scaler clamps the box to 4096
};

bool ffmedia3_scaled_picture_size(int width, int height, int sarNum, int sarDen, int maxWidth, int maxHeight,
                                  int* outWidth, int* outHeight) {
    // Outside the domain the function refuses: the products below are not shown to stay within
    // 64 bits for other values, and callers must not rely on their own checks (an aspect ratio
    // read from a stream can be anything).
    if (width <= 0 || width > kMaxPictureEdge || height <= 0 || height > kMaxPictureEdge || sarNum <= 0 ||
        sarNum > kMaxRatioPart || sarDen <= 0 || sarDen > kMaxRatioPart || maxWidth <= 0 || maxWidth > kMaxBoxEdge ||
        maxHeight <= 0 || maxHeight > kMaxBoxEdge) {
        return false;
    }
    // The picture's width in pixels is width * sarNum / sarDen. Two scales bring it into the
    // box, each as a fraction (numerator over denominator): the one that makes it exactly as
    // wide as the box, and the one that makes it exactly as high.
    const int64_t fitWidthNum = (int64_t) maxWidth * sarDen;
    const int64_t fitWidthDen = (int64_t) width * sarNum;
    const int64_t fitHeightNum = maxHeight;
    const int64_t fitHeightDen = height;

    // The scale is the smaller of the two, but never more than 1 (a picture is not scaled up).
    int64_t scaleNum = fitWidthNum;
    int64_t scaleDen = fitWidthDen;
    if (fitHeightNum * scaleDen < scaleNum * fitHeightDen) {
        scaleNum = fitHeightNum;
        scaleDen = fitHeightDen;
    }
    if (scaleNum > scaleDen) {
        scaleNum = 1;
        scaleDen = 1;
    }

    const int scaledWidth = rounded_quotient((int64_t) width * sarNum, scaleNum, sarDen, scaleDen) & ~1;
    const int scaledHeight = rounded_quotient(height, scaleNum, 1, scaleDen) & ~1;
    if (scaledWidth < 2 || scaledHeight < 2) return false;
    *outWidth = scaledWidth;
    *outHeight = scaledHeight;
    return true;
}
