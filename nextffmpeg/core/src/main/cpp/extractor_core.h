// Demuxing core for the Media3 extractor: a thin object-oriented layer over
// libavformat with no JNI, so it can be tested on the host. The JNI adapter
// in extractor_jni.cpp supplies the AVIOContext and reads the results.
#pragma once

#include <cstdint>
#include <string>
#include <utility>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/dict.h>
}

namespace nextffmpeg::extractor {

// Results of the calls that can need a repositioned input.
constexpr int kResultOk = 0;
// The caller's read or seek callback reported that the input has to be
// repositioned first. The adapter checks its own flag to tell this apart from
// a real error; the core only sees an I/O error.
constexpr int kResultSeekNeeded = 1;
constexpr int kResultEndOfInput = 2;
constexpr int kResultError = -1;

enum class StreamKind { Video, Audio, Subtitle, Other };

struct TrackInfo {
    int streamIndex = 0;
    StreamKind kind = StreamKind::Other;
    std::string codecName;  // FFmpeg decoder name, such as "h264" or "pcm_s16be"
    std::vector<uint8_t> extradata;
    int width = 0;
    int height = 0;
    int sampleRate = 0;
    int channels = 0;
    int64_t bitRate = 0;
    int profile = 0;
    int level = 0;
    AVRational timeBase{0, 1};
    int64_t durationUs = -1;
    std::string language;
    std::string title;
    int rotation = 0;
    AVRational frameRate{0, 1};
    AVRational sampleAspectRatio{0, 1};
    int colorPrimaries = 0;
    int colorSpace = 0;
    int colorTransfer = 0;
    int colorRange = 0;
    int initialPadding = 0;
    int disposition = 0;
    std::string channelLayout;
    std::string sampleFormat;
    std::string pixelFormat;
    int bitsPerCodedSample = 0;
    uint32_t codecTag = 0;
    // Samples to drop at the start and end of the stream (AV_PKT_DATA_SKIP_SAMPLES
    // on its first packet: AAC priming in MP4, MP3 encoder delay).
    int encoderDelay = 0;
    int encoderPadding = 0;
};

struct PacketInfo {
    int streamIndex = -1;
    int64_t timeUs = 0;
    int64_t durationUs = 0;
    bool keyFrame = false;
    const uint8_t* data = nullptr;
    int size = 0;
};

// One open input. The caller owns the AVIOContext; the Demuxer never frees
// it. Every method is called from one thread (Media3's loading thread).
class Demuxer {
public:
    Demuxer();
    ~Demuxer();

    Demuxer(const Demuxer&) = delete;
    Demuxer& operator=(const Demuxer&) = delete;

    // Probes the format of the data on pb and rewinds pb to where it was.
    // Returns the demuxer name ("matroska", "h264", ...), or an empty string
    // when nothing in this build recognizes the data.
    static std::string Probe(AVIOContext* pb, const char* fileName);

    // avformat_open_input followed by avformat_find_stream_info. An empty
    // formatName probes; otherwise it names a demuxer. interrupt is installed
    // on the format context so FFmpeg stops when the loading thread is
    // cancelled. Returns kResultError and leaves the demuxer closed when
    // either step fails.
    int Open(AVIOContext* pb, const std::string& formatName, const char* fileName,
             const std::vector<std::pair<std::string, std::string>>& options,
             AVIOInterruptCB interrupt);
    void Close();
    bool IsOpen() const { return format_ != nullptr; }

    // Swaps in a new AVIOContext after the input was repositioned. The old
    // context is released here; the new one belongs to the caller.
    void ReplaceIo(AVIOContext* pb);

    // Reads the next packet of a published track into packet(). Returns
    // kResultEndOfInput at the end of the file and kResultError on failure.
    int ReadPacket();
    const PacketInfo& packet() const { return packetInfo_; }

    // Seeks to the key frame at or before timeUs. Returns kResultError when
    // the demuxer cannot seek.
    int SeekTo(int64_t timeUs);

    int64_t DurationUs() const;
    // Whether the format can seek: it needs a seek entry point or a generic
    // packet index, and must not forbid byte seeks. The caller still needs a
    // known input length for the byte positions to make sense.
    bool IsSeekable() const;
    // Timestamp shift applied to every packet: the negative part of the
    // earliest stream start time (edit lists in MP4 start AAC before zero).
    // Packets are reported as raw time minus this value, so they start at 0.
    int64_t TimestampOffsetUs() const { return timestampOffsetUs_; }
    const std::vector<TrackInfo>& tracks() const { return tracks_; }
    const std::string& formatName() const { return formatName_; }

private:
    int64_t PacketTimeUs(const AVPacket* pkt, const AVStream* stream);
    void ResetTimestamps();
    void ClearPreroll();

    AVFormatContext* format_ = nullptr;
    AVPacket* packet_ = nullptr;
    PacketInfo packetInfo_;
    std::vector<TrackInfo> tracks_;
    std::string formatName_;
    // Stream index -> last emitted time and duration, for packets without a
    // timestamp (some raw demuxers and broken containers).
    std::vector<int64_t> lastTimeUs_;
    std::vector<int64_t> lastDurationUs_;
    int64_t timestampOffsetUs_ = 0;
    // Packets read while looking for the first packet of each track. They are
    // emitted before anything else, so nothing is read twice.
    std::vector<AVPacket*> preroll_;
};

// Formats extradata as a string array for the JNI adapter. The layout is
// documented in FfmpegExtractor.parseTrack.
std::vector<std::string> TrackToStrings(const TrackInfo& track);

// Rotation in degrees (0, 90, 180, 270) of a stream's display matrix.
int RotationOfStream(const AVStream* stream);

}  // namespace nextffmpeg::extractor
