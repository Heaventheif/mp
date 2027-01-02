#pragma once

#include "jni_util.h"

#include <algorithm>
#include <string>
#include <thread>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>
}

namespace nextffmpeg {

inline std::string AvErrorString(int error) {
    char buffer[AV_ERROR_MAX_STRING_SIZE] = {};
    av_strerror(error, buffer, sizeof(buffer));
    return std::string(buffer);
}

inline std::vector<uint8_t> CopyExtradata(JNIEnv* env, jbyteArray array) {
    return JByteArrayToVector(env, array);
}

// Returns the padded FFmpeg extradata block, or null when there is none.
inline uint8_t* AllocateExtradata(const std::vector<uint8_t>& bytes, int* outSize) {
    *outSize = 0;
    constexpr size_t kMaxExtradataBytes = 16 * 1024 * 1024;
    if (bytes.empty() || bytes.size() > kMaxExtradataBytes) return nullptr;
    auto* data = static_cast<uint8_t*>(av_mallocz(bytes.size() + AV_INPUT_BUFFER_PADDING_SIZE));
    if (data == nullptr) return nullptr;
    memcpy(data, bytes.data(), bytes.size());
    *outSize = static_cast<int>(bytes.size());
    return data;
}

// True for PQ (HDR10) and HLG frames that need tone mapping to SDR.
inline bool IsHdrTransfer(const AVFrame* frame) {
    return frame != nullptr &&
           (frame->color_trc == AVCOL_TRC_SMPTE2084 || frame->color_trc == AVCOL_TRC_ARIB_STD_B67);
}

// Fills missing HDR10 color metadata on a frame decoded from a stream that
// Media3 marked as HDR10. Some HEVC streams carry the metadata only out of band.
inline void ApplyHdr10ColorDefaults(AVFrame* frame) {
    if (frame == nullptr) return;
    if (frame->color_primaries == AVCOL_PRI_UNSPECIFIED) frame->color_primaries = AVCOL_PRI_BT2020;
    if (frame->colorspace == AVCOL_SPC_UNSPECIFIED) frame->colorspace = AVCOL_SPC_BT2020_NCL;
    if (frame->color_range == AVCOL_RANGE_UNSPECIFIED) frame->color_range = AVCOL_RANGE_MPEG;
    if (frame->color_trc == AVCOL_TRC_UNSPECIFIED) frame->color_trc = AVCOL_TRC_SMPTE2084;
}

// Converts source with FFmpeg's color management graph. The graph converts the
// source transfer function and gamut to the SDR metadata in the destination
// frame, which tone maps PQ and HLG HDR to SDR. The caller owns *context and
// must free it with sws_freeContext.
inline bool ConvertFrameWithColorManagement(
    SwsContext** context,
    const AVFrame* source,
    int dstWidth,
    int dstHeight,
    AVPixelFormat dstFormat,
    uint8_t* dstData[4],
    const int dstStrides[4],
    AVColorSpace dstColorspace,
    AVColorRange dstRange,
    AVColorTransferCharacteristic dstTrc) {
    if (source == nullptr || context == nullptr) return false;
    if (*context == nullptr) {
        *context = sws_alloc_context();
        if (*context == nullptr) return false;
        const int cores = static_cast<int>(std::thread::hardware_concurrency());
        av_opt_set_int(*context, "threads", cores > 0 ? std::min(4, cores) : 1, 0);
    }
    // sws_scale_frame expects a frame that came from av_frame_alloc(). A zero
    // initialized stack frame has no valid extended_data pointer.
    AVFrame* destination = av_frame_alloc();
    if (destination == nullptr) return false;
    destination->width = dstWidth;
    destination->height = dstHeight;
    destination->format = dstFormat;
    destination->color_primaries = AVCOL_PRI_BT709;
    destination->colorspace = dstColorspace;
    destination->color_range = dstRange;
    destination->color_trc = dstTrc;
    for (int i = 0; i < 4; ++i) {
        destination->data[i] = dstData[i];
        destination->linesize[i] = dstStrides[i];
    }
    const bool ok = sws_scale_frame(*context, destination, source) >= 0;
    av_frame_free(&destination);
    return ok;
}

}  // namespace nextffmpeg
