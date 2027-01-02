#include "video/video_mime.h"

#include "common/media_mime.h"

extern "C" {
#include <libavcodec/avcodec.h>
}

#include <cstring>
#include <unordered_map>

namespace ffmedia3 {

std::string videoDecoderForMimeType(const std::string& mimeType) {
    static const std::unordered_map<std::string, std::string> kDecoders = {
        {kVideoAvc, "h264"},     {kVideoHevc, "hevc"},   {kVideoVvc, "vvc"},
        {kVideoVp8, "vp8"},      {kVideoVp9, "vp9"},     {kVideoAv1, "av1"},
        {kVideoMpeg, "mpeg2video"}, {kVideoMpeg2, "mpeg2video"}, {kVideoMp4v, "mpeg4"},
        // DivX 3 and MP43 are MSMPEG-4 v3 (FFmpeg names its decoders msmpeg4v1, v2 and v3).
        {kVideoMp42, "msmpeg4v2"}, {kVideoDivx, "msmpeg4v3"}, {"video/mp43", "msmpeg4v3"},
        {kVideoH263, "h263"},    {kVideoFlv, "flv"},     {kVideoVc1, "vc1"},
        {kVideoMjpeg, "mjpeg"},
    };
    auto it = kDecoders.find(mimeType);
    if (it != kDecoders.end()) return it->second;
    if (mimeType.rfind(kFfmpegVideoPrefix, 0) == 0) return mimeType.substr(strlen(kFfmpegVideoPrefix));
    return std::string();
}

std::string preferredVideoDecoder(const std::string& mimeType) {
    std::string decoder = videoDecoderForMimeType(mimeType);
    if (decoder == "av1" && avcodec_find_decoder_by_name("libdav1d") != nullptr) decoder = "libdav1d";
    return decoder;
}

}  // namespace ffmedia3
