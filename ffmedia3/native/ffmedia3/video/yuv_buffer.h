// Byte layout of the 4:2:0 buffers that GlRenderer converts unsampleable frames into with
// swscale. Kept free of GL and FFmpeg dependencies so that the arithmetic (which must never
// undersize a plane, or swscale writes past the heap buffer) can be unit tested on the host.
#pragma once

#include <cstddef>
#include <cstdint>

namespace ffmedia3 {

// Largest coded edge (pixels) the renderer and the thumbnailer handle.
constexpr uint64_t kMaxCodedDimension = 1u << 15;

// Coded (uncropped) size of an image from its visible size and the crop on both sides. The crop
// values come from the bitstream and are unsigned, so the sum is formed widely; an image whose
// visible edges are not positive, or whose coded edges do not fit the limit, is refused instead
// of the sum wrapping around into a small positive (and wrong) size.
inline bool codedSize(int width, int height, uint64_t cropLeft, uint64_t cropRight, uint64_t cropTop,
                      uint64_t cropBottom, int* outWidth, int* outHeight) {
    // Each crop value alone is bounded before anything is added: a sum of two huge values
    // would wrap around even in 64 bits (2^63 + 2^63 is 0) and look small.
    if (cropLeft > kMaxCodedDimension || cropRight > kMaxCodedDimension || cropTop > kMaxCodedDimension ||
        cropBottom > kMaxCodedDimension || width <= 0 || height <= 0) {
        return false;
    }
    const uint64_t codedWidth = static_cast<uint64_t>(width) + cropLeft + cropRight;
    const uint64_t codedHeight = static_cast<uint64_t>(height) + cropTop + cropBottom;
    if (codedWidth > kMaxCodedDimension || codedHeight > kMaxCodedDimension) return false;
    *outWidth = static_cast<int>(codedWidth);
    *outHeight = static_cast<int>(codedHeight);
    return true;
}

// Bytes per row of the luma plane that swscale prefers: a multiple of 16.
inline int alignedStride(int codedWidth, int bytesPerSample) {
    return ((codedWidth * bytesPerSample + 15) / 16) * 16;
}

// Rows of one chroma plane of a 4:2:0 image with `codedHeight` luma rows. 4:2:0 subsamples by
// two in both directions, so an odd count still needs a chroma row/column for its last luma
// row/column: (n + 1) / 2, which is more than half. swscale writes that many rows.
inline size_t chromaRows(int codedHeight) { return (static_cast<size_t>(codedHeight) + 1) / 2; }

// Bytes of one chroma plane for a buffer laid out with `alignedStride`. `interleaved` is NV12
// style (U and V share a plane whose stride equals the luma stride); otherwise each of U and V
// has its own plane with half the luma stride.
inline size_t chromaPlaneBytes(int stride, int codedHeight, bool interleaved) {
    const size_t chromaStride = interleaved ? static_cast<size_t>(stride) : static_cast<size_t>(stride) / 2;
    return chromaStride * chromaRows(codedHeight);
}

// Total bytes to allocate for a converted frame: luma plane, chroma plane(s) and slack.
inline size_t conversionBufferSize(int stride, int codedHeight, bool interleaved) {
    const size_t lumaSize = static_cast<size_t>(stride) * static_cast<size_t>(codedHeight);
    const size_t chromaSize = chromaPlaneBytes(stride, codedHeight, interleaved);
    return lumaSize + (interleaved ? 1 : 2) * chromaSize + 64;
}

}  // namespace ffmedia3
