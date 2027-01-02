#include "video/frame_scaler.h"

#include <algorithm>
#include <climits>
#include <cstring>

extern "C" {
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
#include <libavutil/rational.h>
}

#include "video/picture_size.h"

namespace ffmedia3 {
namespace {

// Largest requested edge (pixels). Requests beyond this are clamped, so that a caller passing a
// huge size cannot make the scaler allocate gigabytes.
constexpr int kMaxOutputDimension = 4096;
// Largest decoded edge (pixels). Frames beyond this (over 2 GB of 8-bit 4:2:0) are refused.
constexpr int64_t kMaxFrameDimension = 1 << 15;

// Copies `src` into `out`, turned clockwise by 90, 180 or 270 degrees (pixel order only).
void rotateRgba(const RgbaImage& src, int rotationDegrees, RgbaImage* out) {
    const int w = src.width;
    const int h = src.height;
    if (rotationDegrees == 90 || rotationDegrees == 270) {
        out->width = h;
        out->height = w;
    } else {
        out->width = w;
        out->height = h;
    }
    out->pixels.assign(static_cast<size_t>(out->width) * out->height * 4, 0);
    for (int sy = 0; sy < h; sy++) {
        for (int sx = 0; sx < w; sx++) {
            int dx;
            int dy;
            switch (rotationDegrees) {
                case 90: dx = h - 1 - sy; dy = sx; break;               // (sx, sy) -> right edge
                case 180: dx = w - 1 - sx; dy = h - 1 - sy; break;
                case 270: dx = sy; dy = w - 1 - sx; break;
                default: dx = sx; dy = sy; break;
            }
            std::copy_n(&src.pixels[(static_cast<size_t>(sy) * w + sx) * 4], 4,
                        &out->pixels[(static_cast<size_t>(dy) * out->width + dx) * 4]);
        }
    }
}

}  // namespace

FrameScaler::~FrameScaler() {
    if (sws_ != nullptr) sws_freeContext(sws_);
}

bool FrameScaler::scale(const AVFrame* frame, int maxWidth, int maxHeight, int rotationDegrees, RgbaImage* out) {
    if (frame == nullptr || frame->width <= 0 || frame->height <= 0 || maxWidth <= 0 || maxHeight <= 0) return false;
    maxWidth = std::min(maxWidth, kMaxOutputDimension);
    maxHeight = std::min(maxHeight, kMaxOutputDimension);
    const AVPixFmtDescriptor* descriptor = av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format));
    if (descriptor == nullptr || frame->data[0] == nullptr || descriptor->comp[0].step <= 0) return false;

    // A missing or nonsensical aspect ratio means square pixels.
    int sarNum = frame->sample_aspect_ratio.num;
    int sarDen = frame->sample_aspect_ratio.den;
    if (sarNum <= 0 || sarDen <= 0) {
        sarNum = 1;
        sarDen = 1;
    } else if (sarNum > 65536 || sarDen > 65536) {
        // FFmpeg reduces the ratios it hands out, but a damaged stream can carry anything. The
        // size arithmetic is proved for parts up to 2^16, so a larger ratio is approximated by
        // the closest fraction with such parts; where not even that exists (a ratio beyond
        // 65536 or below 1/65536) the pixels are taken as square.
        int reducedNum = 0;
        int reducedDen = 0;
        if (av_reduce(&reducedNum, &reducedDen, sarNum, sarDen, 65536) == INT_MAX || reducedDen <= 0 || reducedNum <= 0) {
            sarNum = 1;
            sarDen = 1;
        } else {
            sarNum = reducedNum;
            sarDen = reducedDen;
        }
    }
    const int visibleWidth = frame->width;
    const int visibleHeight = frame->height;
    // crop_* are unsigned; widen before any arithmetic so that neither the conversion nor the
    // addition can overflow.
    const int64_t cropX = static_cast<int64_t>(frame->crop_left);
    const int64_t cropY = static_cast<int64_t>(frame->crop_top);
    if (cropX < 0 || cropY < 0 || cropX + visibleWidth > kMaxFrameDimension ||
        cropY + visibleHeight > kMaxFrameDimension) {
        return false;
    }
    // Every plane the format has must be present. Planar formats have one plane per component
    // (YUV420P: 3), semi-planar ones two (NV12: Y, then U and V interleaved); asking the format
    // instead of the component count keeps the semi-planar layouts from being rejected.
    const int planes = av_pix_fmt_count_planes(static_cast<AVPixelFormat>(frame->format));
    if (planes < 1) return false;
    for (int plane = 0; plane < planes; plane++) {
        if (frame->data[plane] == nullptr || frame->linesize[plane] <= 0) return false;
    }
    // Palette formats keep the palette itself behind the pixels, in data[1].
    const bool palette = (descriptor->flags & AV_PIX_FMT_FLAG_PAL) != 0;
    if (palette && frame->data[1] == nullptr) return false;

    // The display width counts the pixels' aspect ratio; the box and the picture are compared
    // in exact integer arithmetic (picture_size.h, proved with Z3).
    int outWidth = 0;
    int outHeight = 0;
    if (!ffmedia3_scaled_picture_size(visibleWidth, visibleHeight, sarNum, sarDen, maxWidth, maxHeight, &outWidth, &outHeight)) {
        return false;
    }

    // Crop by pointing swscale at the first visible pixel; strides stay unchanged. Horizontal
    // offsets are in bytes: comp[i].step is the size of one sample of plane i, which is 2 for
    // 9-16 bit formats (YUV420P10LE and friends), not 1.
    const uint8_t* slices[4] = {nullptr, nullptr, nullptr, nullptr};
    int strides[4] = {frame->linesize[0], frame->linesize[1], frame->linesize[2], frame->linesize[3]};
    const int shiftH = descriptor->log2_chroma_w;
    const int shiftV = descriptor->log2_chroma_h;
    for (int plane = 0; plane < planes; plane++) {
        // Chroma planes are subsampled by the format's factors; the luma plane's are 0.
        slices[plane] = frame->data[plane] +
                        (static_cast<ptrdiff_t>(cropY) >> (plane == 0 ? 0 : shiftV)) * frame->linesize[plane] +
                        (static_cast<ptrdiff_t>(plane == 0 ? cropX : cropX >> shiftH)) * descriptor->comp[plane].step;
    }
    if (palette) {
        slices[1] = frame->data[1];
        strides[1] = frame->linesize[1];
    }

    sws_ = sws_getCachedContext(sws_, visibleWidth, visibleHeight, static_cast<AVPixelFormat>(frame->format), outWidth,
                                outHeight, AV_PIX_FMT_RGBA, SWS_BILINEAR | SWS_ACCURATE_RND, nullptr, nullptr, nullptr);
    if (sws_ == nullptr) return false;
    // A YUVJ pixel format is full range whatever the range field says (MJPEG cover art).
    const bool jpegFormat = strncmp(descriptor->name, "yuvj", 4) == 0;
    const bool fullRange = frame->color_range == AVCOL_RANGE_JPEG || jpegFormat;
    int colorSpace = SWS_CS_DEFAULT;
    if (frame->colorspace == AVCOL_SPC_BT709) colorSpace = SWS_CS_ITU709;
    if (frame->colorspace == AVCOL_SPC_BT470BG || frame->colorspace == AVCOL_SPC_SMPTE170M) colorSpace = SWS_CS_ITU601;
    if (frame->colorspace == AVCOL_SPC_BT2020_NCL || frame->colorspace == AVCOL_SPC_BT2020_CL) colorSpace = SWS_CS_BT2020;
    const int* coefficients = sws_getCoefficients(colorSpace);
    // libswscale: 1 = full (JPEG) range, 0 = limited (MPEG) range, for the input; the RGBA output
    // is always full range.
    sws_setColorspaceDetails(sws_, coefficients, fullRange ? 1 : 0, coefficients, 1, 0, 1 << 16, 1 << 16);

    RgbaImage scaled;
    scaled.width = outWidth;
    scaled.height = outHeight;
    scaled.pixels.assign(static_cast<size_t>(outWidth) * outHeight * 4, 0);
    uint8_t* outSlices[4] = {scaled.pixels.data(), nullptr, nullptr, nullptr};
    int outStrides[4] = {outWidth * 4, 0, 0, 0};
    if (sws_scale(sws_, slices, strides, 0, visibleHeight, outSlices, outStrides) != outHeight) return false;
    rotationDegrees = ((rotationDegrees % 360) + 360) % 360;
    if (rotationDegrees == 0) {
        *out = std::move(scaled);
    } else {
        rotateRgba(scaled, rotationDegrees, out);
    }
    return true;
}

}  // namespace ffmedia3
