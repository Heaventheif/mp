#include "subtitle_decoder.h"

#include <cstring>
#include <limits>
#include <stdexcept>

namespace ffmedia3 {
namespace {

// The largest bitmap subtitle accepted: 4096 x 4096 pixels (64 MiB as RGBA), enough for any
// real page and small enough to keep a damaged one from exhausting memory.
constexpr int kMaxBitmapEdge = 8192;
constexpr int64_t kMaxBitmapPixels = int64_t{4096} * 4096;

// How many bits of `linesize` bytes per row a picture `width` pixels wide uses per pixel. The
// decoders hand out 8 bits per pixel whenever the row can hold them, and pack 2 or 4 bits per
// pixel (most significant bit first) otherwise.
int bitsPerPixel(int width, int linesize, int colours) {
    if (linesize >= width) return 8;
    if (colours > 4 || linesize * 2 >= width) return 4;
    return 2;
}

// Turns one palette-indexed rectangle of an AVSubtitle into straight-alpha pixels.
bool expandBitmap(const AVSubtitleRect& rect, SubtitleCue* cue) {
    if (rect.data[0] == nullptr || rect.data[1] == nullptr || rect.w <= 0 || rect.h <= 0 || rect.nb_colors <= 0) {
        return false;
    }
    const uint32_t* palette = reinterpret_cast<const uint32_t*>(rect.data[1]);
    const int stride = rect.linesize[0];
    // A bitmap no picture needs: a page of pixels the decoder never wrote (the size is read
    // from the file), which would make `rgba` as large below.
    if (stride <= 0 || rect.w > kMaxBitmapEdge || rect.h > kMaxBitmapEdge ||
        static_cast<int64_t>(rect.w) * rect.h > kMaxBitmapPixels) {
        return false;
    }
    const int depth = bitsPerPixel(rect.w, stride, rect.nb_colors);
    // The depth is guessed from the palette and the row length; the row must really hold that
    // many bits per pixel of the row, or the last pixels of a row would be read past its end.
    if (static_cast<int64_t>(stride) * 8 < static_cast<int64_t>(rect.w) * depth) return false;
    const uint32_t mask = (1u << depth) - 1;
    cue->rgba.assign(static_cast<size_t>(rect.w) * rect.h, 0);
    for (int y = 0; y < rect.h; y++) {
        const uint8_t* row = rect.data[0] + static_cast<ptrdiff_t>(y) * stride;
        uint32_t* out = cue->rgba.data() + static_cast<size_t>(y) * rect.w;
        for (int x = 0; x < rect.w; x++) {
            uint32_t index;
            if (depth == 8) {
                index = row[x];
            } else {
                // Packed most significant bit first.
                const int bit = x * depth;
                index = (row[bit >> 3] >> (8 - depth - (bit & 7))) & mask;
            }
            out[x] = index < static_cast<uint32_t>(rect.nb_colors) ? palette[index] : 0;
        }
    }
    return true;
}

}  // namespace

SubtitleDecoder::SubtitleDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize,
                                 int frameWidth, int frameHeight)
    : canvasWidth_(frameWidth > 0 ? frameWidth : 0), canvasHeight_(frameHeight > 0 ? frameHeight : 0) {
    const AVCodec* codec = avcodec_find_decoder_by_name(decoderName.c_str());
    // The name comes from the file's MIME type; a decoder of another kind must not be opened in
    // its place (a build may hold decoders of every kind under any name).
    if (codec == nullptr || codec->type != AVMEDIA_TYPE_SUBTITLE) {
        throw std::runtime_error("No FFmpeg subtitle decoder named " + decoderName);
    }
    codec_ = avcodec_alloc_context3(codec);
    packet_ = av_packet_alloc();
    if (codec_ == nullptr || packet_ == nullptr) {
        avcodec_free_context(&codec_);
        av_packet_free(&packet_);
        throw std::runtime_error("Out of memory opening " + decoderName);
    }
    if (extradata != nullptr && extradataSize > 0) {
        codec_->extradata = static_cast<uint8_t*>(av_mallocz(static_cast<size_t>(extradataSize) + AV_INPUT_BUFFER_PADDING_SIZE));
        if (codec_->extradata == nullptr) {
            avcodec_free_context(&codec_);
            av_packet_free(&packet_);
            throw std::runtime_error("Out of memory opening " + decoderName);
        }
        memcpy(codec_->extradata, extradata, static_cast<size_t>(extradataSize));
        codec_->extradata_size = extradataSize;
    }
    if (avcodec_open2(codec_, codec, nullptr) < 0) {
        avcodec_free_context(&codec_);
        av_packet_free(&packet_);
        throw std::runtime_error("Could not open the FFmpeg subtitle decoder " + decoderName);
    }
    // The DVD subtitle decoder reads the frame size from its (textual) codec private data.
    if (canvasWidth_ <= 0 && codec_->width > 0 && codec_->height > 0) {
        canvasWidth_ = codec_->width;
        canvasHeight_ = codec_->height;
    }
}

SubtitleDecoder::~SubtitleDecoder() {
    avcodec_free_context(&codec_);
    av_packet_free(&packet_);
}

bool SubtitleDecoder::decode(const uint8_t* data, int size, std::vector<SubtitleCue>* out) {
    if (codec_ == nullptr || out == nullptr || data == nullptr || size <= 0) return false;
    av_packet_unref(packet_);
    if (av_new_packet(packet_, size) < 0) return false;
    memcpy(packet_->data, data, static_cast<size_t>(size));
    // The subtitle's own times are relative to the packet's; the packet itself is at zero.
    // Decoders of text formats read the times of a line from the packet's time base.
    packet_->pts = 0;
    packet_->dts = 0;
    packet_->duration = 0;
    packet_->time_base = AVRational{1, AV_TIME_BASE};
    // Subtitles are the one kind of frame FFmpeg still decodes with one call per packet.
    AVSubtitle subtitle{};
    int displayed = 0;
    const int result = avcodec_decode_subtitle2(codec_, &subtitle, &displayed, packet_);
    av_packet_unref(packet_);
    if (result < 0) return false;
    if (!displayed || subtitle.num_rects == 0) {
        avsubtitle_free(&subtitle);
        return true;  // this packet displays nothing
    }

    // The stream's times are in milliseconds from the packet's presentation time. A stream
    // that does not end its subtitles (PGS) leaves the end at the largest value: the picture
    // then stays until the stream's next one replaces it.
    const int64_t startUs = static_cast<int64_t>(subtitle.start_display_time) * 1000;
    int64_t duration = -1;
    if (subtitle.end_display_time != std::numeric_limits<unsigned>::max() &&
        static_cast<int64_t>(subtitle.end_display_time) * 1000 > startUs) {
        duration = static_cast<int64_t>(subtitle.end_display_time) * 1000 - startUs;
    }
    for (unsigned i = 0; i < subtitle.num_rects; i++) {
        const AVSubtitleRect& rect = *subtitle.rects[i];
        SubtitleCue cue;
        cue.startUs = startUs;
        cue.durationUs = duration;
        cue.canvasWidth = canvasWidth_;
        cue.canvasHeight = canvasHeight_;
        if (rect.type == SUBTITLE_BITMAP) {
            cue.x = rect.x;
            cue.y = rect.y;
            cue.width = rect.w;
            cue.height = rect.h;
            if (!expandBitmap(rect, &cue)) continue;
        } else {
            continue;  // text subtitles are decoded by Media3's own parsers
        }
        out->push_back(std::move(cue));
    }
    avsubtitle_free(&subtitle);
    return true;
}

}  // namespace ffmedia3
