#include "audio/audio_mime.h"

#include "common/media_mime.h"

#include <cstring>
#include <unordered_map>

namespace ffmedia3 {

std::string audioDecoderForMimeType(const std::string& mimeType) {
    static const std::unordered_map<std::string, std::string> kDecoders = {
        {kAudioAac, "aac"},           {kAudioMpeg, "mp3float"},     {kAudioAc3, "ac3"},
        // FFmpeg demuxes AC-4 (audio/ac4) but has no decoder for it; a platform decoder may.
        {kAudioEac3, "eac3"},         {kAudioDts, "dca"},
        {kAudioDtsHd, "dca"},         {kAudioDts + std::string(";profile=lbr"), "dca"},
        {kAudioDtsHd + std::string(";profile=lbr"), "dca"}, {kAudioDtsHd + std::string(";profile=p2"), "dca"},
        {"audio/eac3-joc", "eac3"},   {kAudioTrueHd, "truehd"},     {kAudioFlac, "flac"},
        {kAudioOpus, "opus"},         {kAudioVorbis, "vorbis"},     {kAudioAlac, "alac"},
        {kAudioAmrNb, "amrnb"},       {kAudioAmrWb, "amrwb"},       {"audio/mpeg-L1", "mp3float"},
        {"audio/mpeg-L2", "mp3float"}, {"audio/g711-alaw", "pcm_alaw"}, {"audio/g711-mlaw", "pcm_mulaw"},
        // The two GSM flavours have a decoder each: plain GSM 06.10 packets are not what the
        // Microsoft variant of WAV is, and the wrong one decodes the other to noise.
        {kAudioGsm, "gsm"},
        {kAudioGsmMs, "gsm_ms"},
    };
    auto it = kDecoders.find(mimeType);
    if (it != kDecoders.end()) return it->second;
    if (mimeType.rfind(kFfmpegAudioPrefix, 0) == 0) return mimeType.substr(strlen(kFfmpegAudioPrefix));
    return std::string();
}

}  // namespace ffmedia3
