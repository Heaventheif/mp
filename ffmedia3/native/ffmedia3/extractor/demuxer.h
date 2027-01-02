// libavformat-based demuxer reading through an abstract byte source.
//
// The byte source only needs to support forward reads plus a best-effort seek: when a seek
// fails (the source cannot move backwards), the demuxer remembers the target position so the
// owner can re-open the source there and resume with seekAtPosition().
#pragma once

#include <cstdint>
#include <deque>
#include <memory>
#include <string>
#include <utility>
#include <vector>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/bsf.h>
}

namespace ffmedia3 {

class ByteReader {
public:
    virtual ~ByteReader() = default;

    // Reads up to `size` bytes. Returns the number of bytes read or a negative AVERROR value
    // (AVERROR_EOF at the end of the input).
    virtual int read(uint8_t* buffer, int size) = 0;

    // Repositions to an absolute byte offset. Returns the offset or a negative AVERROR value when
    // the source cannot reach it.
    virtual int64_t seek(int64_t position) = 0;

    // Total length in bytes, or a negative AVERROR value when unknown.
    virtual int64_t size() = 0;
};

// A file attached to the container (a font, a picture, ...): Matroska attachments.
struct AttachmentInfo {
    // File name from the container, e.g. "Arial.ttf"; empty when the container has none.
    std::string fileName;
    // MIME type from the container, e.g. "application/x-truetype-font", or `image/jpeg` for cover
    // art, whose type the container rarely names.
    std::string mimeType;
    // The file's bytes; empty until the packet carrying the attachment has been read.
    std::vector<uint8_t> data;
    // True once `data` holds the complete file.
    bool complete = false;
    // True when the file is larger than the demuxer keeps (see Demuxer): its bytes are not
    // collected, so `data` stays empty and `complete` never becomes true.
    bool refused = false;
    // True for fonts (`font/*` and `application/x-truetype-font` style types).
    bool isFont = false;
};

// A chapter of the container, with its title and its extent in microseconds.
struct ChapterInfo {
    std::string title;
    int64_t startUs = 0;
    int64_t endUs = -1;  // unknown
};

struct TrackInfo {
    enum Type { kAudio = 0, kVideo = 1, kSubtitle = 2, kOther = 3, kAttachment = 4 };

    Type type = kOther;
    // Media3 MIME type; empty when the track is not exposed to Media3.
    std::string mimeType;
    std::string codecName;
    // RFC 6381 codecs string (profile and level) for H.264 and HEVC, empty otherwise. Media3 uses
    // it to tell whether a platform decoder supports the exact profile and level, which decides
    // whether the software renderer is needed (HEVC Main 10 on devices without such a decoder).
    std::string codecs;
    std::string language;
    std::string title;
    // Codec specific data in the layout Media3 expects (Annex-B for H.264/HEVC coming from
    // length-prefixed containers; "format line\nheader" for SSA).
    std::vector<uint8_t> extradata;
    int width = 0;
    int height = 0;
    int64_t fpsNum = 0;
    int64_t fpsDen = 0;
    int sarNum = 0;
    int sarDen = 0;
    int rotationDegrees = 0;
    int64_t bitRate = 0;
    int sampleRate = 0;
    int channels = 0;
    // Media3 C.ENCODING_PCM_* value for `audio/raw`, otherwise -1.
    int pcmEncoding = -1;
    // Frame size in bytes for codecs that need it (WMA, ADPCM).
    int blockAlign = 0;
    int colorRange = 0;
    int colorSpace = 0;
    int colorPrimaries = 0;
    int colorTransfer = 0;
    int streamIndex = -1;
    // Where the track's timestamps start, in microseconds from the start of the file (0 for most
    // files; a transport stream cut from a broadcast may start later). A time "n seconds into
    // this track" is this plus n seconds. -1 when the file does not say.
    int64_t startTimeUs = -1;
};

class Demuxer {
public:
    // Minimum probing confidence (0-100) required to claim an input.
    static constexpr int kMinProbeScore = 25;

    // Returns the short name of a demuxer that recognises the bytes, or an empty string.
    static std::string probe(const uint8_t* data, int size);

    // The reader is not owned and must outlive the demuxer.
    explicit Demuxer(ByteReader* reader);
    ~Demuxer();

    Demuxer(const Demuxer&) = delete;
    Demuxer& operator=(const Demuxer&) = delete;

    // Opens the container and reads stream information. Returns 0 or a negative AVERROR value.
    int open();

    int trackCount() const { return static_cast<int>(tracks_.size()); }
    const TrackInfo& track(int index) const { return tracks_[index]; }

    // Whether the track should be exposed to Media3 (decodable and of a known kind).
    bool isTrackExposed(int index) const { return !tracks_[index].mimeType.empty(); }

    int64_t durationUs() const { return durationUs_; }
    bool isSeekable() const { return seekable_; }
    int64_t bitRate() const { return bitRate_; }
    // "<short name>|<long name>" of the container.
    std::string containerName() const;
    std::vector<std::pair<std::string, std::string>> metadata() const;

    // Chapters of the container in container order (titles may be empty).
    const std::vector<ChapterInfo>& chapters() const { return chapters_; }

    // Files attached to the container. Matroska hands the whole file out with the stream
    // information, so its attachments are complete right after open(); a demuxer that streams
    // them completes them through readPacket().
    const std::vector<AttachmentInfo>& attachments() const { return attachments_; }

    // Reads the next packet of an exposed track. Returns 0 and sets `outPacket` to a packet that
    // stays valid until the next call, AVERROR_EOF at the end, or another negative AVERROR value.
    // A returned packet carries the *track* index in stream_index and microsecond timestamps.
    int readPacket(const AVPacket** outPacket);

    // Reads the next packet as readPacket() does and moves it into the blank `out`, which then
    // owns the data: no copy is needed to hand it across JNI. Same return values.
    int takePacket(AVPacket* out);

    // Seeks so that reading continues at `timeUs`: the packets of the other tracks from the
    // landing position on, and for video the key frame shown at or just before `timeUs` (the one
    // the frame at `timeUs` is predicted from), so that decoding from there is correct. Formats
    // without an index (MPEG-TS and MPEG-PS) land at the first packet whose decode time is at or
    // after a target, which is past that key frame; the demuxer then lands earlier, by doubling
    // steps, until the key frame is in reach. A format that marks no key frames is delivered
    // from the landing position as it is.
    // Returns the byte position the demuxer read from, or -1 when the source could not be
    // repositioned (the desired position is then available from pendingSeekPosition()).
    int64_t seekToTime(int64_t timeUs);

    // Target position of the last failed seekToTime(), or -1.
    int64_t pendingSeekPosition() const { return pendingSeekPosition_; }

    // Continues a seek after the owner repositioned the source to `position` (the value returned
    // by seekToTime()). Returns 0 or a negative AVERROR value.
    int seekAtPosition(int64_t position, int64_t timeUs);

    // For thumbnailing; only valid while the demuxer is open.
    AVFormatContext* formatContext() const { return formatContext_; }

private:
    static int readPacketCallback(void* opaque, uint8_t* buffer, int size);
    static int64_t seekCallback(void* opaque, int64_t offset, int whence);

    void toMicroseconds(AVPacket* packet) const;
    // Timestamps in microseconds and the track index in place of the stream index.
    void publish(AVPacket* packet) const;
    void buildTracks();
    void buildChapters();
    int createBitstreamFilters();
    // Forgets what the bitstream filters hold (packets from before a seek).
    void flushBitstreamFilters();
    // At the end of the input, tells the filters there is no more input and hands out what they
    // still return. Sets `outPacket` and returns 0, or returns AVERROR_EOF when nothing is left.
    int drainBitstreamFilters(const AVPacket** outPacket);
    // An attachment is complete once a packet of any other stream follows its own.
    void completePendingAttachment();
    // What every seek starts from: no filtered output of the previous position, no queued
    // packets of an earlier landing, no pending seek.
    void resetAfterSeek();

    // The first exposed video track's stream, or -1.
    int videoStreamIndex() const;
    // The last time a seek may land on: shortly before the end of the timeline, which starts at
    // startTimeUs_ (see Demuxer::landingLimitUs in the .cc); `timeUs` for an unknown duration.
    int64_t landingLimitUs(int64_t timeUs) const;
    // Lands at the first packet whose decode time is at or after `timeUs`: the position libavformat
    // seeks to. Returns the byte position, or -1 (the source could not be repositioned).
    int64_t landAt(int64_t timeUs);
    // Reads on from a landing at or before `timeUs` up to the video key frame shown at or before
    // `timeUs`, keeping the packets of the other tracks read on the way in queuedPackets_ and the
    // key frame behind them. Returns true when the key frame was found; false when the first key
    // frame after the landing is shown later than `timeUs` (or there is none): the landing is
    // then too late for an aligned start.
    bool queueFromVideoKeyFrame(int64_t timeUs);
    void clearQueuedPackets();


    ByteReader* reader_;
    AVFormatContext* formatContext_ = nullptr;
    AVIOContext* avio_ = nullptr;
    uint8_t* avioBuffer_ = nullptr;
    AVPacket* packet_ = nullptr;
    AVPacket* filteredPacket_ = nullptr;
    // A packet its filter refused with EAGAIN (it still holds the previous one); sent on the
    // next read once the filter's output was taken.
    AVPacket* bsfPending_ = nullptr;
    AVBSFContext* bsfPendingFilter_ = nullptr;
    // Stream whose filter is being drained at the end of the input, -1 when none is.
    int drainingStream_ = -1;
    // Whether the end-of-input drain of the bitstream filters has been started (it runs once;
    // drainingStream_ counts down from the last filter to the first while it goes on). Reset by
    // resetAfterSeek(), so a seek may start the input over.
    bool bsfsDrained_ = false;
    // Packets read ahead of the owner while a seek looked for the video key frame (see
    // seekToTime); readPacket() hands them out before reading on. Each holds a packet of its own.
    std::deque<AVPacket*> queuedPackets_;
    size_t queuedBytes_ = 0;
    // Attachment whose packets are being read, -1 when none is.
    int pendingAttachment_ = -1;
    // Set once av_read_frame reported the end of the input, until the next seek.
    bool reachedEof_ = false;
    std::vector<TrackInfo> tracks_;
    // Maps AVStream indices to tracks_ indices (-1 for ignored streams).
    std::vector<int> streamToTrack_;
    std::vector<AVBSFContext*> bitstreamFilters_;
    std::vector<ChapterInfo> chapters_;
    // Attachments in stream order; indexed through attachmentOfStream_.
    std::vector<AttachmentInfo> attachments_;
    // Bytes held by the attachments collected so far (bounded by kMaxAttachmentsBytes).
    size_t attachmentBytes_ = 0;
    std::vector<int> attachmentOfStream_;
    int64_t readerPosition_ = 0;
    int64_t readerSize_ = -1;
    int64_t pendingSeekPosition_ = -1;
    int64_t durationUs_ = -1;
    // Where the container's timestamps start (0 for most files; a transport stream cut from a
    // broadcast may start later). The end of the timeline is this plus durationUs_.
    int64_t startTimeUs_ = 0;
    int64_t bitRate_ = -1;
    bool seekable_ = false;
};

}  // namespace ffmedia3
