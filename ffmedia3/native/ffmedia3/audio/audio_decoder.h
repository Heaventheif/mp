// FFmpeg audio decoder producing interleaved 16-bit PCM.
#pragma once

#include <cstdint>
#include <deque>
#include <memory>
#include <string>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libswresample/swresample.h>
}

namespace ffmedia3 {

// FFmpeg objects held by value: whatever a constructor or method has acquired is released when
// the object goes away, also when the constructor throws (the destructor does not run then, but
// the already-constructed members are destroyed).
struct AvCodecContextDeleter {
    void operator()(AVCodecContext* pointer) const { avcodec_free_context(&pointer); }
};
struct AvFrameDeleter {
    void operator()(AVFrame* pointer) const { av_frame_free(&pointer); }
};
struct AvPacketDeleter {
    void operator()(AVPacket* pointer) const { av_packet_free(&pointer); }
};
using AvCodecContextPtr = std::unique_ptr<AVCodecContext, AvCodecContextDeleter>;
using AvFramePtr = std::unique_ptr<AVFrame, AvFrameDeleter>;
using AvPacketPtr = std::unique_ptr<AVPacket, AvPacketDeleter>;

class AudioDecoder {
public:
    // FFmpeg error codes are negative; AVERROR_EAGAIN (-11) means the caller must drain output.
    static constexpr int kErrorAgain = -11;

    // Sample format of the PCM handed out: interleaved 16-bit integers, or 32-bit floats
    // (which carry 24-bit and 32-bit sources such as FLAC, TrueHD or DTS-HD losslessly enough
    // for every AudioTrack that supports float output).
    enum class PcmOutput { kInt16 = 0, kFloat = 1 };

    struct Frame {
        std::vector<uint8_t> pcm;
        int64_t presentationTimeUs;
        int sampleRate;
        int channels;
        bool endOfStream;
        int bytesPerSample = 2;  // 2 for kInt16, 4 for kFloat
    };

    // `decoderName` is an FFmpeg decoder name (e.g. "vorbis"). Throws std::runtime_error when the
    // decoder does not exist or cannot be opened.
    // `blockAlign` is required by some decoders (WMA); 0 when unknown.
    // `output` selects 16-bit integer or 32-bit float PCM.
    AudioDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize, int sampleRate,
                 int channels, int blockAlign = 0, PcmOutput output = PcmOutput::kInt16);
    ~AudioDecoder();

    AudioDecoder(const AudioDecoder&) = delete;
    AudioDecoder& operator=(const AudioDecoder&) = delete;

    // Sends one packet. `data` may be null with size 0 and endOfStream=true to flush; called
    // again after the flush, it only decodes further output.
    // Returns 0, kErrorAgain when the output queue is full (drain it and send the packet again),
    // or a negative FFmpeg error.
    int sendPacket(const uint8_t* data, int size, int64_t presentationTimeUs, bool endOfStream);

    // Returns true when a decoded frame is available.
    bool hasFrame() const { return !frames_.empty(); }

    // Hands out the oldest frame (invalidated by the next receive call).
    const Frame& peekFrame() const { return frames_.front(); }

    // Takes the oldest frame out of the queue, moving its PCM.
    Frame takeFrame() {
        Frame frame = std::move(frames_.front());
        frames_.pop_front();
        return frame;
    }

    void popFrame() { frames_.pop_front(); }

    // Discards all buffered input and output.
    void flush();

    // Bytes per sample of the PCM handed out: 2 (16-bit) or 4 (float).
    int bytesPerSample() const;

private:
    // (Re)opens the FFmpeg codec with the constructor's parameters using `decoderName`.
    void openCodec(const std::string& decoderName);
    // MPEG audio carries its layer in every frame header; Media3 reports all layers as
    // audio/mpeg, so the decoder is switched once the first header has been seen.
    void detectMpegAudioLayer(const uint8_t* data, int size);
    void drainDecoder();
    void configureResampler(const AVFrame* frame);

    std::vector<uint8_t> extradata_;
    std::string decoderName_;
    int sampleRate_ = 0;
    int channels_ = 0;
    int blockAlign_ = 0;
    bool firstPacketSeen_ = false;

    AvCodecContextPtr codec_;
    AvFramePtr frame_;
    AvPacketPtr packet_;
    SwrContext* resampler_ = nullptr;  // freed by the destructor; see drainDecoder()
    const bool floatOutput_ = false;
    std::deque<Frame> frames_;
    int resamplerRate_ = 0;
    int resamplerChannels_ = 0;
    // The input the resampler was configured with; it is reconfigured when a frame's sample
    // format or channel layout changes as well, not only on a new rate or channel count
    // (uninitialised by the destructor; see configureResampler).
    AVSampleFormat resamplerFormat_ = AV_SAMPLE_FMT_NONE;
    AVChannelLayout resamplerLayout_{};
    int64_t fallbackPtsUs_ = 0;
    bool endOfStreamSent_ = false;
    bool endOfStreamQueued_ = false;
};

}  // namespace ffmedia3
