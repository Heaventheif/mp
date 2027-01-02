#include "extractor_core.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

extern "C" {
#include <libavutil/display.h>
#include <libavutil/pixdesc.h>
#include <libavutil/samplefmt.h>
}

#define LOGE(...) av_log(nullptr, AV_LOG_ERROR, __VA_ARGS__)
#define LOGW(...) av_log(nullptr, AV_LOG_WARNING, __VA_ARGS__)

namespace nextffmpeg::extractor {

namespace {

constexpr AVRational kMicroseconds{1, 1000000};

// Consecutive read errors tolerated before a load fails. Demuxers report a
// damaged packet as an error and continue with the next one.
constexpr int kMaxConsecutiveReadErrors = 16;
// Upper bound on packets read while looking for the first packet of a track.
constexpr int kMaxPrerollPackets = 256;

std::string AvErrorString(int error) {
    char buffer[AV_ERROR_MAX_STRING_SIZE] = {};
    av_strerror(error, buffer, sizeof(buffer));
    return std::string(buffer);
}

std::string MetadataValue(const AVDictionary* metadata, const char* key) {
    if (metadata == nullptr) return {};
    const AVDictionaryEntry* entry = av_dict_get(metadata, key, nullptr, 0);
    return entry != nullptr && entry->value != nullptr ? entry->value : std::string();
}

StreamKind KindOf(const AVCodecParameters* parameters) {
    switch (parameters->codec_type) {
        case AVMEDIA_TYPE_VIDEO: return StreamKind::Video;
        case AVMEDIA_TYPE_AUDIO: return StreamKind::Audio;
        case AVMEDIA_TYPE_SUBTITLE: return StreamKind::Subtitle;
        default: return StreamKind::Other;
    }
}

std::string SafeSampleFormat(int format) {
    const char* name = format >= 0 ? av_get_sample_fmt_name(static_cast<AVSampleFormat>(format)) : nullptr;
    return name != nullptr ? name : std::string();
}

std::string SafePixelFormat(int format) {
    const char* name = format >= 0 ? av_get_pix_fmt_name(static_cast<AVPixelFormat>(format)) : nullptr;
    return name != nullptr ? name : std::string();
}

std::string ChannelLayout(const AVCodecParameters* parameters) {
    if (parameters->ch_layout.nb_channels <= 0) return {};
    char layout[128] = {};
    if (av_channel_layout_describe(&parameters->ch_layout, layout, sizeof(layout)) < 0) return {};
    return layout;
}

int64_t RescaleToMicroseconds(int64_t value, AVRational timeBase) {
    if (value == AV_NOPTS_VALUE || timeBase.num <= 0 || timeBase.den <= 0) return AV_NOPTS_VALUE;
    return av_rescale_q(value, timeBase, kMicroseconds);
}

// Duration of a packet for streams whose demuxer gives none. Keeps the
// synthesized timestamps of timestamp-less streams moving at a plausible rate.
// Duration of a packet whose demuxer gave none.
int64_t DefaultDurationUs(const AVStream* stream, const AVPacket* pkt) {
    const AVCodecParameters* codec = stream->codecpar;
    const AVRational rate = stream->avg_frame_rate;
    if (codec->codec_type == AVMEDIA_TYPE_VIDEO && rate.num > 0 && rate.den > 0) {
        return av_rescale_q(1, AVRational{rate.den, rate.num}, kMicroseconds);
    }
    if (codec->codec_type == AVMEDIA_TYPE_AUDIO && codec->sample_rate > 0) {
        if (codec->frame_size > 0) {
            return av_rescale_q(codec->frame_size, AVRational{1, codec->sample_rate}, kMicroseconds);
        }
        // Constant-rate audio without a frame size (RealAudio in .ra/.rm): the
        // bytes of the packet at the stream's bit rate are its playing time.
        if (codec->bit_rate > 0 && pkt != nullptr && pkt->size > 0) {
            const int64_t micros = av_rescale(static_cast<int64_t>(pkt->size) * 8, AV_TIME_BASE, codec->bit_rate);
            if (micros > 0) return micros;
        }
        return av_rescale_q(1024, AVRational{1, codec->sample_rate}, kMicroseconds);
    }
    return 40000;
}

}  // namespace

int RotationOfStream(const AVStream* stream) {
    int rotation = 0;
    const AVPacketSideData* matrix = av_packet_side_data_get(
        stream->codecpar->coded_side_data,
        stream->codecpar->nb_coded_side_data,
        AV_PKT_DATA_DISPLAYMATRIX);
    if (matrix != nullptr && matrix->size >= 9 * static_cast<int>(sizeof(int32_t))) {
        const double theta = av_display_rotation_get(reinterpret_cast<const int32_t*>(matrix->data));
        if (std::isfinite(theta)) rotation = static_cast<int>(-theta);
    } else {
        const AVDictionaryEntry* rotateTag = av_dict_get(stream->metadata, "rotate", nullptr, 0);
        if (rotateTag != nullptr && rotateTag->value != nullptr) rotation = atoi(rotateTag->value);
    }
    // Normalize to the nearest right angle, as media_jni.cpp does for thumbnails.
    int normalized = ((rotation % 360) + 360) % 360;
    return ((normalized + 45) / 90 % 4) * 90;
}

Demuxer::Demuxer() {
    packet_ = av_packet_alloc();
}

Demuxer::~Demuxer() {
    Close();
    av_packet_free(&packet_);
}

void Demuxer::ClearPreroll() {
    for (AVPacket*& prerolled : preroll_) av_packet_free(&prerolled);
    preroll_.clear();
}

void Demuxer::Close() {
    if (format_ != nullptr) {
        // The AVIOContext is custom I/O (AVFMT_FLAG_CUSTOM_IO), so
        // avformat_close_input runs read_close with the context intact and
        // then leaves the context's pb to the adapter.
        avformat_close_input(&format_);
    }
    tracks_.clear();
    lastTimeUs_.clear();
    lastDurationUs_.clear();
    formatName_.clear();
    timestampOffsetUs_ = 0;
    ClearPreroll();
    av_packet_unref(packet_);
    packetInfo_ = PacketInfo{};
}

std::string Demuxer::Probe(AVIOContext* pb, const char* fileName) {
    if (pb == nullptr) return {};
    const AVInputFormat* format = nullptr;
    const int64_t start = avio_tell(pb);
    const int result = av_probe_input_buffer2(pb, &format, fileName != nullptr ? fileName : "", nullptr, 0, 0);
    // Put the input back where it was, whether or not probing succeeded.
    if (start >= 0) avio_seek(pb, start, SEEK_SET);
    if (result < 0 || format == nullptr) return {};
    return format->name != nullptr ? format->name : std::string();
}

int Demuxer::Open(AVIOContext* pb, const std::string& formatName, const char* fileName,
                  const std::vector<std::pair<std::string, std::string>>& options,
                  AVIOInterruptCB interrupt) {
    Close();
    if (pb == nullptr) return kResultError;

    const AVInputFormat* format = nullptr;
    if (!formatName.empty()) {
        format = av_find_input_format(formatName.c_str());
        if (format == nullptr) {
            LOGE("FFmpeg demuxer not found in this build: %s", formatName.c_str());
            return kResultError;
        }
    }

    AVDictionary* dictionary = nullptr;
    for (const auto& option : options) {
        av_dict_set(&dictionary, option.first.c_str(), option.second.c_str(), 0);
    }

    AVFormatContext* context = avformat_alloc_context();
    if (context == nullptr) {
        av_dict_free(&dictionary);
        return kResultError;
    }
    context->pb = pb;
    context->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (interrupt.callback != nullptr) context->interrupt_callback = interrupt;

    // On failure avformat_open_input frees the context and clears the
    // pointer. The custom AVIOContext is not touched (CUSTOM_IO flag).
    const int opened = avformat_open_input(&context, fileName != nullptr ? fileName : "", format, &dictionary);
    av_dict_free(&dictionary);
    if (opened < 0) {
        LOGE("avformat_open_input failed: %s", AvErrorString(opened).c_str());
        if (context != nullptr) avformat_close_input(&context);
        return kResultError;
    }
    format_ = context;

    const int found = avformat_find_stream_info(context, nullptr);
    if (found < 0) {
        LOGE("avformat_find_stream_info failed: %s", AvErrorString(found).c_str());
        Close();
        return kResultError;
    }

    formatName_ = context->iformat != nullptr && context->iformat->name != nullptr ? context->iformat->name : "";
    // Media3 expects the first sample of a stream at a non-negative time. An
    // edit list can start a stream before zero; shift every stream by the
    // most negative start so the earliest sample lands on zero. Positive
    // start times (transport streams) are left alone; Media3 offsets those.
    timestampOffsetUs_ = 0;
    lastTimeUs_.assign(context->nb_streams, AV_NOPTS_VALUE);
    lastDurationUs_.assign(context->nb_streams, AV_NOPTS_VALUE);
    tracks_.clear();
    ClearPreroll();
    for (unsigned i = 0; i < context->nb_streams; ++i) {
        const AVStream* stream = context->streams[i];
        const AVCodecParameters* parameters = stream->codecpar;
        const StreamKind kind = KindOf(parameters);
        // Album art is not a video track, and data streams carry nothing to
        // render. Subtitle streams the Kotlin side cannot publish are
        // filtered there by codec name.
        if (kind == StreamKind::Other) continue;
        if (kind == StreamKind::Video && (stream->disposition & AV_DISPOSITION_ATTACHED_PIC) != 0) continue;
        if (parameters->codec_id == AV_CODEC_ID_NONE) continue;

        TrackInfo track;
        track.streamIndex = static_cast<int>(i);
        track.kind = kind;
        const char* codecName = avcodec_get_name(parameters->codec_id);
        track.codecName = codecName != nullptr ? codecName : "";
        if (parameters->extradata_size > 0 && parameters->extradata != nullptr) {
            track.extradata.assign(parameters->extradata, parameters->extradata + parameters->extradata_size);
        }
        track.width = std::max(0, parameters->width);
        track.height = std::max(0, parameters->height);
        track.sampleRate = std::max(0, parameters->sample_rate);
        track.channels = std::max(0, parameters->ch_layout.nb_channels);
        track.bitRate = std::max<int64_t>(0, parameters->bit_rate);
        track.profile = parameters->profile;
        track.level = parameters->level;
        track.timeBase = stream->time_base;
        track.durationUs = RescaleToMicroseconds(stream->duration, stream->time_base);
        if (track.durationUs != AV_NOPTS_VALUE) track.durationUs -= timestampOffsetUs_;
        track.language = MetadataValue(stream->metadata, "language");
        track.title = MetadataValue(stream->metadata, "title");
        track.rotation = RotationOfStream(stream);
        track.frameRate = av_guess_frame_rate(context, const_cast<AVStream*>(stream), nullptr);
        track.sampleAspectRatio = parameters->sample_aspect_ratio;
        if (track.sampleAspectRatio.num <= 0 || track.sampleAspectRatio.den <= 0) {
            track.sampleAspectRatio = AVRational{0, 1};
        }
        track.colorPrimaries = parameters->color_primaries;
        track.colorSpace = parameters->color_space;
        track.colorTransfer = parameters->color_trc;
        track.colorRange = parameters->color_range;
        track.initialPadding = std::max(0, parameters->initial_padding);
        track.disposition = static_cast<int>(stream->disposition);
        track.channelLayout = ChannelLayout(parameters);
        track.sampleFormat = SafeSampleFormat(parameters->format);
        track.pixelFormat = SafePixelFormat(parameters->format);
        track.bitsPerCodedSample = parameters->bits_per_coded_sample;
        track.codecTag = static_cast<uint32_t>(parameters->codec_tag);
        tracks_.push_back(std::move(track));
    }

    // Read the first packet of every track. avformat_find_stream_info left
    // these packets queued, so this normally reads nothing from the input.
    // The first timestamps give the shift that keeps every sample at or
    // after zero (edit lists in MP4 start AAC before zero), and a
    // skip-samples side data on a first packet gives the encoder delay.
    std::vector<bool> seen(context->nb_streams, false);
    size_t seenTracks = 0;
    for (int reads = 0; reads < kMaxPrerollPackets && seenTracks < tracks_.size(); ++reads) {
        AVPacket* prerolled = av_packet_alloc();
        if (prerolled == nullptr) break;
        if (av_read_frame(context, prerolled) < 0) {
            av_packet_free(&prerolled);
            break;
        }
        preroll_.push_back(prerolled);
        if (prerolled->stream_index < 0 || static_cast<unsigned>(prerolled->stream_index) >= context->nb_streams) continue;
        for (TrackInfo& track : tracks_) {
            if (track.streamIndex != prerolled->stream_index || seen[track.streamIndex]) continue;
            seen[track.streamIndex] = true;
            ++seenTracks;
            const int64_t first = RescaleToMicroseconds(
                prerolled->pts != AV_NOPTS_VALUE ? prerolled->pts : prerolled->dts, track.timeBase);
            if (first != AV_NOPTS_VALUE && first < 0 && first < timestampOffsetUs_) timestampOffsetUs_ = first;
            const AVPacketSideData* skip = av_packet_side_data_get(
                prerolled->side_data, prerolled->side_data_elems, AV_PKT_DATA_SKIP_SAMPLES);
            if (skip != nullptr && skip->size >= 8 && track.kind == StreamKind::Audio) {
                uint32_t samples[2];
                memcpy(samples, skip->data, sizeof(samples));
                track.encoderDelay = static_cast<int>(samples[0]);
                track.encoderPadding = static_cast<int>(samples[1]);
            }
        }
    }
    for (TrackInfo& track : tracks_) {
        if (track.durationUs != AV_NOPTS_VALUE) track.durationUs -= timestampOffsetUs_;
    }
    return kResultOk;
}

void Demuxer::ReplaceIo(AVIOContext* pb) {
    if (format_ == nullptr || pb == nullptr) return;
    format_->pb = pb;
}

void Demuxer::ResetTimestamps() {
    std::fill(lastTimeUs_.begin(), lastTimeUs_.end(), AV_NOPTS_VALUE);
    std::fill(lastDurationUs_.begin(), lastDurationUs_.end(), AV_NOPTS_VALUE);
}

int64_t Demuxer::PacketTimeUs(const AVPacket* pkt, const AVStream* stream) {
    int64_t time = pkt->pts != AV_NOPTS_VALUE ? pkt->pts : pkt->dts;
    const size_t index = static_cast<size_t>(pkt->stream_index);
    int64_t previous = index < lastTimeUs_.size() ? lastTimeUs_[index] : AV_NOPTS_VALUE;
    if (time != AV_NOPTS_VALUE) {
        const int64_t micros = RescaleToMicroseconds(time, stream->time_base);
        if (micros != AV_NOPTS_VALUE) {
            const int64_t adjusted = micros - timestampOffsetUs_;
            // Audio packets cannot share a time: RealMedia gives every RealAudio
            // packet of a .ra file time 0, so a packet at or before the previous
            // one gets a running time instead.
            if (stream->codecpar->codec_type != AVMEDIA_TYPE_AUDIO || previous == AV_NOPTS_VALUE || adjusted > previous) {
                return adjusted;
            }
        }
    }
    int64_t duration = RescaleToMicroseconds(pkt->duration, stream->time_base);
    if (duration == AV_NOPTS_VALUE || duration <= 0) duration = DefaultDurationUs(stream, pkt);
    if (previous == AV_NOPTS_VALUE) {
        previous = RescaleToMicroseconds(stream->start_time, stream->time_base);
        if (previous == AV_NOPTS_VALUE) previous = 0;
        previous -= timestampOffsetUs_;
    }
    return previous + duration;
}

int Demuxer::ReadPacket() {
    if (format_ == nullptr || packet_ == nullptr) return kResultError;
    for (int errors = 0; errors <= kMaxConsecutiveReadErrors;) {
        av_packet_unref(packet_);
        if (!preroll_.empty()) {
            // Emit the packets read while opening, in order.
            av_packet_move_ref(packet_, preroll_.front());
            av_packet_free(&preroll_.front());
            preroll_.erase(preroll_.begin());
        } else {
            const int read = av_read_frame(format_, packet_);
            if (read == AVERROR_EOF) return kResultEndOfInput;
            if (read < 0) {
                if (read == AVERROR(EAGAIN) || read == AVERROR_EXIT) return kResultError;
                LOGW("av_read_frame failed (%s); skipping the packet.", AvErrorString(read).c_str());
                ++errors;
                continue;
            }
        }
        const AVStream* stream = format_->streams[packet_->stream_index];
        const bool published = std::any_of(tracks_.begin(), tracks_.end(), [this](const TrackInfo& track) {
            return track.streamIndex == packet_->stream_index;
        });
        if (!published) continue;

        const int64_t duration = RescaleToMicroseconds(packet_->duration, stream->time_base);
        const int64_t time = PacketTimeUs(packet_, stream);
        packetInfo_.streamIndex = packet_->stream_index;
        packetInfo_.timeUs = time;
        packetInfo_.durationUs = duration != AV_NOPTS_VALUE ? duration : 0;
        packetInfo_.keyFrame = (packet_->flags & AV_PKT_FLAG_KEY) != 0;
        packetInfo_.data = packet_->data;
        packetInfo_.size = packet_->size;
        if (static_cast<size_t>(packet_->stream_index) < lastTimeUs_.size()) {
            lastTimeUs_[packet_->stream_index] = time;
            lastDurationUs_[packet_->stream_index] = duration;
        }
        return kResultOk;
    }
    return kResultError;
}

int Demuxer::SeekTo(int64_t timeUs) {
    if (format_ == nullptr) return kResultError;
    av_packet_unref(packet_);
    ClearPreroll();
    const int seeked = av_seek_frame(format_, /* stream_index= */ -1,
                                      std::max<int64_t>(0, timeUs + timestampOffsetUs_), AVSEEK_FLAG_BACKWARD);
    if (seeked < 0) {
        LOGW("av_seek_frame(%lld us) failed: %s", static_cast<long long>(timeUs), AvErrorString(seeked).c_str());
        return kResultError;
    }
    ResetTimestamps();
    return kResultOk;
}

int64_t Demuxer::DurationUs() const {
    if (format_ == nullptr || format_->duration == AV_NOPTS_VALUE || format_->duration <= 0) return -1;
    return av_rescale_q(format_->duration, AV_TIME_BASE_Q, kMicroseconds) - timestampOffsetUs_;
}

bool Demuxer::IsSeekable() const {
    if (format_ == nullptr || format_->iformat == nullptr) return false;
    // The seek entry points are private in this FFmpeg version. Every
    // container demuxer has one, or allows the generic search; only a
    // demuxer that forbids both is declared unseekable here. The extractor
    // also requires a known duration, and switches to an unseekable map if a
    // seek fails at run time (some raw streams do).
    const int flags = format_->iformat->flags;
    if ((flags & AVFMT_NOGENSEARCH) != 0 && (flags & AVFMT_NO_BYTE_SEEK) != 0) return false;
    // RealAudio 1.0/2.0 files (.ra, the old RealMedia format) carry no packet
    // times, so the generic search has nothing to search by: it lands at the
    // end of the file. They play from the start only.
    if (formatName_ == "rm" && !tracks_.empty()) {
        bool allRealAudio = true;
        for (const TrackInfo& track : tracks_) {
            if (track.kind != StreamKind::Audio || (track.codecName != "ra_144" && track.codecName != "ra_288")) {
                allRealAudio = false;
                break;
            }
        }
        if (allRealAudio) return false;
    }
    return true;
}

std::vector<std::string> TrackToStrings(const TrackInfo& track) {
    const char* kind = "other";
    switch (track.kind) {
        case StreamKind::Video: kind = "video"; break;
        case StreamKind::Audio: kind = "audio"; break;
        case StreamKind::Subtitle: kind = "subtitle"; break;
        default: break;
    }
    std::vector<std::string> v(33);
    v[0] = std::to_string(track.streamIndex);
    v[1] = kind;
    v[2] = track.codecName;
    v[3] = std::to_string(track.width);
    v[4] = std::to_string(track.height);
    v[5] = std::to_string(track.sampleRate);
    v[6] = std::to_string(track.channels);
    v[7] = std::to_string(track.bitRate);
    v[8] = std::to_string(track.profile);
    v[9] = std::to_string(track.level);
    v[10] = std::to_string(track.timeBase.num);
    v[11] = std::to_string(track.timeBase.den);
    v[12] = std::to_string(track.durationUs);
    v[13] = track.language;
    v[14] = track.title;
    v[15] = std::to_string(track.rotation);
    v[16] = std::to_string(track.frameRate.num);
    v[17] = std::to_string(track.frameRate.den);
    v[18] = std::to_string(track.sampleAspectRatio.num);
    v[19] = std::to_string(track.sampleAspectRatio.den);
    v[20] = std::to_string(track.colorPrimaries);
    v[21] = std::to_string(track.colorSpace);
    v[22] = std::to_string(track.colorTransfer);
    v[23] = std::to_string(track.colorRange);
    v[24] = std::to_string(track.initialPadding);
    v[25] = std::to_string(track.disposition);
    v[26] = track.channelLayout;
    v[27] = track.sampleFormat;
    v[28] = track.pixelFormat;
    v[29] = std::to_string(track.bitsPerCodedSample);
    v[30] = std::to_string(track.codecTag);
    v[31] = std::to_string(track.encoderDelay);
    v[32] = std::to_string(track.encoderPadding);
    return v;
}

}  // namespace nextffmpeg::extractor
