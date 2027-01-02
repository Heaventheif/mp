#include "video_decoder.h"

#include <algorithm>
#include <memory>
#include <stdexcept>

#include "video/frame_registry.h"
#include "video/nal_stream.h"

extern "C" {
#include <libavutil/error.h>
}

namespace ffmedia3 {

namespace {

constexpr AVRational kMicroseconds{1, 1000000};
// Upper bound on frames buffered while retrying a packet. FFmpeg only reports EAGAIN when its
// (thread-count bounded) internal output queue is full, so this is never reached in practice.
constexpr size_t kMaxPendingFrames = 64;

// Frame data is reference counted by FFmpeg; this only frees the small wrapper and its reference.
void destroyVideoFrame(void** pointer) {
    VideoFrame* owned = static_cast<VideoFrame*>(*pointer);
    av_frame_free(&owned->frame);
    delete owned;
    *pointer = nullptr;
}

VideoFrame* videoFrameOf(int64_t handle) {
    return static_cast<VideoFrame*>(FrameRegistry::instance().resolve(handle));
}

}  // namespace

VideoDecoder::VideoDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize, int width,
                           int height, bool lowLatency, int signalledTransfer)
    : signalledTransfer_(signalledTransfer) {
    // Own frame table first: nothing below can fail after it that would leak it, and the
    // destructor is not run for a constructor that throws, so failConstruction() releases it.
    tableId_ = FrameRegistry::instance().acquireTable();
    if (tableId_ == 0) failConstruction("Too many open FFmpeg video decoders");
    const AVCodec* codec = avcodec_find_decoder_by_name(decoderName.c_str());
    // The name comes from the file's MIME type; a decoder of another kind must not be opened in
    // its place (a build may hold decoders of every kind under any name).
    if (codec == nullptr || codec->type != AVMEDIA_TYPE_VIDEO) {
        failConstruction("Unknown FFmpeg video decoder: " + decoderName);
    }
    codec_ = avcodec_alloc_context3(codec);
    frame_ = av_frame_alloc();
    packet_ = av_packet_alloc();
    if (codec_ == nullptr || frame_ == nullptr || packet_ == nullptr) {
        failConstruction("Out of memory allocating FFmpeg video decoder");
    }
    if (extradata != nullptr && extradataSize > 0) {
        codec_->extradata =
            static_cast<uint8_t*>(av_mallocz(static_cast<size_t>(extradataSize) + AV_INPUT_BUFFER_PADDING_SIZE));
        if (codec_->extradata == nullptr) failConstruction("Out of memory allocating extradata");
        memcpy(codec_->extradata, extradata, static_cast<size_t>(extradataSize));
        codec_->extradata_size = extradataSize;
    }
    // An avcC/hvcC extradata record makes FFmpeg expect length-prefixed packets; Annex B
    // parameter sets (or no extradata at all, as in elementary streams) make it expect Annex B
    // packets. Only in the latter case can packets need converting (see normalisePacket).
    if (decoderName == "h264" || decoderName == "hevc") {
        normaliseToAnnexb_ = extradata == nullptr || extradataSize <= 0 ||
                             ff_nal_starts_with_start_code(extradata, static_cast<size_t>(extradataSize));
    }
    codec_->width = width;
    codec_->height = height;
    codec_->pkt_timebase = kMicroseconds;
    // Frame threading keeps software decoding of inter-frame codecs fast on mobile SoCs; the
    // cost is a few frames of latency, which playback tolerates but thumbnailing does not.
    codec_->thread_count = lowLatency ? 1 : 0;
    codec_->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
    // Keep rendering through damaged frames (common in broadcast captures) instead of failing.
    codec_->flags |= AV_CODEC_FLAG_OUTPUT_CORRUPT;

    int result = avcodec_open2(codec_, codec, nullptr);
    if (result < 0) {
        char message[AV_ERROR_MAX_STRING_SIZE];
        av_strerror(result, message, sizeof(message));
        failConstruction("Failed to open FFmpeg video decoder " + decoderName + ": " + message);
    }
}

void VideoDecoder::failConstruction(const std::string& message) {
    avcodec_free_context(&codec_);
    av_frame_free(&frame_);
    av_packet_free(&packet_);
    FrameRegistry::instance().releaseTable(tableId_, &destroyVideoFrame);
    tableId_ = 0;
    throw std::runtime_error(message);
}

VideoDecoder::~VideoDecoder() {
    // Frames Java still holds (or never released) are reclaimed here. Release is idempotent, so
    // a late release from Java afterwards is a harmless no-op (its handle no longer resolves
    // once the decoder's table is gone).
    for (int64_t handle : outstandingFrames_) releaseFrame(handle);
    clearPendingFrames();
    if (tableId_ != 0) {
        // Destroys whatever the table still holds and makes every handle of this decoder stale.
        FrameRegistry::instance().releaseTable(tableId_, &destroyVideoFrame);
        tableId_ = 0;
    }
    if (codec_ != nullptr) avcodec_free_context(&codec_);
    if (frame_ != nullptr) av_frame_free(&frame_);
    if (packet_ != nullptr) av_packet_free(&packet_);
}

void VideoDecoder::clearPendingFrames() {
    for (AVFrame* pending : pendingFrames_) av_frame_free(&pending);
    pendingFrames_.clear();
}

int VideoDecoder::sendPacket(const uint8_t* data, int size, int64_t presentationTimeUs, bool endOfStream) {
    if (endOfStreamSent_) return 0;
    av_packet_unref(packet_);
    if (data != nullptr && size > 0) {
        normalisePacket(data, size);
        int result = av_new_packet(packet_, size);
        if (result < 0) return result;
        memcpy(packet_->data, data, static_cast<size_t>(size));
        packet_->dts = packet_->pts = presentationTimeUs;
    } else if (!endOfStream) {
        return 0;
    }
    if (endOfStream) endOfStreamSent_ = true;
    // Catching up: the renderer is past the packets still to be sent. Only what nothing else
    // refers to is skipped (and its loop filter); reference frames stay exact, so the frame the
    // renderer does show is decoded in full. FFmpeg reads these settings for every packet.
    const bool catchingUp =
        presentationTimeUs != AV_NOPTS_VALUE && presentationTimeUs < discardBeforeUs_.load(std::memory_order_relaxed);
    if (catchingUp != catchingUp_) {
        catchingUp_ = catchingUp;
        codec_->skip_frame = catchingUp ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
        codec_->skip_loop_filter = catchingUp ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    }
    int result = 0;
    while (true) {
        result = avcodec_send_packet(codec_, packet_);
        if (result != AVERROR(EAGAIN)) break;
        // FFmpeg has not accepted this packet because its output queue is full. Make room by
        // moving frames into the pending list and send the same packet again.
        if (pendingFrames_.size() >= kMaxPendingFrames) break;
        AVFrame* pending = av_frame_alloc();
        if (pending == nullptr) {
            result = AVERROR(ENOMEM);
            break;
        }
        int received = avcodec_receive_frame(codec_, pending);
        if (received < 0) {
            av_frame_free(&pending);
            if (received == AVERROR(EAGAIN)) continue;  // Room was made; retry the send.
            result = received;
            break;
        }
        pendingFrames_.push_back(pending);
    }
    av_packet_unref(packet_);
    return result;
}

void VideoDecoder::normalisePacket(const uint8_t*& data, int& size) {
    if (!normaliseToAnnexb_) return;
    if (packetFormat_ == kFormatUnknown) {
        // The detector's own conventions: 1..4 is a length prefix size, 0 is Annex B start
        // codes, -1 neither (probably damaged). Stored in this decoder's constants: a detected
        // Annex B never needs converting (checked once, no re-detection on every packet), and
        // damaged data stays kFormatUnknown so the next packet is detected again.
        const int detected = ff_nal_detect_length_size(data, static_cast<size_t>(size));
        if (detected == 0) {
            packetFormat_ = kFormatAnnexb;
            return;
        }
        if (detected < 0) {
            // Neither start codes nor a parseable length prefix: probably damaged data. Leave it
            // to FFmpeg to report the decode error, and decide again with the next packet (a
            // first packet that is damaged must not make every later one be sent unconverted).
            return;
        }
        packetFormat_ = detected;
    }
    if (packetFormat_ == kFormatAnnexb) return;
    const size_t bound = ff_nal_annexb_bound(static_cast<size_t>(size), packetFormat_);
    if (annexbBuffer_.size() < bound) annexbBuffer_.resize(bound);
    size_t outSize = 0;
    if (!ff_nal_to_annexb(data, static_cast<size_t>(size), packetFormat_, annexbBuffer_.data(), bound, &outSize)) {
        // Malformed mid-stream (the first packet parsed, this one does not): send it unchanged.
        return;
    }
    data = annexbBuffer_.data();
    size = static_cast<int>(outSize);
}

int64_t VideoDecoder::publishFrame(AVFrame* frame) {
    std::unique_ptr<VideoFrame> owned(new VideoFrame());
    owned->frame = frame;
    // Frame timestamps already use the packet time base (microseconds).
    owned->presentationTimeUs = frame->pts != AV_NOPTS_VALUE ? frame->pts : AV_NOPTS_VALUE;
    const int64_t handle = FrameRegistry::instance().acquire(tableId_, owned.get());
    if (handle == 0) return AVERROR(ENOMEM);
    // Forget handles that Java has released in the meantime.
    outstandingFrames_.erase(
        std::remove_if(outstandingFrames_.begin(), outstandingFrames_.end(),
                       [](int64_t stale) { return FrameRegistry::instance().resolve(stale) == nullptr; }),
        outstandingFrames_.end());
    outstandingFrames_.push_back(handle);
    (void) owned.release();
    return handle;
}

void VideoDecoder::setDiscardBefore(int64_t timeUs) {
    discardBeforeUs_.store(timeUs, std::memory_order_relaxed);
}

int64_t VideoDecoder::receiveFrame() {
    const int64_t discardBeforeUs = discardBeforeUs_.load(std::memory_order_relaxed);
    AVFrame* frame = nullptr;
    while (true) {
        if (!pendingFrames_.empty()) {
            frame = pendingFrames_.front();
            pendingFrames_.pop_front();
        } else {
            int result = avcodec_receive_frame(codec_, frame_);
            if (result == AVERROR(EAGAIN)) return 0;
            if (result < 0) return result;  // AVERROR_EOF or a decoding error.
            frame = av_frame_clone(frame_);
            av_frame_unref(frame_);
            if (frame == nullptr) return AVERROR(ENOMEM);
        }
        // A reference frame decoded while catching up is still complete: released right here,
        // it never takes a handle or a trip through the renderer.
        const int64_t pts = frame->best_effort_timestamp;
        if (discardBeforeUs == AV_NOPTS_VALUE || pts == AV_NOPTS_VALUE || pts >= discardBeforeUs) break;
        av_frame_free(&frame);
    }
    completeColorMetadata(frame);
    const int64_t handle = publishFrame(frame);
    if (handle < 0) av_frame_free(&frame);
    return handle;
}

void VideoDecoder::completeColorMetadata(AVFrame* frame) const {
    const bool hdr = signalledTransfer_ == AVCOL_TRC_SMPTE2084 || signalledTransfer_ == AVCOL_TRC_ARIB_STD_B67;
    if (hdr) {
        // HDR is only defined with BT.2020 primaries and a limited range.
        if (frame->color_primaries == AVCOL_PRI_UNSPECIFIED) frame->color_primaries = AVCOL_PRI_BT2020;
        if (frame->colorspace == AVCOL_SPC_UNSPECIFIED) frame->colorspace = AVCOL_SPC_BT2020_NCL;
        if (frame->color_range == AVCOL_RANGE_UNSPECIFIED) frame->color_range = AVCOL_RANGE_MPEG;
        if (frame->color_trc == AVCOL_TRC_UNSPECIFIED) {
            frame->color_trc = static_cast<AVColorTransferCharacteristic>(signalledTransfer_);
        }
    }
}

bool VideoDecoder::fillFrameInfo(int64_t handle, int64_t* out) {
    const VideoFrame* owned = videoFrameOf(handle);
    if (owned == nullptr) return false;
    const AVFrame* frame = owned->frame;
    out[kInfoWidth] = frame->width;
    out[kInfoHeight] = frame->height;
    out[kInfoCropLeft] = frame->crop_left;
    out[kInfoCropTop] = frame->crop_top;
    out[kInfoSarNum] = frame->sample_aspect_ratio.num;
    out[kInfoSarDen] = frame->sample_aspect_ratio.den;
    out[kInfoPixelFormat] = frame->format;
    out[kInfoColorRange] = frame->color_range;
    out[kInfoColorSpace] = frame->colorspace;
    out[kInfoColorPrimaries] = frame->color_primaries;
    out[kInfoColorTransfer] = frame->color_trc;
    out[kInfoPresentationTimeUs] =
        owned->presentationTimeUs != AV_NOPTS_VALUE ? owned->presentationTimeUs : frame->best_effort_timestamp;
    return true;
}

void VideoDecoder::releaseFrame(int64_t handle) {
    FrameRegistry::instance().release(handle, &destroyVideoFrame);
}

const AVFrame* VideoDecoder::frameOf(int64_t handle) {
    const VideoFrame* owned = videoFrameOf(handle);
    return owned == nullptr ? nullptr : owned->frame;
}

void VideoDecoder::flush() {
    clearPendingFrames();
    if (codec_ != nullptr) avcodec_flush_buffers(codec_);
    endOfStreamSent_ = false;
    // The renderer tells the decoder what may be skipped at its next rendering; until then
    // nothing of what was buffered before the flush (a seek lands earlier, as a rule) is.
    discardBeforeUs_.store(AV_NOPTS_VALUE, std::memory_order_relaxed);
    catchingUp_ = false;
    if (codec_ != nullptr) {
        codec_->skip_frame = AVDISCARD_DEFAULT;
        codec_->skip_loop_filter = AVDISCARD_DEFAULT;
    }
}

}  // namespace ffmedia3
