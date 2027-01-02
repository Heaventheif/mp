// FFmpeg video decoder producing reference-counted frames kept in native memory.
//
// Threading: all member functions except the static ones must be called from one thread at a
// time (the Kotlin decoder serialises them with its lock). The static frame functions are safe
// from any thread: frame handles are validated by the frame registry, so a stale handle (one
// that was already released, or a number Java never received) resolves to nothing instead of
// touching freed memory.
#pragma once

#include <atomic>
#include <cstdint>
#include <deque>
#include <string>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/frame.h>
}

namespace ffmedia3 {

// A decoded frame owned by the frame registry until its handle is released.
struct VideoFrame {
    AVFrame* frame = nullptr;
    int64_t presentationTimeUs = 0;
};

class VideoDecoder {
public:
    // Number of int64 values written by fillFrameInfo().
    static constexpr int kFrameInfoSize = 12;
    enum FrameInfoIndex {
        kInfoWidth = 0,
        kInfoHeight = 1,
        kInfoCropLeft = 2,
        kInfoCropTop = 3,
        kInfoSarNum = 4,
        kInfoSarDen = 5,
        kInfoPixelFormat = 6,
        kInfoColorRange = 7,
        kInfoColorSpace = 8,
        kInfoColorPrimaries = 9,
        kInfoColorTransfer = 10,
        kInfoPresentationTimeUs = 11,
    };

    // `decoderName` is an FFmpeg decoder name (e.g. "h264"). When `lowLatency` is set, frame
    // threading is disabled so the first frame is produced with minimal delay (used for
    // thumbnails). `signalledTransfer` is the transfer characteristic announced by the
    // container (an AVCOL_TRC_* value, or AVCOL_TRC_UNSPECIFIED): some decoders leave the colour
    // metadata of their frames unspecified, and for HDR content (PQ or HLG) the frames are then
    // completed with the BT.2020 defaults so that they are not displayed as SDR.
    // Throws std::runtime_error when the decoder cannot be opened.
    VideoDecoder(const std::string& decoderName, const uint8_t* extradata, int extradataSize, int width, int height,
                 bool lowLatency = false, int signalledTransfer = AVCOL_TRC_UNSPECIFIED);

    // Releases the decoder and every frame that was handed out but never released.
    ~VideoDecoder();

    VideoDecoder(const VideoDecoder&) = delete;
    VideoDecoder& operator=(const VideoDecoder&) = delete;

    // Sends one packet. Returns 0, a negative FFmpeg error, or AVERROR_EOF after end of stream.
    // A packet is never dropped: when FFmpeg's output queue is full (AVERROR(EAGAIN) from
    // avcodec_send_packet), frames are moved into an internal pending list and the same packet is
    // sent again. Dropping a packet would corrupt every stream with inter-frame dependencies.
    int sendPacket(const uint8_t* data, int size, int64_t presentationTimeUs, bool endOfStream);

    // Tells the decoder that frames shown before `timeUs` are not wanted: the renderer is past
    // them, catching up after a seek or a stall, and would drop them. Until a packet at or after
    // that time is sent, FFmpeg spares the work on the packets before it (the frames no other
    // frame refers to, and their loop filter), and the frames it still decodes are released here
    // instead of being handed out. Frames that others refer to are decoded in full, so the
    // picture shown at `timeUs` is exact. `AV_NOPTS_VALUE` (the initial value) keeps every frame.
    // Safe from any thread.
    void setDiscardBefore(int64_t timeUs);

    // Returns a new frame handle, 0 when more input is needed, AVERROR_EOF at end of stream, or
    // another negative FFmpeg error (AVERROR(ENOMEM) when no frame handle is available).
    int64_t receiveFrame();

    // Writes {width, height, cropLeft, cropTop, sarNum, sarDen, pixelFormat, colorRange,
    // colorSpace, colorPrimaries, colorTransfer, presentationTimeUs} for a frame handle.
    // Returns false (and leaves `out` untouched) when the handle is not a live frame.
    static bool fillFrameInfo(int64_t handle, int64_t* out);

    // Frees the frame of a handle returned by receiveFrame(). Repeated releases of the same
    // handle, or releases of handles that were never issued, do nothing. Safe from any thread.
    static void releaseFrame(int64_t handle);

    // Accesses the AVFrame of a live frame handle (not owned by the caller), or nullptr for a
    // stale handle.
    static const AVFrame* frameOf(int64_t handle);

    // Discards all buffered input and output. Frames already handed out stay valid until they
    // are released.
    void flush();

private:
    int64_t publishFrame(AVFrame* frame);
    void completeColorMetadata(AVFrame* frame) const;
    void clearPendingFrames();
    // Detects the packet format of the first packet and, from then on, rewrites length-prefixed
    // packets (see the members below), making `data`/`size` point at the converted copy. Packets
    // that are already Annex B, or that cannot be parsed (damaged data), are left unchanged for
    // FFmpeg to report.
    void normalisePacket(const uint8_t*& data, int& size);
    // Aborts the constructor: releases what was allocated so far (the frame table included) and
    // throws `message`. The destructor does not run for an object whose constructor throws.
    [[noreturn]] void failConstruction(const std::string& message);

    AVCodecContext* codec_ = nullptr;
    AVFrame* frame_ = nullptr;
    AVPacket* packet_ = nullptr;
    bool endOfStreamSent_ = false;
    // Frames before this time are not handed out (see setDiscardBefore); set by the renderer
    // while the decode thread works, hence atomic.
    std::atomic<int64_t> discardBeforeUs_{AV_NOPTS_VALUE};
    // Whether the codec is currently sparing work on non-reference frames.
    bool catchingUp_ = false;
    int signalledTransfer_ = AVCOL_TRC_UNSPECIFIED;
    // Frames received while retrying a packet that FFmpeg could not accept yet.
    std::deque<AVFrame*> pendingFrames_;
    // Handles handed out and not released yet; reclaimed by the destructor.
    std::vector<int64_t> outstandingFrames_;
    // This decoder's frame table in the process-wide FrameRegistry; 0 until constructed.
    int tableId_ = 0;

    // H.264/HEVC packet format normalisation. FFmpeg derives the expected packet format from the
    // extradata (an avcC/hvcC record means length-prefixed packets, Annex B parameter sets mean
    // Annex B packets), but containers do not keep extradata and samples in sync: Media3's
    // Matroska extractor emits Annex B initialization data with length-prefixed samples. When the
    // extradata is Annex B (or absent), packets are therefore converted to Annex B before they
    // reach FFmpeg. The packet format is detected once from the first packet that has one
    // (a damaged first packet is detected again with the next) and stays fixed for the decoder's
    // lifetime (a decoder is only reused for streams of the same flavour).
    //
    // kFormatUnknown: not detected yet; kFormatAnnexb: packets already use start codes; 1..4:
    // the length prefix size of a length-prefixed stream.
    static constexpr int kFormatUnknown = -2;
    static constexpr int kFormatAnnexb = -1;
    bool normaliseToAnnexb_ = false;  // set for H.264/HEVC with Annex B or absent extradata
    int packetFormat_ = kFormatUnknown;
    std::vector<uint8_t> annexbBuffer_;  // scratch for converted packets
};

}  // namespace ffmedia3
