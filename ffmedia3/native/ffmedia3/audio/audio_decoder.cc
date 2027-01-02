#include "audio_decoder.h"

#include <stdexcept>

extern "C" {
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/samplefmt.h>
}

namespace ffmedia3 {
namespace {

// Upper bound on PCM frames buffered per decoder; each frame is typically 1024-4608 samples.
constexpr size_t kMaxQueuedFrames = 64;

constexpr AVRational kMicroseconds{1, 1000000};

}  // namespace

AudioDecoder::AudioDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize,
                           int sampleRate, int channels, int blockAlign, PcmOutput output)
    : floatOutput_(output == PcmOutput::kFloat) {
    if (extradata != nullptr && extradataSize > 0) {
        extradata_.assign(extradata, extradata + extradataSize);
    }
    decoderName_ = decoderName;
    sampleRate_ = sampleRate;
    channels_ = channels;
    blockAlign_ = blockAlign;
    frame_.reset(av_frame_alloc());
    packet_.reset(av_packet_alloc());
    if (frame_ == nullptr || packet_ == nullptr) {
        throw std::runtime_error("Out of memory allocating FFmpeg audio decoder");
    }
    openCodec(decoderName);
}

void AudioDecoder::openCodec(const std::string& decoderName) {
    const AVCodec* codec = avcodec_find_decoder_by_name(decoderName.c_str());
    // The name comes from the file's MIME type or from the code; a decoder of another kind must
    // not be opened in its place (a build may hold decoders of every kind under any name).
    if (codec == nullptr || codec->type != AVMEDIA_TYPE_AUDIO) {
        throw std::runtime_error("Unknown FFmpeg audio decoder: " + decoderName);
    }
    codec_.reset(avcodec_alloc_context3(codec));
    if (codec_ == nullptr) {
        throw std::runtime_error("Out of memory allocating FFmpeg audio decoder");
    }
    if (!extradata_.empty()) {
        // FFmpeg requires extradata to be padded with AV_INPUT_BUFFER_PADDING_SIZE zero bytes.
        codec_->extradata = static_cast<uint8_t*>(av_mallocz(extradata_.size() + AV_INPUT_BUFFER_PADDING_SIZE));
        if (codec_->extradata == nullptr) {
            // codec_ is released by its unique_ptr when this constructor/attempt unwinds.
            throw std::runtime_error("Out of memory allocating extradata");
        }
        memcpy(codec_->extradata, extradata_.data(), extradata_.size());
        codec_->extradata_size = static_cast<int>(extradata_.size());
    }
    codec_->sample_rate = sampleRate_;
    if (channels_ > 0) {
        av_channel_layout_default(&codec_->ch_layout, channels_);
    }
    codec_->block_align = blockAlign_;
    codec_->request_sample_fmt = floatOutput_ ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16;
    // Packet timestamps are supplied in microseconds.
    codec_->pkt_timebase = kMicroseconds;

    int result = avcodec_open2(codec_.get(), codec, nullptr);
    if (result < 0) {
        codec_.reset();
        char message[AV_ERROR_MAX_STRING_SIZE];
        av_strerror(result, message, sizeof(message));
        throw std::runtime_error("Failed to open FFmpeg audio decoder " + decoderName + ": " + message);
    }
}

void AudioDecoder::detectMpegAudioLayer(const uint8_t* data, int size) {
    firstPacketSeen_ = true;
    if (decoderName_ != "mp3float" || size < 4 || data[0] != 0xFF || (data[1] & 0xE0) != 0xE0) return;
    const int layerBits = (data[1] >> 1) & 0x3;  // 01 = Layer III, 10 = Layer II, 11 = Layer I
    const char* replacement = layerBits == 0x2 ? "mp2float" : layerBits == 0x3 ? "mp1float" : nullptr;
    if (replacement == nullptr) return;
    codec_.reset();
    frames_.clear();
    try {
        openCodec(replacement);
        decoderName_ = replacement;
    } catch (const std::exception&) {
        // Keep the original decoder; the error surfaces on decode. Should even that fail, the
        // decoder stays closed and reports an error from every further call instead of
        // dereferencing nothing.
        try {
            openCodec("mp3float");
        } catch (const std::exception&) {
            codec_.reset();
        }
    }
}

AudioDecoder::~AudioDecoder() {
    // codec_, frame_ and packet_ are unique_ptrs; the resampler and the input layout it was
    // configured with are released by hand.
    if (resampler_ != nullptr) swr_free(&resampler_);
    av_channel_layout_uninit(&resamplerLayout_);
}

int AudioDecoder::sendPacket(const uint8_t* data, int size, int64_t presentationTimeUs, bool endOfStream) {
    if (codec_ == nullptr) return AVERROR(EIO);
    if (frames_.size() >= kMaxQueuedFrames) return AVERROR(EAGAIN);
    // Once the input has ended, the decoder only produces more output when asked: every further
    // call decodes what is left into the queue (AVERROR_EOF is queued when nothing is).
    if (endOfStreamSent_) {
        drainDecoder();
        return 0;
    }

    av_packet_unref(packet_.get());
    if (data != nullptr && size > 0) {
        if (!firstPacketSeen_) detectMpegAudioLayer(data, size);
        int result = av_new_packet(packet_.get(), size);
        if (result < 0) return result;
        memcpy(packet_->data, data, static_cast<size_t>(size));
        packet_->dts = packet_->pts = presentationTimeUs;
    } else if (!endOfStream) {
        return 0;
    }
    if (endOfStream) endOfStreamSent_ = true;

    int result = avcodec_send_packet(codec_.get(), packet_.get());
    if (result == AVERROR(EAGAIN)) {
        // FFmpeg has not accepted the packet because output of earlier packets is still waiting
        // in the decoder (the queue was full when it was decoded). Decode that output into the
        // queue, then send the same packet again.
        drainDecoder();
        if (frames_.size() < kMaxQueuedFrames) result = avcodec_send_packet(codec_.get(), packet_.get());
    }
    av_packet_unref(packet_.get());
    if (result < 0 && result != AVERROR_EOF) return result;
    drainDecoder();
    return 0;
}

void AudioDecoder::drainDecoder() {
    if (endOfStreamQueued_ || codec_ == nullptr) return;
    while (frames_.size() < kMaxQueuedFrames) {
        int result = avcodec_receive_frame(codec_.get(), frame_.get());
        if (result == AVERROR(EAGAIN)) return;
        if (result == AVERROR_EOF) {
            Frame end{{}, fallbackPtsUs_, resamplerRate_, resamplerChannels_, true, bytesPerSample()};
            frames_.push_back(std::move(end));
            endOfStreamQueued_ = true;
            return;
        }
        if (result < 0) return;

        configureResampler(frame_.get());
        if (resampler_ == nullptr) {
            av_frame_unref(frame_.get());
            continue;
        }

        int outSamples = swr_get_out_samples(resampler_, frame_->nb_samples);
        if (outSamples < 0) {
            av_frame_unref(frame_.get());
            continue;
        }
        std::vector<uint8_t> pcm(static_cast<size_t>(outSamples) * resamplerChannels_ * bytesPerSample());
        uint8_t* outPtr[1] = {pcm.data()};
        int converted =
            swr_convert(resampler_, outPtr, outSamples, const_cast<const uint8_t**>(frame_->extended_data),
                        frame_->nb_samples);
        // Decoders copy the packet timestamp to the frame; frames without one continue the
        // timeline of the previous frame.
        int64_t pts = frame_->pts != AV_NOPTS_VALUE ? frame_->pts : fallbackPtsUs_;
        av_frame_unref(frame_.get());
        if (converted < 0) continue;
        pcm.resize(static_cast<size_t>(converted) * resamplerChannels_ * bytesPerSample());
        frames_.push_back(Frame{std::move(pcm), pts, resamplerRate_, resamplerChannels_, false, bytesPerSample()});
        fallbackPtsUs_ = pts + converted * 1000000LL / resamplerRate_;
    }
}

void AudioDecoder::configureResampler(const AVFrame* frame) {
    int rate = frame->sample_rate > 0 ? frame->sample_rate : codec_->sample_rate;
    int channels = frame->ch_layout.nb_channels;
    if (rate <= 0 || channels <= 0) return;
    // The resampler may only be reused when the input is the same in every respect the
    // conversion reads: the rate and the channel count alone do not say that. A stream whose
    // sample format changes mid-stream (planar to packed, say) or whose layout changes while
    // the count stays (5.1(side) to 5.1(back)) would be converted with the old settings.
    if (resampler_ != nullptr && rate == resamplerRate_ && channels == resamplerChannels_ &&
        static_cast<AVSampleFormat>(frame->format) == resamplerFormat_ &&
        av_channel_layout_compare(&frame->ch_layout, &resamplerLayout_) == 0) {
        return;
    }
    if (resampler_ != nullptr) swr_free(&resampler_);
    AVChannelLayout outLayout{};
    av_channel_layout_default(&outLayout, channels);
    SwrContext* resampler = nullptr;
    int result = swr_alloc_set_opts2(&resampler, &outLayout, floatOutput_ ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16,
                                     rate, &frame->ch_layout, static_cast<AVSampleFormat>(frame->format),
                                     frame->sample_rate, 0, nullptr);
    if (result < 0 || resampler == nullptr) return;
    result = swr_init(resampler);
    if (result < 0) {
        swr_free(&resampler);
        return;
    }
    resampler_ = resampler;
    resamplerRate_ = rate;
    resamplerChannels_ = channels;
    resamplerFormat_ = static_cast<AVSampleFormat>(frame->format);
    av_channel_layout_uninit(&resamplerLayout_);
    av_channel_layout_copy(&resamplerLayout_, &frame->ch_layout);
}

int AudioDecoder::bytesPerSample() const { return floatOutput_ ? 4 : 2; }

void AudioDecoder::flush() {
    firstPacketSeen_ = decoderName_ != "mp3float";
    if (codec_ != nullptr) avcodec_flush_buffers(codec_.get());
    if (resampler_ != nullptr) {
        // Re-initialising drops samples the resampler still holds back.
        swr_close(resampler_);
        if (swr_init(resampler_) < 0) {
            swr_free(&resampler_);
            resamplerRate_ = 0;
            resamplerChannels_ = 0;
            resamplerFormat_ = AV_SAMPLE_FMT_NONE;
            av_channel_layout_uninit(&resamplerLayout_);
        }
    }
    frames_.clear();
    fallbackPtsUs_ = 0;
    endOfStreamSent_ = false;
    endOfStreamQueued_ = false;
}

}  // namespace ffmedia3
