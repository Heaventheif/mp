#include "extractor/stream_mime.h"

#include "common/media_mime.h"

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavcodec/codec_desc.h>
}

#include <cstring>

namespace ffmedia3 {
namespace {

// Media3 C.ENCODING_PCM_* values, which are those of android.media.AudioFormat. (They are not
// a consecutive sequence: 1 is ENCODING_DEFAULT, 6 is ENCODING_E_AC3.)
constexpr int kPcmInvalid = -1;
constexpr int kPcm16Bit = 0x00000002;
constexpr int kPcm8Bit = 0x00000003;
constexpr int kPcmFloat = 0x00000004;
constexpr int kPcm24Bit = 0x00000015;
constexpr int kPcm32Bit = 0x00000016;
constexpr int kPcmAlaw = 0x00000040;
constexpr int kPcmMuLaw = 0x00000041;

// Builds the `x-ffmpeg-<decoder>` MIME type from the codec's name as FFmpeg's codec list
// spells it (which its decoder of that name shares: `wmav2`, `adpcm_ms`, `pcm_s16be`). The
// decoders themselves are not asked: they live in other native libraries, each built with
// only the decoders of its feature, and a decoder that was not built makes the track
// unsupported in Media3 rather than unknown to it.
std::string ffmpegAudioMime(AVCodecID id) {
    const AVCodecDescriptor* descriptor = avcodec_descriptor_get(id);
    if (descriptor == nullptr) return std::string();
    return std::string(kFfmpegAudioPrefix) + descriptor->name;
}

std::string ffmpegVideoMime(AVCodecID id) {
    const AVCodecDescriptor* descriptor = avcodec_descriptor_get(id);
    if (descriptor == nullptr) return std::string();
    return std::string(kFfmpegVideoPrefix) + descriptor->name;
}

}  // namespace

std::string audioMimeTypeForCodec(AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_AAC:
            return kAudioAac;
        case AV_CODEC_ID_MP1:
        case AV_CODEC_ID_MP2:
        case AV_CODEC_ID_MP3:
            return kAudioMpeg;
        case AV_CODEC_ID_AC3:
            return kAudioAc3;
        case AV_CODEC_ID_EAC3:
            return kAudioEac3;
        case AV_CODEC_ID_AC4:
            return kAudioAc4;
        case AV_CODEC_ID_DTS:
            return kAudioDts;
        case AV_CODEC_ID_TRUEHD:
            return kAudioTrueHd;
        case AV_CODEC_ID_FLAC:
            return kAudioFlac;
        case AV_CODEC_ID_OPUS:
            return kAudioOpus;
        case AV_CODEC_ID_VORBIS:
            return kAudioVorbis;
        case AV_CODEC_ID_ALAC:
            return kAudioAlac;
        case AV_CODEC_ID_AMR_NB:
            return kAudioAmrNb;
        case AV_CODEC_ID_AMR_WB:
            return kAudioAmrWb;
        case AV_CODEC_ID_GSM:
            // Plain GSM 06.10 (FFmpeg's "Berlin toast format" comment) — the decoder of its own,
            // not the Microsoft variant WAV carries.
            return kAudioGsm;
        case AV_CODEC_ID_GSM_MS:
            // The Microsoft variant of GSM used in WAV files; a decoder of its own again.
            return kAudioGsmMs;
        default:
            break;
    }
    if (pcmEncodingForCodec(id) != kPcmInvalid) return kAudioRaw;
    // Anything else is reported as an FFmpeg-specific MIME type if a decoder exists.
    return ffmpegAudioMime(id);
}

std::string videoMimeTypeForCodec(AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_H264:
            return kVideoAvc;
        case AV_CODEC_ID_HEVC:
            return kVideoHevc;
        case AV_CODEC_ID_VVC:
            return kVideoVvc;
        case AV_CODEC_ID_VP8:
            return kVideoVp8;
        case AV_CODEC_ID_VP9:
            return kVideoVp9;
        case AV_CODEC_ID_AV1:
            return kVideoAv1;
        case AV_CODEC_ID_MPEG1VIDEO:
            return kVideoMpeg;
        case AV_CODEC_ID_MPEG2VIDEO:
            return kVideoMpeg2;
        case AV_CODEC_ID_MPEG4:
            return kVideoMp4v;
        case AV_CODEC_ID_MSMPEG4V2:
            return kVideoMp42;
        case AV_CODEC_ID_MSMPEG4V3:
            return kVideoDivx;
        case AV_CODEC_ID_H263:
            return kVideoH263;
        case AV_CODEC_ID_FLV1:
            return kVideoFlv;
        case AV_CODEC_ID_VC1:
            return kVideoVc1;
        case AV_CODEC_ID_MJPEG:
            return kVideoMjpeg;
        default:
            break;
    }
    return ffmpegVideoMime(id);
}

const char* subtitleMimeTypeForCodec(AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_ASS:
        case AV_CODEC_ID_SSA:
            return kTextSsa;
        case AV_CODEC_ID_SUBRIP:
            return kAppSubrip;
        case AV_CODEC_ID_WEBVTT:
            return kTextVtt;
        case AV_CODEC_ID_HDMV_PGS_SUBTITLE:
            return kAppPgs;
        case AV_CODEC_ID_DVD_SUBTITLE:
            return kAppVobsub;
        case AV_CODEC_ID_DVB_SUBTITLE:
            return kAppDvbsubs;
        case AV_CODEC_ID_XSUB:
            return kTextXsub;
        default:
            return nullptr;
    }
}

const char* imageMimeTypeForCodec(AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_MJPEG:
            return kImageJpeg;
        case AV_CODEC_ID_PNG:
            return kImagePng;
        case AV_CODEC_ID_GIF:
            return kImageGif;
        case AV_CODEC_ID_BMP:
            return kImageBmp;
        case AV_CODEC_ID_WEBP:
            return kImageWebp;
        default:
            return nullptr;  // other formats are left to whatever reads the attachment
    }
}

int pcmEncodingForCodec(AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_PCM_U8:
            return kPcm8Bit;
        case AV_CODEC_ID_PCM_S16LE:
            return kPcm16Bit;
        case AV_CODEC_ID_PCM_S24LE:
            return kPcm24Bit;
        case AV_CODEC_ID_PCM_S32LE:
            return kPcm32Bit;
        case AV_CODEC_ID_PCM_F32LE:
            return kPcmFloat;
        case AV_CODEC_ID_PCM_ALAW:
            return kPcmAlaw;
        case AV_CODEC_ID_PCM_MULAW:
            return kPcmMuLaw;
        default:
            return kPcmInvalid;
    }
}

}  // namespace ffmedia3
