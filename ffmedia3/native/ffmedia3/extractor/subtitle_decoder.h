// Bitmap subtitle packets decoded by FFmpeg into pictures.
//
// Media3 parses PGS, DVB and VobSub subtitles itself while a file is read, but not the bitmap
// subtitles of DivX files (XSUB), and its VobSub parser needs the palette of an index file and
// shows nothing without one. FFmpeg decodes both. This module decodes one packet into what a
// Media3 Cue needs: a straight-alpha picture and its place in the video frame.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

// The FFmpeg headers are written for C; the ones of some distributions lack the C++ guard.
extern "C" {
#include <libavcodec/avcodec.h>
}

namespace ffmedia3 {

// One subtitle decoded from a packet: a picture and its place.
struct SubtitleCue {
    // When the subtitle is shown, relative to the presentation time of its packet.
    int64_t startUs = 0;
    // How long it is shown; negative when the container does not say (then it stays until the
    // stream's next subtitle replaces it).
    int64_t durationUs = -1;
    // The picture's place in the pixels of a `canvasWidth` x `canvasHeight` video frame.
    int x = 0;
    int y = 0;
    int width = 0;
    int height = 0;
    int canvasWidth = 0;
    int canvasHeight = 0;
    // The picture, `width` x `height` entries of 0xAARRGGBB (255 = opaque), top row first.
    std::vector<uint32_t> rgba;
};

class SubtitleDecoder {
public:
    // `decoderName` is an FFmpeg decoder name ("dvdsub", "xsub"). `extradata` is the stream's
    // codec private data when it has any: for a DVD subtitle track the text of its index file,
    // whose `palette:` and `size:` lines give the colours and the frame. `frameWidth` x
    // `frameHeight` is the frame the subtitles were authored for, in pixels, when it is known
    // (0 otherwise). Throws std::runtime_error when the decoder cannot be opened.
    SubtitleDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize, int frameWidth = 0,
                    int frameHeight = 0);
    ~SubtitleDecoder();

    SubtitleDecoder(const SubtitleDecoder&) = delete;
    SubtitleDecoder& operator=(const SubtitleDecoder&) = delete;

    // Decodes one packet, shown at its presentation time, and appends what it shows to `out`
    // (nothing for a packet that carries no display). How long a picture is shown is read from
    // the packet. Returns false when the packet could not be decoded (a damaged packet); the
    // decoder stays usable.
    bool decode(const uint8_t* data, int size, std::vector<SubtitleCue>* out);

    // The frame the subtitles are placed in, in pixels; 0 when unknown (the caller then assumes
    // a picture of its own).
    int canvasWidth() const { return canvasWidth_; }
    int canvasHeight() const { return canvasHeight_; }

private:
    AVCodecContext* codec_ = nullptr;
    AVPacket* packet_ = nullptr;
    int canvasWidth_ = 0;
    int canvasHeight_ = 0;
};

}  // namespace ffmedia3
