#include "demuxer.h"

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cmath>
#include <cstring>
#include <limits>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/avstring.h>
#include <libavutil/dict.h>
#include <libavutil/display.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
}

#include "extractor/stream_mime.h"

namespace ffmedia3 {
namespace {

constexpr int kAvioBufferSize = 256 * 1024;

// Attachments are held in memory for as long as the demuxer lives, and no font or cover art
// needs more than this; a file that claims to attach something bigger is refused instead of
// being read. The limits are generous for real files (the largest CJK font families are a few
// MiB) and keep a crafted file from exhausting the memory of the process.
constexpr size_t kMaxAttachmentBytes = size_t{16} << 20;
constexpr size_t kMaxAttachmentsBytes = size_t{64} << 20;
// An aligned seek keeps at most this much of the other tracks' packets it read while looking
// for the video key frame; what does not fit is dropped (it lies before the seek position).
constexpr size_t kMaxQueuedBytes = size_t{4} << 20;
// The first step an aligned search lands before the seek position, and how many times it doubles.
constexpr int64_t kFirstSeekLeadUs = 500 * 1000;
constexpr int kMaxSeekAttempts = 8;

// The field order of the events of every ASS/SSA track this demuxer hands out. FFmpeg normalises
// the events of all containers (Matroska and plain ASS files alike) to one packet layout,
// `ReadOrder,Layer,` followed by the remaining fields, and the samples are prefixed with a
// `Dialogue:` line in this order on the Java side.
constexpr const char* kMatroskaSsaFormat =
    "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text";

std::string trim(const std::string& value) {
    const auto begin = value.find_first_not_of(" \t\r\n");
    if (begin == std::string::npos) return std::string();
    const auto end = value.find_last_not_of(" \t\r\n");
    return value.substr(begin, end - begin + 1);
}

bool equalsIgnoreCase(const std::string& value, const char* other) {
    const size_t length = strlen(other);
    if (value.size() != length) return false;
    for (size_t i = 0; i < length; i++) {
        if (tolower(static_cast<unsigned char>(value[i])) != tolower(static_cast<unsigned char>(other[i]))) {
            return false;
        }
    }
    return true;
}

// Returns `text` with the "Format:" line of the [Events] section removed: the Java side inserts
// it again with the field order of the samples (SSA tracks). The styles' own Format line, which
// lists the fields of the `Style:` lines in a possibly non-default order, is kept.
std::string withoutEventFormatLines(const std::string& text) {
    std::string out;
    bool inEvents = false;
    size_t start = 0;
    while (start <= text.size()) {
        size_t end = text.find('\n', start);
        std::string line = text.substr(start, end == std::string::npos ? std::string::npos : end - start);
        std::string trimmedLine = trim(line);
        if (!trimmedLine.empty() && trimmedLine[0] == '[') inEvents = equalsIgnoreCase(trimmedLine, "[Events]");
        if (!(inEvents && equalsIgnoreCase(trimmedLine.substr(0, 7), "Format:"))) {
            out += line;
            out += '\n';
        }
        if (end == std::string::npos) break;
        start = end + 1;
    }
    return out;
}

std::string dictionaryValue(const AVDictionary* dictionary, const char* key) {
    const AVDictionaryEntry* entry = av_dict_get(dictionary, key, nullptr, 0);
    return entry != nullptr && entry->value != nullptr ? std::string(entry->value) : std::string();
}

bool endsWithIgnoreCase(const std::string& value, const char* suffix) {
    const size_t length = strlen(suffix);
    if (value.size() < length) return false;
    for (size_t i = 0; i < length; i++) {
        if (tolower(static_cast<unsigned char>(value[value.size() - length + i])) != suffix[i]) return false;
    }
    return true;
}

// Whether an attachment is a font libass can register (TrueType/OpenType files). Matroska
// marks fonts either through the codec id, a "font/*" or "application/x-truetype-font" MIME
// type, or only through the file name.
bool isFontAttachment(const AttachmentInfo& attachment, AVCodecID codecId) {
    if (codecId == AV_CODEC_ID_TTF) return true;
    std::string mime = attachment.mimeType;
    std::transform(mime.begin(), mime.end(), mime.begin(), [](unsigned char c) { return static_cast<char>(tolower(c)); });
    if (mime.rfind("font/", 0) == 0 || mime.find("font") != std::string::npos) return true;
    return endsWithIgnoreCase(attachment.fileName, ".ttf") || endsWithIgnoreCase(attachment.fileName, ".otf") ||
           endsWithIgnoreCase(attachment.fileName, ".ttc");
}

}  // namespace

std::string Demuxer::probe(const uint8_t* data, int size) {
    // FFmpeg requires padding after the probe buffer (av_probe_input_format2 may read past it);
    // refuse sizes whose padding would not fit in an int.
    if (data == nullptr || size <= 0 || size > std::numeric_limits<int>::max() - AVPROBE_PADDING_SIZE) {
        return std::string();
    }
    std::vector<uint8_t> padded(static_cast<size_t>(size) + AVPROBE_PADDING_SIZE, 0);
    memcpy(padded.data(), data, static_cast<size_t>(size));
    AVProbeData probeData{};
    probeData.buf = padded.data();
    probeData.buf_size = size;
    probeData.filename = const_cast<char*>("");
    int score = 0;
    const AVInputFormat* format = av_probe_input_format2(&probeData, /*is_opened=*/1, &score);
    if (format == nullptr || score < kMinProbeScore) return std::string();
    return format->name;
}

Demuxer::Demuxer(ByteReader* reader) : reader_(reader) {
    // libavformat may replace or free the AVIO buffer itself (e.g. when rewinding after probing),
    // so it must come from av_malloc and is not freed here.
    avioBuffer_ = static_cast<uint8_t*>(av_mallocz(kAvioBufferSize));
    packet_ = av_packet_alloc();
    filteredPacket_ = av_packet_alloc();
    bsfPending_ = av_packet_alloc();
}

Demuxer::~Demuxer() {
    clearQueuedPackets();
    for (AVBSFContext* filter : bitstreamFilters_) {
        if (filter != nullptr) av_bsf_free(&filter);
    }
    if (packet_ != nullptr) av_packet_free(&packet_);
    if (filteredPacket_ != nullptr) av_packet_free(&filteredPacket_);
    if (bsfPending_ != nullptr) av_packet_free(&bsfPending_);
    if (formatContext_ != nullptr) {
        AVFormatContext* context = formatContext_;
        avformat_close_input(&context);
        formatContext_ = nullptr;
    }
    if (avio_ != nullptr) {
        // Probing replaced our buffer with its own (ffio_rewind_with_probe_data); the
        // AVIOContext does not own it, so free it before the context goes away.
        av_freep(&avio_->buffer);
        avio_context_free(&avio_);
    }
}

int Demuxer::readPacketCallback(void* opaque, uint8_t* buffer, int size) {
    auto* self = static_cast<Demuxer*>(opaque);
    int result = self->reader_->read(buffer, size);
    if (result > 0) {
        self->readerPosition_ += result;
        return result;
    }
    // Both reader conventions report end of stream with a non-positive value (the Java readers
    // return -1, host readers 0); FFmpeg requires AVERROR_EOF, anything else is treated as a
    // hard I/O error and makes probing fail with EIO. A negative value other than -1 is a real
    // error code (e.g. AVERROR(EIO) from the JNI layer) and passes through unchanged.
    return result == 0 || result == -1 ? AVERROR_EOF : result;
}

int64_t Demuxer::seekCallback(void* opaque, int64_t offset, int whence) {
    auto* self = static_cast<Demuxer*>(opaque);
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) {
        // FFmpeg queries the source size with this whence (for avio_size() and to translate
        // SEEK_END); answering EINVAL would make both fail for every source.
        return self->readerSize_ >= 0 ? self->readerSize_ : AVERROR(ENOSYS);
    }
    int64_t target = 0;
    switch (whence) {
        case SEEK_SET:
            target = offset;
            break;
        case SEEK_CUR:
            // A corrupt or hostile offset must not wrap around into a position inside the file.
            if (__builtin_add_overflow(self->readerPosition_, offset, &target)) return AVERROR(EINVAL);
            break;
        case SEEK_END:
            if (self->readerSize_ < 0) return AVERROR(ENOSYS);
            if (__builtin_add_overflow(self->readerSize_, offset, &target)) return AVERROR(EINVAL);
            break;
        default:
            return AVERROR(EINVAL);
    }
    if (target < 0) return AVERROR(EINVAL);
    int64_t result = self->reader_->seek(target);
    if (result < 0) {
        self->pendingSeekPosition_ = target;
        return AVERROR(EPIPE);
    }
    self->readerPosition_ = result;
    return result;
}

int Demuxer::open() {
    formatContext_ = avformat_alloc_context();
    if (formatContext_ == nullptr) return AVERROR(ENOMEM);
    avio_ = avio_alloc_context(avioBuffer_, kAvioBufferSize, /*write_flag=*/0, this, readPacketCallback, nullptr,
                               seekCallback);
    if (avio_ == nullptr) {
        av_freep(&avioBuffer_);
        return AVERROR(ENOMEM);
    }
    // The context owns the buffer from here on (probing may replace and free it).
    avioBuffer_ = nullptr;
    // Seeks that the source cannot satisfy are recovered by re-opening it (see seekAtPosition).
    avio_->seekable = AVIO_SEEKABLE_NORMAL;
    formatContext_->pb = avio_;
    formatContext_->flags |= AVFMT_FLAG_CUSTOM_IO;
    // Limit how much probing reads from slow network sources.
    formatContext_->probesize = 8 * 1024 * 1024;
    formatContext_->max_analyze_duration = 5 * AV_TIME_BASE;
    readerSize_ = reader_->size();

    int result = avformat_open_input(&formatContext_, "", nullptr, nullptr);
    if (result < 0) {
        // With a custom AVIOContext, avformat_close_input() does not free it.
        formatContext_ = nullptr;
        return result;
    }
    result = avformat_find_stream_info(formatContext_, nullptr);
    if (result < 0) {
        AVFormatContext* context = formatContext_;
        avformat_close_input(&context);
        formatContext_ = nullptr;
        return result;
    }
    durationUs_ = formatContext_->duration;
    bitRate_ = formatContext_->bit_rate;
    // Where the container's own timestamps start (in AV_TIME_BASE units, like duration). Most
    // files start at zero; a transport stream cut from a broadcast may start hours in, and the
    // end of its timeline is then start + duration rather than duration (see seekToTime).
    startTimeUs_ = formatContext_->start_time != AV_NOPTS_VALUE && formatContext_->start_time > 0
                       ? formatContext_->start_time
                       : 0;
    // Demuxers without index based seeking fail in seekToTime(), which then falls back to the
    // start of the stream.
    seekable_ = durationUs_ >= 0;
    buildTracks();
    buildChapters();
    return createBitstreamFilters();
}

// RFC 6381 codecs string with the profile and level of the stream, in the form Media3 parses
// (CodecSpecificDataUtil.getMediaCodecProfileAndLevel). Empty when the stream is not H.264 or
// HEVC, or when either value is unknown: Media3 then assumes that the platform decoder supports
// the format, as it does without a codecs string.
std::string codecsString(const AVCodecParameters* par) {
    char buffer[48];
    if (par->level <= 0) return "";
    switch (par->codec_id) {
        case AV_CODEC_ID_H264: {
            // avc1.PPCCLL: profile_idc, the constraint flags (0 when the container does not
            // carry them) and level_idc, two hex digits each (RFC 6381).
            int profileIdc = 0;
            switch (par->profile) {
                case AV_PROFILE_H264_BASELINE: profileIdc = 66; break;
                case AV_PROFILE_H264_MAIN: profileIdc = 77; break;
                case AV_PROFILE_H264_EXTENDED: profileIdc = 88; break;
                case AV_PROFILE_H264_HIGH: profileIdc = 100; break;
                case AV_PROFILE_H264_HIGH_10: profileIdc = 110; break;
                case AV_PROFILE_H264_HIGH_422: profileIdc = 122; break;
                case AV_PROFILE_H264_HIGH_444_PREDICTIVE: profileIdc = 244; break;
                default: return "";
            }
            snprintf(buffer, sizeof buffer, "avc1.%02X00%02X", profileIdc, par->level);
            return buffer;
        }
        case AV_CODEC_ID_HEVC: {
            // hvc1.<profile>.<compatibility>.L<level>.B0. Media3 maps profile "1" to Main and "2"
            // to Main 10 (HDR10 when the format carries an ST 2084 transfer); with any other
            // profile string it treats the format as unsupported by the platform, so that the
            // software renderer handles Range Extensions and Screen Content. The level is the
            // general_level_idc.
            int profile = par->profile == AV_PROFILE_HEVC_MAIN    ? 1
                          : par->profile == AV_PROFILE_HEVC_MAIN_10 ? 2
                                                                     : -1;
            if (profile < 0) return "";
            snprintf(buffer, sizeof buffer, "hvc1.%d.4.L%d.B0", profile, par->level);
            return buffer;
        }
        default:
            return "";
    }
}

void Demuxer::buildTracks() {
    streamToTrack_.assign(formatContext_->nb_streams, -1);
    for (unsigned int i = 0; i < formatContext_->nb_streams; i++) {
        AVStream* stream = formatContext_->streams[i];
        const AVCodecParameters* par = stream->codecpar;
        TrackInfo info;
        info.streamIndex = static_cast<int>(i);
        info.codecName = avcodec_get_name(par->codec_id);
        info.codecs = codecsString(par);
        info.language = dictionaryValue(stream->metadata, "language");
        info.title = dictionaryValue(stream->metadata, "title");
        if (info.title.empty()) info.title = dictionaryValue(stream->metadata, "handler_name");
        info.bitRate = par->bit_rate > 0 ? par->bit_rate : 0;
        info.width = par->width;
        info.height = par->height;
        info.sarNum = stream->sample_aspect_ratio.num;
        info.sarDen = stream->sample_aspect_ratio.den;
        if (info.sarNum <= 0 || info.sarDen <= 0) {
            info.sarNum = par->sample_aspect_ratio.num;
            info.sarDen = par->sample_aspect_ratio.den;
        }
        AVRational fps = stream->avg_frame_rate;
        if (fps.num <= 0 || fps.den <= 0) fps = stream->r_frame_rate;
        info.fpsNum = fps.num;
        info.fpsDen = fps.den;
        info.sampleRate = par->sample_rate;
        info.channels = par->ch_layout.nb_channels;
        info.colorRange = par->color_range;
        info.colorSpace = par->color_space;
        info.colorPrimaries = par->color_primaries;
        info.colorTransfer = par->color_trc;
        info.pcmEncoding = pcmEncodingForCodec(par->codec_id);
        info.blockAlign = par->block_align;

        const AVPacketSideData* displayMatrix =
            av_packet_side_data_get(par->coded_side_data, par->nb_coded_side_data, AV_PKT_DATA_DISPLAYMATRIX);
        if (displayMatrix != nullptr && displayMatrix->size >= 9 * sizeof(int32_t)) {
            // The angle libavutil reports is counter-clockwise; the value exposed is the clockwise
            // rotation a player applies (Media3's convention). A matrix without any scale (all
            // zeros, say) has no angle: libavutil answers NaN, which must not be rounded.
            const double rotation = -av_display_rotation_get(reinterpret_cast<const int32_t*>(displayMatrix->data));
            if (std::isfinite(rotation)) {
                const int degrees = static_cast<int>(std::lround(rotation)) % 360;
                info.rotationDegrees = degrees < 0 ? degrees + 360 : degrees;
            }
        }

        switch (par->codec_type) {
            case AVMEDIA_TYPE_ATTACHMENT: {
                // A file attached to the container (fonts in Matroska). It is not a media
                // track; its bytes are collected by readPacket() and exposed through
                // attachments().
                info.type = TrackInfo::kAttachment;
                AttachmentInfo attachment;
                attachment.fileName = dictionaryValue(stream->metadata, "filename");
                attachment.mimeType = dictionaryValue(stream->metadata, "mimetype");
                attachment.isFont = isFontAttachment(attachment, par->codec_id);
                // Demuxers that read the whole file while parsing the header (Matroska) hand it
                // out as the stream's extradata; others deliver it in a packet (see readPacket).
                if (par->extradata != nullptr && par->extradata_size > 0) {
                    const size_t size = static_cast<size_t>(par->extradata_size);
                    if (size > kMaxAttachmentBytes || size > kMaxAttachmentsBytes - attachmentBytes_) {
                        attachment.refused = true;
                    } else {
                        attachment.data.assign(par->extradata, par->extradata + par->extradata_size);
                        attachment.complete = true;
                        attachmentBytes_ += size;
                    }
                }
                if (static_cast<size_t>(i) >= attachmentOfStream_.size()) attachmentOfStream_.resize(i + 1, -1);
                attachmentOfStream_[i] = static_cast<int>(attachments_.size());
                attachments_.push_back(std::move(attachment));
                break;
            }
            case AVMEDIA_TYPE_AUDIO:
                info.type = TrackInfo::kAudio;
                info.mimeType = audioMimeTypeForCodec(par->codec_id);
                break;
            case AVMEDIA_TYPE_VIDEO:
                info.type = TrackInfo::kVideo;
                info.mimeType = videoMimeTypeForCodec(par->codec_id);
                break;
            case AVMEDIA_TYPE_SUBTITLE: {
                info.type = TrackInfo::kSubtitle;
                const char* subtitleMime = subtitleMimeTypeForCodec(par->codec_id);
                info.mimeType = subtitleMime != nullptr ? subtitleMime : "";
                break;
            }
            default:
                info.type = TrackInfo::kOther;
                break;
        }
        if (par->codec_type != AVMEDIA_TYPE_AUDIO && par->codec_type != AVMEDIA_TYPE_VIDEO &&
            par->codec_type != AVMEDIA_TYPE_SUBTITLE && par->codec_type != AVMEDIA_TYPE_ATTACHMENT) {
            info.type = TrackInfo::kOther;
        }

        // Where the track's timestamps start (see TrackInfo::startTimeUs): the track's own
        // start, or the file's when the track does not say. A negative start counts from zero,
        // as Media3 shifts every timestamp so that the first sample is at zero.
        bool hasStart = false;
        int64_t startUs = 0;
        if (stream->start_time != AV_NOPTS_VALUE) {
            startUs = av_rescale_q(stream->start_time, stream->time_base, AV_TIME_BASE_Q);
            hasStart = true;
        } else if (formatContext_->start_time != AV_NOPTS_VALUE) {
            startUs = formatContext_->start_time;
            hasStart = true;
        }
        if (hasStart) info.startTimeUs = startUs < 0 ? 0 : startUs;

        // Cover art (an attached picture: ID3 APIC, Matroska, MP4 covr) is a file attached to the
        // container, not a video track: it is exposed as an image attachment and never as a
        // track.
        if ((stream->disposition & AV_DISPOSITION_ATTACHED_PIC) != 0) {
            info.mimeType.clear();
            const AVPacket& picture = stream->attached_pic;
            const size_t size = picture.data != nullptr ? static_cast<size_t>(picture.size) : 0;
            AttachmentInfo attachment;
            attachment.fileName = dictionaryValue(stream->metadata, "filename");
            const char* imageMime = imageMimeTypeForCodec(par->codec_id);
            attachment.mimeType = imageMime != nullptr ? imageMime : dictionaryValue(stream->metadata, "mimetype");
            attachment.isFont = false;
            if (size > 0) {
                if (size > kMaxAttachmentBytes || size > kMaxAttachmentsBytes - attachmentBytes_) {
                    attachment.refused = true;
                } else {
                    attachment.data.assign(picture.data, picture.data + size);
                    attachment.complete = true;
                    attachmentBytes_ += size;
                }
            }
            // An attached picture never arrives in a packet, so no stream collects it.
            if (static_cast<size_t>(i) >= attachmentOfStream_.size()) attachmentOfStream_.resize(i + 1, -1);
            attachmentOfStream_[i] = -1;
            attachments_.push_back(std::move(attachment));
        }
        // Program streams can yield a phantom audio stream while probing; it has no parameters.
        if (info.type == TrackInfo::kAudio && par->sample_rate == 0 && par->ch_layout.nb_channels == 0 &&
            par->extradata_size == 0) {
            info.mimeType.clear();
        }

        if (par->codec_id == AV_CODEC_ID_ASS || par->codec_id == AV_CODEC_ID_SSA) {
            std::string header = par->extradata != nullptr && par->extradata_size > 0
                                     ? std::string(reinterpret_cast<const char*>(par->extradata),
                                                   strnlen(reinterpret_cast<const char*>(par->extradata),
                                                           static_cast<size_t>(par->extradata_size)))
                                     : std::string();
            std::string serialized = std::string(kMatroskaSsaFormat) + "\n" + withoutEventFormatLines(header);
            info.extradata.assign(serialized.begin(), serialized.end());
        } else if (par->extradata != nullptr && par->extradata_size > 0) {
            info.extradata.assign(par->extradata, par->extradata + par->extradata_size);
        }

        streamToTrack_[i] = static_cast<int>(tracks_.size());
        tracks_.push_back(std::move(info));
    }
}

void Demuxer::buildChapters() {
    chapters_.clear();
    for (unsigned int i = 0; i < formatContext_->nb_chapters; i++) {
        const AVChapter* chapter = formatContext_->chapters[i];
        if (chapter == nullptr || chapter->start == AV_NOPTS_VALUE) continue;
        ChapterInfo info;
        info.title = dictionaryValue(chapter->metadata, "title");
        info.startUs = av_rescale_q(chapter->start, chapter->time_base, AV_TIME_BASE_Q);
        if (chapter->end != AV_NOPTS_VALUE && chapter->end >= chapter->start) {
            info.endUs = av_rescale_q(chapter->end, chapter->time_base, AV_TIME_BASE_Q);
        }
        chapters_.push_back(std::move(info));
    }
}

int Demuxer::createBitstreamFilters() {
    bitstreamFilters_.assign(formatContext_->nb_streams, nullptr);
    for (unsigned int i = 0; i < formatContext_->nb_streams; i++) {
        AVStream* stream = formatContext_->streams[i];
        const AVCodecParameters* par = stream->codecpar;
        const char* filterName = nullptr;
        const bool isLengthPrefixed = par->extradata != nullptr && par->extradata_size > 0 && par->extradata[0] == 1;
        if (isLengthPrefixed && par->codec_id == AV_CODEC_ID_H264) filterName = "h264_mp4toannexb";
        if (isLengthPrefixed && par->codec_id == AV_CODEC_ID_HEVC) filterName = "hevc_mp4toannexb";
        const AVInputFormat* format = formatContext_->iformat;
        if (par->codec_id == AV_CODEC_ID_MPEG4 && format != nullptr && format->name != nullptr &&
            strcmp(format->name, "avi") == 0) {
            filterName = "mpeg4_unpack_bframes";
        }
        if (filterName == nullptr) continue;
        const AVBitStreamFilter* filter = av_bsf_get_by_name(filterName);
        if (filter == nullptr) continue;
        AVBSFContext* context = nullptr;
        int result = av_bsf_alloc(filter, &context);
        if (result < 0) return result;
        result = avcodec_parameters_copy(context->par_in, par);
        if (result >= 0) result = av_bsf_init(context);
        if (result < 0) {
            av_bsf_free(&context);
            return result;
        }
        bitstreamFilters_[i] = context;
        // MediaCodec and FFmpeg both expect Annex-B decoder configuration.
        const int trackIndex = streamToTrack_[i];
        const uint8_t* extradata = context->par_out != nullptr ? context->par_out->extradata : nullptr;
        const int extradataSize = context->par_out != nullptr ? context->par_out->extradata_size : 0;
        if (trackIndex < 0 || static_cast<size_t>(trackIndex) >= tracks_.size()) continue;
        TrackInfo& info = tracks_[trackIndex];
        if (extradata != nullptr && extradataSize > 0) {
            info.extradata.assign(extradata, extradata + extradataSize);
        } else {
            info.extradata.clear();
        }
    }
    return 0;
}

std::string Demuxer::containerName() const {
    std::string name = formatContext_->iformat->name != nullptr ? formatContext_->iformat->name : "";
    std::string longName = formatContext_->iformat->long_name != nullptr ? formatContext_->iformat->long_name : "";
    return name + "|" + longName;
}


std::vector<std::pair<std::string, std::string>> Demuxer::metadata() const {
    std::vector<std::pair<std::string, std::string>> entries;
    const AVDictionaryEntry* entry = nullptr;
    while ((entry = av_dict_get(formatContext_->metadata, "", entry, AV_DICT_IGNORE_SUFFIX)) != nullptr) {
        if (entry->key != nullptr && entry->value != nullptr) entries.emplace_back(entry->key, entry->value);
    }
    return entries;
}

// Rewrites packet timestamps from the stream time base to microseconds in place. The packet is
// owned by the demuxer, so this does not affect libavformat.
void Demuxer::toMicroseconds(AVPacket* packet) const {
    const AVRational timeBase = formatContext_->streams[packet->stream_index]->time_base;
    if (packet->pts != AV_NOPTS_VALUE) packet->pts = av_rescale_q(packet->pts, timeBase, AV_TIME_BASE_Q);
    if (packet->dts != AV_NOPTS_VALUE) packet->dts = av_rescale_q(packet->dts, timeBase, AV_TIME_BASE_Q);
    if (packet->duration > 0) packet->duration = av_rescale_q(packet->duration, timeBase, AV_TIME_BASE_Q);
}

// Prepares a packet for its owner: timestamps in microseconds, and the stream index replaced by
// the index of the track the owner knows (the two are equal today because every stream becomes a
// track, in stream order; the owner indexes its tracks by this value).
void Demuxer::publish(AVPacket* packet) const {
    toMicroseconds(packet);
    if (packet->stream_index >= 0 && static_cast<size_t>(packet->stream_index) < streamToTrack_.size()) {
        packet->stream_index = streamToTrack_[static_cast<size_t>(packet->stream_index)];
    }
}

void Demuxer::flushBitstreamFilters() {
    for (AVBSFContext* filter : bitstreamFilters_) {
        if (filter != nullptr) av_bsf_flush(filter);
    }
    av_packet_unref(bsfPending_);
    bsfPendingFilter_ = nullptr;
    drainingStream_ = -1;
    // A seek starts the input over: the filters may hold back output again at its new end.
    bsfsDrained_ = false;
}

int Demuxer::drainBitstreamFilters(const AVPacket** outPacket) {
    // Tell the filter of `drainingStream_` that its input is over, then hand out one packet per
    // call until it has nothing left; move on to the stream before it from there.
    while (drainingStream_ >= 0) {
        AVBSFContext* filter = bitstreamFilters_[static_cast<size_t>(drainingStream_)];
        int result = 0;
        if (filter != nullptr) {
            result = av_bsf_send_packet(filter, nullptr);
            if (result < 0 && result != AVERROR_EOF) return result;
            result = av_bsf_receive_packet(filter, filteredPacket_);
            if (result == 0) {
                publish(filteredPacket_);
                *outPacket = filteredPacket_;
                return 0;
            }
            if (result != AVERROR_EOF && result != AVERROR(EAGAIN)) return result;
        }
        drainingStream_ -= 1;
    }
    return AVERROR_EOF;
}

void Demuxer::completePendingAttachment() {
    if (pendingAttachment_ >= 0) {
        attachments_[static_cast<size_t>(pendingAttachment_)].complete = true;
        pendingAttachment_ = -1;
    }
}

int Demuxer::takePacket(AVPacket* out) {
    const AVPacket* packet = nullptr;
    const int result = readPacket(&packet);
    if (result < 0) return result;
    // Packets of demuxers that do not reference-count their data get a buffer of their own
    // before the reference is moved; the demuxer's own copy is released with its next read.
    AVPacket* source = const_cast<AVPacket*>(packet);
    if (source->buf == nullptr && av_packet_make_refcounted(source) < 0) return AVERROR(ENOMEM);
    av_packet_move_ref(out, source);
    return 0;
}

int Demuxer::readPacket(const AVPacket** outPacket) {
    // The previously returned packet is only valid until this call. av_read_frame() does not
    // always release the destination packet itself (packets coming from the parse queue are
    // moved over it), so release it here.
    av_packet_unref(packet_);
    av_packet_unref(filteredPacket_);
    while (true) {
        AVPacket* input = packet_;
        AVBSFContext* filter = nullptr;
        if (bsfPendingFilter_ != nullptr) {
            // The previous packet is still waiting for its filter; it goes first.
            input = bsfPending_;
            filter = bsfPendingFilter_;
        } else {
            int result = AVERROR_EOF;
            if (!queuedPackets_.empty()) {
                // Read ahead of the owner while a seek looked for the video key frame.
                AVPacket* queued = queuedPackets_.front();
                queuedPackets_.pop_front();
                queuedBytes_ -= static_cast<size_t>(std::max(queued->size, 0));
                av_packet_move_ref(packet_, queued);
                av_packet_free(&queued);
                result = 0;
            } else if (reachedEof_) {
                // The input has ended (av_read_frame said so); asking it again is pointless.
                result = AVERROR_EOF;
            } else {
                result = av_read_frame(formatContext_, packet_);
                if (result == AVERROR_EOF) reachedEof_ = true;
            }
            if (result < 0) {
                completePendingAttachment();
                if (result != AVERROR_EOF) return result;
                // End of the input: whatever the filters still hold is handed out from here on
                // (each filter once; once all of them are drained every call answers EOF). The
                // drain is started exactly once — re-assigning its start on every EOF read would
                // hand out the output of the last filters over and over.
                if (!bsfsDrained_) {
                    bsfsDrained_ = true;
                    drainingStream_ = static_cast<int>(bitstreamFilters_.size()) - 1;
                }
                return drainBitstreamFilters(outPacket);
            }
            const int trackIndex = packet_->stream_index >= 0 &&
                                           static_cast<size_t>(packet_->stream_index) < streamToTrack_.size()
                                       ? streamToTrack_[packet_->stream_index]
                                       : -1;
            if (trackIndex >= 0 && tracks_[static_cast<size_t>(trackIndex)].type == TrackInfo::kAttachment &&
                packet_->stream_index >= 0 && static_cast<size_t>(packet_->stream_index) < attachmentOfStream_.size() &&
                attachmentOfStream_[packet_->stream_index] >= 0) {
                // The file's bytes come in one packet (Matroska); more would be appended. It is
                // complete once a packet of any other stream has been seen.
                AttachmentInfo& attachment = attachments_[attachmentOfStream_[packet_->stream_index]];
                const size_t size = packet_->data != nullptr ? static_cast<size_t>(packet_->size) : 0;
                if (attachment.refused || attachment.complete) {
                    // Already over the limit, or complete (an attachment of several packets is
                    // only added to before it is completed): nothing more is read of it, and it
                    // is not made pending again (a seek would then drop what it holds).
                } else if (size > kMaxAttachmentBytes - attachment.data.size() ||
                           size > kMaxAttachmentsBytes - attachmentBytes_) {
                    attachmentBytes_ -= attachment.data.size();
                    attachment.data.clear();
                    attachment.refused = true;
                } else if (size > 0) {
                    attachment.data.insert(attachment.data.end(), packet_->data, packet_->data + packet_->size);
                    attachmentBytes_ += size;
                }
                if (!attachment.refused && !attachment.complete) pendingAttachment_ = attachmentOfStream_[packet_->stream_index];
                av_packet_unref(packet_);
                continue;
            }
            completePendingAttachment();
            if (trackIndex < 0 || tracks_[static_cast<size_t>(trackIndex)].mimeType.empty()) {
                av_packet_unref(packet_);
                continue;
            }
            // stream_index was validated against streamToTrack_ above; bitstreamFilters_ has the
            // same length, the check only guards against the two ever drifting apart.
            filter = static_cast<size_t>(packet_->stream_index) < bitstreamFilters_.size()
                         ? bitstreamFilters_[packet_->stream_index]
                         : nullptr;
            if (filter == nullptr) {
                publish(packet_);
                *outPacket = packet_;
                return 0;
            }
        }
        int result = av_bsf_send_packet(filter, input);
        if (result == AVERROR(EAGAIN)) {
            // The filter still holds the packet sent before: keep ours for after its output was
            // taken, instead of dropping it.
            if (input == packet_) {
                av_packet_move_ref(bsfPending_, packet_);
                bsfPendingFilter_ = filter;
            }
            result = av_bsf_receive_packet(filter, filteredPacket_);
            if (result < 0) return result;  // "try again" here would mean the filter never frees up
            publish(filteredPacket_);
            *outPacket = filteredPacket_;
            return 0;
        }
        av_packet_unref(input);
        if (result < 0) return result;
        bsfPendingFilter_ = nullptr;
        result = av_bsf_receive_packet(filter, filteredPacket_);
        if (result == AVERROR(EAGAIN)) continue;  // the filter needs more input before it outputs
        if (result < 0) return result;
        publish(filteredPacket_);
        *outPacket = filteredPacket_;
        return 0;
    }
}

void Demuxer::resetAfterSeek() {
    flushBitstreamFilters();
    clearQueuedPackets();
    pendingSeekPosition_ = -1;
    reachedEof_ = false;
    // An attachment read in several packets was interrupted: what was read of it is incomplete,
    // and the next packet of another stream must not declare it complete (a font would be handed
    // over truncated). Should the seek land before it again, it is read from its start.
    if (pendingAttachment_ >= 0) {
        AttachmentInfo& attachment = attachments_[static_cast<size_t>(pendingAttachment_)];
        attachmentBytes_ -= std::min(attachmentBytes_, attachment.data.size());
        attachment.data.clear();
        pendingAttachment_ = -1;
    }
}

int Demuxer::videoStreamIndex() const {
    for (const TrackInfo& track : tracks_) {
        if (track.type == TrackInfo::kVideo && !track.mimeType.empty()) return track.streamIndex;
    }
    return -1;
}

int64_t Demuxer::landAt(int64_t timeUs) {
    if (avformat_seek_file(formatContext_, /*stream_index=*/-1, INT64_MIN, timeUs, INT64_MAX,
                           AVSEEK_FLAG_BACKWARD) < 0) {
        return -1;
    }
    return avio_tell(formatContext_->pb);
}

bool Demuxer::queueFromVideoKeyFrame(int64_t timeUs) {
    const int video = videoStreamIndex();
    const AVStream* stream = formatContext_->streams[video];
    while (true) {
        AVPacket* packet = av_packet_alloc();
        if (packet == nullptr) break;
        const int result = av_read_frame(formatContext_, packet);
        if (result < 0) {
            av_packet_free(&packet);
            break;  // the end of the input, or a read error: no key frame in reach
        }
        if (packet->stream_index == video) {
            int64_t shownAtUs = packet->pts != AV_NOPTS_VALUE ? packet->pts : packet->dts;
            shownAtUs = shownAtUs != AV_NOPTS_VALUE ? av_rescale_q(shownAtUs, stream->time_base, AV_TIME_BASE_Q)
                                                    : timeUs;  // a frame without a time counts as shown at the target
            if ((packet->flags & AV_PKT_FLAG_KEY) != 0 && shownAtUs <= timeUs) {
                // The key frame decoding can start from, behind the packets of the other tracks
                // read before it.
                queuedPackets_.push_back(packet);
                return true;
            }
            // A frame before that key frame belongs to an earlier group of pictures: undecodable
            // on its own and shown before the seek position.
            av_packet_free(&packet);
            continue;
        }
        if (queuedBytes_ + static_cast<size_t>(std::max(packet->size, 0)) <= kMaxQueuedBytes) {
            queuedBytes_ += static_cast<size_t>(std::max(packet->size, 0));
            queuedPackets_.push_back(packet);
        } else {
            av_packet_free(&packet);
        }
    }
    return false;
}

void Demuxer::clearQueuedPackets() {
    while (!queuedPackets_.empty()) {
        AVPacket* packet = queuedPackets_.front();
        queuedPackets_.pop_front();
        av_packet_free(&packet);
    }
    queuedBytes_ = 0;
}

// The last time a seek may land on: shortly before the end of the stream. The end is where the
// container's timestamps start plus its duration — a broadcast transport stream whose timestamps
// begin at 10 s with a duration of 4 s ends at 14 s, so clamping against the bare duration
// would land a 12 s seek at 3.5 s, before the stream even starts, and the key frame scan would
// read linearly from the beginning. `timeUs` (any time) is the limit of an unknown-length
// stream; the sum saturates so a crafted header cannot overflow it.
int64_t Demuxer::landingLimitUs(int64_t timeUs) const {
    if (durationUs_ <= 0) return timeUs;
    const int64_t headroom = std::numeric_limits<int64_t>::max() - startTimeUs_;
    const int64_t end = startTimeUs_ + std::min<int64_t>(durationUs_, headroom);
    return std::max<int64_t>(end - kFirstSeekLeadUs, 0);
}

int64_t Demuxer::seekToTime(int64_t timeUs) {
    resetAfterSeek();
    if (videoStreamIndex() < 0) return landAt(timeUs);
    // A position beyond the end of the file (the end of a track, a wrong estimate) lands
    // shortly before the end instead: the last frames are what is wanted there.
    const int64_t landingTime = std::min(timeUs, landingLimitUs(timeUs));
    int64_t leadUs = 0;
    for (int attempt = 0; attempt < kMaxSeekAttempts; attempt++) {
        const int64_t targetUs = std::max<int64_t>(landingTime - leadUs, 0);
        const int64_t position = landAt(targetUs);
        if (position < 0) return position;
        if (queueFromVideoKeyFrame(timeUs)) return position;
        // The key frame the frame at `timeUs` needs lies before this landing: land earlier.
        clearQueuedPackets();
        if (targetUs == 0) {
            // From the start of the file there is no such key frame (a format that marks none, or
            // a seek position before the first frame): reading starts where libavformat landed.
            return landAt(targetUs);
        }
        leadUs = leadUs == 0 ? kFirstSeekLeadUs : leadUs * 2;
    }
    // The largest step was not enough (a group of pictures longer than a minute): from the start
    // of the file, where the first frame is a key frame for every format that has them.
    const int64_t position = landAt(0);
    if (position < 0) return position;
    if (queueFromVideoKeyFrame(timeUs)) return position;
    clearQueuedPackets();
    return landAt(0);
}

int Demuxer::seekAtPosition(int64_t position, int64_t timeUs) {
    resetAfterSeek();
    // The source already sits at `position`; realign FFmpeg's buffered state with it. AVSEEK_FORCE
    // makes avio_seek() drop any stale buffered bytes instead of serving them.
    if (avio_seek(formatContext_->pb, position, SEEK_SET | AVSEEK_FORCE) < 0) return AVERROR(EIO);
    if (avformat_seek_file(formatContext_, /*stream_index=*/-1, INT64_MIN, timeUs, INT64_MAX,
                           AVSEEK_FLAG_BACKWARD) < 0) {
        return AVERROR(EIO);
    }
    if (videoStreamIndex() < 0) return 0;
    // Like seekToTime(), with the first landing at the position the owner re-opened the source
    // at. An earlier landing needs the source to seek back; when it cannot, the owner is told
    // through pendingSeekPosition() and re-opens the source there (calling this again).
    const int64_t landingLimit = landingLimitUs(timeUs);
    int64_t leadUs = 0;
    for (int attempt = 0; attempt < kMaxSeekAttempts; attempt++) {
        if (queueFromVideoKeyFrame(timeUs)) return 0;
        clearQueuedPackets();
        leadUs = leadUs == 0 ? kFirstSeekLeadUs : leadUs * 2;
        const int64_t targetUs = std::max<int64_t>(std::min(timeUs, landingLimit) - leadUs, 0);
        if (landAt(targetUs) < 0) return AVERROR(EPIPE);
        if (targetUs == 0) return 0;  // no key frame to align with anywhere: read from the landing
    }
    return 0;
}

}  // namespace ffmedia3
