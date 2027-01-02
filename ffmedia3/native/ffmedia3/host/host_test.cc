// Host-side test harness for the FFMedia3 native core. Not shipped; it lets the decoders,
// demuxer, thumbnailer and (optionally) libass renderer be exercised on a desktop OS.
//
//   ffmedia3_host_test info   <file>
//   ffmedia3_host_test probe  <file>
//   ffmedia3_host_test audio  <file> [maxPackets]
//   ffmedia3_host_test video  <file> <maxFrames> <out.ppm>
//   ffmedia3_host_test media3mkv <file> [maxFrames]   (Media3 Matroska/TS packet flavours)
//   ffmedia3_host_test thumb  <file> <timeMs> <out.ppm> [fast|accurate]
//   ffmedia3_host_test cover  <file> <out.ppm>
//   ffmedia3_host_test seek   <file>
//   ffmedia3_host_test ass    <script.ass> <timeMs> <out.ppm> [fontsDir]
#include <algorithm>
#include <climits>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

extern "C" {
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>
}

#ifdef FFMEDIA3_HOST_HAS_LIBASS
#include "ass/ass_renderer.h"
#endif
#include "audio/audio_decoder.h"
#include "audio/audio_mime.h"
#include "extractor/demuxer.h"

#if defined(__has_feature)
#if __has_feature(address_sanitizer)
#include <sanitizer/lsan_interface.h>
#define FFMEDIA3_LEAK_CHECK() __lsan_do_recoverable_leak_check()
#endif
#endif
#ifndef FFMEDIA3_LEAK_CHECK
#define FFMEDIA3_LEAK_CHECK() ((void) 0)
#endif
#include "extractor/stream_mime.h"
#include "video/frame_scaler.h"
#include "video/nal_stream.h"
#include "video/video_decoder.h"
#include "video/video_mime.h"

namespace {

class FileByteReader : public ffmedia3::ByteReader {
public:
    explicit FileByteReader(const std::string& path) { file_ = fopen(path.c_str(), "rb"); }
    ~FileByteReader() override {
        if (file_ != nullptr) fclose(file_);
    }
    bool ok() const { return file_ != nullptr; }
    int read(uint8_t* buffer, int size) override {
        size_t n = fread(buffer, 1, static_cast<size_t>(size), file_);
        if (n == 0) return feof(file_) ? AVERROR_EOF : AVERROR(EIO);
        return static_cast<int>(n);
    }
    int64_t seek(int64_t position) override {
        if (fseeko(file_, static_cast<off_t>(position), SEEK_SET) != 0) return AVERROR(EIO);
        return position;
    }
    int64_t size() override {
        off_t current = ftello(file_);
        fseeko(file_, 0, SEEK_END);
        off_t end = ftello(file_);
        fseeko(file_, current, SEEK_SET);
        return end;
    }

private:
    FILE* file_ = nullptr;
};

bool writePpm(const std::string& path, const ffmedia3::RgbaImage& image) {
    FILE* file = fopen(path.c_str(), "wb");
    if (file == nullptr) return false;
    fprintf(file, "P6\n%d %d\n255\n", image.width, image.height);
    for (int y = 0; y < image.height; y++) {
        for (int x = 0; x < image.width; x++) {
            const uint8_t* p = &image.pixels[(static_cast<size_t>(y) * image.width + x) * 4];
            fwrite(p, 1, 3, file);
        }
    }
    fclose(file);
    return true;
}

// Writes an RGBA overlay over a dark grey background so that alpha is visible.
bool writeOverlayPpm(const std::string& path, const ffmedia3::RgbaImage& image, int canvasWidth, int canvasHeight,
                     const int64_t* bounds) {
    FILE* file = fopen(path.c_str(), "wb");
    if (file == nullptr) return false;
    fprintf(file, "P6\n%d %d\n255\n", canvasWidth, canvasHeight);
    std::vector<uint8_t> row(static_cast<size_t>(canvasWidth) * 3);
    for (int y = 0; y < canvasHeight; y++) {
        for (int x = 0; x < canvasWidth; x++) {
            uint8_t r = 48, g = 48, b = 48;
            const int ix = x - static_cast<int>(bounds[0]);
            const int iy = y - static_cast<int>(bounds[1]);
            if (ix >= 0 && iy >= 0 && ix < image.width && iy < image.height) {
                const uint8_t* p = &image.pixels[(static_cast<size_t>(iy) * image.width + ix) * 4];
                // Premultiplied over: out = src + dst * (1 - a)
                const uint8_t a = p[3];
                r = static_cast<uint8_t>(p[0] + (r * (255 - a)) / 255);
                g = static_cast<uint8_t>(p[1] + (g * (255 - a)) / 255);
                b = static_cast<uint8_t>(p[2] + (b * (255 - a)) / 255);
            }
            row[static_cast<size_t>(x) * 3] = r;
            row[static_cast<size_t>(x) * 3 + 1] = g;
            row[static_cast<size_t>(x) * 3 + 2] = b;
        }
        fwrite(row.data(), 1, row.size(), file);
    }
    fclose(file);
    return true;
}

int openDemuxer(const std::string& path, FileByteReader* reader, ffmedia3::Demuxer* demuxer) {
    if (!reader->ok()) {
        fprintf(stderr, "cannot open %s\n", path.c_str());
        return 1;
    }
    int result = demuxer->open();
    if (result < 0) {
        fprintf(stderr, "demuxer open failed: %s\n", av_err2str(result));
        return 1;
    }
    return 0;
}

const char* typeName(ffmedia3::TrackInfo::Type type) {
    switch (type) {
        case ffmedia3::TrackInfo::kAudio: return "audio";
        case ffmedia3::TrackInfo::kVideo: return "video";
        case ffmedia3::TrackInfo::kSubtitle: return "subtitle";
        default: return "other";
    }
}

int testInfo(const std::string& path) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    FFMEDIA3_LEAK_CHECK();
    printf("container: %s\n", demuxer.containerName().c_str());
    printf("duration: %.3f s, seekable: %s, bitrate: %lld\n", demuxer.durationUs() / 1e6,
           demuxer.isSeekable() ? "yes" : "no", static_cast<long long>(demuxer.bitRate()));
    for (const auto& entry : demuxer.metadata()) printf("metadata %s=%s\n", entry.first.c_str(), entry.second.c_str());
    for (int i = 0; i < demuxer.trackCount(); i++) {
        const ffmedia3::TrackInfo& track = demuxer.track(i);
        printf("track %d: disposition=0x%x blockAlign=%d %s codec=%s mime=%s lang=%s extradata=%zu", i, track.blockAlign,
               demuxer.formatContext()->streams[i]->disposition, typeName(track.type), track.codecName.c_str(),
               track.mimeType.empty() ? "-" : track.mimeType.c_str(), track.language.empty() ? "-" : track.language.c_str(),
               track.extradata.size());
        if (track.type == ffmedia3::TrackInfo::kVideo) {
            printf(" %dx%d sar=%d:%d fps=%lld/%lld rotation=%d", track.width, track.height, track.sarNum, track.sarDen,
                   static_cast<long long>(track.fpsNum), static_cast<long long>(track.fpsDen), track.rotationDegrees);
        } else if (track.type == ffmedia3::TrackInfo::kAudio) {
            printf(" %d Hz x %d ch pcmEncoding=%d", track.sampleRate, track.channels, track.pcmEncoding);
        } else if (track.mimeType == "text/x-ssa" && !track.extradata.empty()) {
            std::string serialized(track.extradata.begin(), track.extradata.end());
            printf(" ssaFormat=\"%s\"", serialized.substr(0, serialized.find('\n')).c_str());
        }
        printf("\n");
    }
    // Drain and summarise packets.
    const AVPacket* packet = nullptr;
    std::vector<int> counts(demuxer.trackCount(), 0);
    std::vector<int64_t> firstPts(demuxer.trackCount(), AV_NOPTS_VALUE);
    std::vector<int64_t> lastPts(demuxer.trackCount(), AV_NOPTS_VALUE);
    int total = 0;
    while (demuxer.readPacket(&packet) == 0) {
        int track = packet->stream_index;
        counts[track]++;
        total++;
        if (firstPts[track] == AV_NOPTS_VALUE) firstPts[track] = packet->pts;
        lastPts[track] = packet->pts;
        if (total > 100000) break;
    }
    FFMEDIA3_LEAK_CHECK();
    for (size_t i = 0; i < counts.size(); i++) {
        if (counts[i] == 0) continue;
        printf("packets track %zu: %d, pts %lld..%lld us\n", i, counts[i], static_cast<long long>(firstPts[i]),
               static_cast<long long>(lastPts[i]));
    }
    return 0;
}

int testProbe(const std::string& path) {
    FILE* file = fopen(path.c_str(), "rb");
    if (file == nullptr) return 1;
    std::vector<uint8_t> data(512 * 1024);
    size_t size = fread(data.data(), 1, data.size(), file);
    fclose(file);
    std::string name = ffmedia3::Demuxer::probe(data.data(), static_cast<int>(size));
    printf("probe: %s\n", name.empty() ? "(none)" : name.c_str());
    return name.empty() ? 1 : 0;
}

int findTrack(const ffmedia3::Demuxer& demuxer, ffmedia3::TrackInfo::Type type) {
    for (int i = 0; i < demuxer.trackCount(); i++) {
        if (demuxer.track(i).type == type && !demuxer.track(i).mimeType.empty()) return i;
    }
    return -1;
}

int testAudio(const std::string& path, int maxPackets) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kAudio);
    if (trackIndex < 0) {
        printf("no audio track\n");
        return 2;
    }
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    if (track.pcmEncoding >= 0) {
        printf("audio track is raw PCM (encoding %d), decoder not needed\n", track.pcmEncoding);
        return 0;
    }
    std::string decoderName = ffmedia3::audioDecoderForMimeType(track.mimeType);
    printf("mime=%s decoder=%s\n", track.mimeType.c_str(), decoderName.c_str());
    try {
        ffmedia3::AudioDecoder decoder(decoderName, track.extradata.empty() ? nullptr : track.extradata.data(),
                                       static_cast<int>(track.extradata.size()), track.sampleRate, track.channels,
                                       track.blockAlign);
        const AVPacket* packet = nullptr;
        int packets = 0;
        int frames = 0;
        int64_t bytes = 0;
        int64_t lastPts = AV_NOPTS_VALUE;
        bool monotonic = true;
        bool eos = false;
        while (packets < maxPackets && demuxer.readPacket(&packet) == 0) {
            if (packet->stream_index != trackIndex) continue;
            packets++;
            int result = decoder.sendPacket(packet->data, packet->size, packet->pts, false);
            if (result < 0 && result != AVERROR(EAGAIN)) {
                printf("sendPacket error %s\n", av_err2str(result));
                return 1;
            }
            while (decoder.hasFrame()) {
                const ffmedia3::AudioDecoder::Frame& frame = decoder.peekFrame();
                if (frame.endOfStream) eos = true;
                if (lastPts != AV_NOPTS_VALUE && frame.presentationTimeUs < lastPts) {
                    monotonic = false;
                    if (frames < 8) printf("  frame %d pts=%lld (previous %lld)\n", frames,
                                           (long long) frame.presentationTimeUs, (long long) lastPts);
                }
                if (frames < 4) printf("  frame %d pts=%lld size=%zu\n", frames, (long long) frame.presentationTimeUs, frame.pcm.size());
                lastPts = frame.presentationTimeUs;
                bytes += static_cast<int64_t>(frame.pcm.size());
                frames++;
                decoder.popFrame();
            }
        }
        decoder.sendPacket(nullptr, 0, 0, true);
        while (decoder.hasFrame()) {
            const ffmedia3::AudioDecoder::Frame& frame = decoder.peekFrame();
            if (frame.endOfStream) eos = true;
            bytes += static_cast<int64_t>(frame.pcm.size());
            frames++;
            decoder.popFrame();
        }
        printf("packets=%d frames=%d bytes=%lld (%.2f s at %d Hz) ptsMonotonic=%s eos=%s\n", packets, frames,
               static_cast<long long>(bytes), bytes / 2.0 / track.channels / track.sampleRate, track.sampleRate,
               monotonic ? "yes" : "NO", eos ? "yes" : "NO");
        return (frames > 0 && monotonic && eos) ? 0 : 1;
    } catch (const std::exception& e) {
        fprintf(stderr, "decoder error: %s\n", e.what());
        return 1;
    }
}

bool frameToPpm(const std::string& path, const AVFrame* frame) {
    SwsContext* sws = sws_getContext(frame->width, frame->height, static_cast<AVPixelFormat>(frame->format), frame->width,
                                     frame->height, AV_PIX_FMT_RGB24, SWS_BILINEAR, nullptr, nullptr, nullptr);
    if (sws == nullptr) return false;
    std::vector<uint8_t> rgb(static_cast<size_t>(frame->width) * frame->height * 3);
    uint8_t* slices[4] = {rgb.data(), nullptr, nullptr, nullptr};
    int strides[4] = {frame->width * 3, 0, 0, 0};
    sws_scale(sws, frame->data, frame->linesize, 0, frame->height, slices, strides);
    sws_freeContext(sws);
    FILE* file = fopen(path.c_str(), "wb");
    if (file == nullptr) return false;
    fprintf(file, "P6\n%d %d\n255\n", frame->width, frame->height);
    fwrite(rgb.data(), 1, rgb.size(), file);
    fclose(file);
    return true;
}

int testVideo(const std::string& path, int maxFrames, const std::string& outPath) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kVideo);
    if (trackIndex < 0) {
        printf("no video track\n");
        return 2;
    }
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    std::string decoderName = ffmedia3::videoDecoderForMimeType(track.mimeType);
    printf("mime=%s decoder=%s extradata=%zu\n", track.mimeType.c_str(), decoderName.c_str(), track.extradata.size());
    try {
        ffmedia3::VideoDecoder decoder(decoderName, track.extradata.empty() ? nullptr : track.extradata.data(),
                                       static_cast<int>(track.extradata.size()), track.width, track.height);
        const AVPacket* packet = nullptr;
        int frames = 0;
        int packets = 0;
        int64_t firstPts = AV_NOPTS_VALUE;
        int64_t lastPts = AV_NOPTS_VALUE;
        bool monotonic = true;
        bool saved = false;
        while (frames < maxFrames && demuxer.readPacket(&packet) == 0) {
            if (packet->stream_index != trackIndex) continue;
            packets++;
            decoder.sendPacket(packet->data, packet->size, packet->pts, false);
            while (true) {
                int64_t handle = decoder.receiveFrame();
                if (handle <= 0) break;
                int64_t info[ffmedia3::VideoDecoder::kFrameInfoSize];
                ffmedia3::VideoDecoder::fillFrameInfo(handle, info);
                if (firstPts == AV_NOPTS_VALUE) firstPts = info[ffmedia3::VideoDecoder::kInfoPresentationTimeUs];
                if (info[ffmedia3::VideoDecoder::kInfoPresentationTimeUs] < lastPts) monotonic = false;
                lastPts = info[ffmedia3::VideoDecoder::kInfoPresentationTimeUs];
                if (frames == 0) {
                    const AVFrame* first = ffmedia3::VideoDecoder::frameOf(handle);
                    printf("frame format=%s %dx%d linesize=%d/%d/%d range=%d primaries=%d trc=%d space=%d\n",
                           av_get_pix_fmt_name(static_cast<AVPixelFormat>(first->format)), first->width, first->height,
                           first->linesize[0], first->linesize[1], first->linesize[2], first->color_range,
                           first->color_primaries, first->color_trc, first->colorspace);
                }
                if (!saved && frames >= maxFrames / 2) {
                    saved = frameToPpm(outPath, ffmedia3::VideoDecoder::frameOf(handle));
                }
                ffmedia3::VideoDecoder::releaseFrame(handle);
                frames++;
            }
        }
        printf("packets=%d frames=%d %dx%d pts %lld..%lld us monotonic=%s saved=%s\n", packets, frames, track.width,
               track.height, static_cast<long long>(firstPts), static_cast<long long>(lastPts), monotonic ? "yes" : "NO",
               saved ? "yes" : "NO");
        return (frames > 0 && monotonic) ? 0 : 1;
    } catch (const std::exception& e) {
        fprintf(stderr, "decoder error: %s\n", e.what());
        return 1;
    }
}

// Splits an Annex B buffer into its NAL units (start-code delimited) and re-emits each one with
// a 4-byte big-endian length prefix — the sample flavour Media3's Matroska extractor hands to a
// decoder (it normalises every prefix to 4 bytes), while its initialization data stays Annex B.
static std::vector<uint8_t> annexbToLengthPrefixed(const uint8_t* data, size_t size) {
    std::vector<uint8_t> out;
    std::vector<std::pair<size_t, size_t>> units;  // (offset, length) of each NAL unit
    size_t i = 0;
    while (i + 2 < size) {
        if (data[i] != 0 || data[i + 1] != 0 || data[i + 2] != 1) {
            i++;
            continue;
        }
        // A start code begins here (its leading zeros are at or before i); the NAL unit starts
        // right after the 00 00 01.
        size_t unitStart = i + 3;
        // The unit ends right before the next start code; the zero bytes in front of a start
        // code belong to the code, not to the unit.
        size_t scan = unitStart;
        while (scan + 2 < size && !(data[scan] == 0 && data[scan + 1] == 0 && data[scan + 2] == 1)) scan++;
        size_t unitEnd = size;
        if (scan + 2 < size) {
            unitEnd = scan;
            while (unitEnd > unitStart && data[unitEnd - 1] == 0) unitEnd--;
        }
        if (unitEnd > unitStart) units.emplace_back(unitStart, unitEnd - unitStart);
        i = scan;
    }
    for (const auto& unit : units) {
        uint32_t length = static_cast<uint32_t>(unit.second);
        out.push_back(static_cast<uint8_t>(length >> 24));
        out.push_back(static_cast<uint8_t>(length >> 16));
        out.push_back(static_cast<uint8_t>(length >> 8));
        out.push_back(static_cast<uint8_t>(length));
        out.insert(out.end(), data + unit.first, data + unit.first + unit.second);
    }
    return out;
}

// Simulates the two H.264/HEVC packet flavours a Media3 player feeds this library, on top of our
// own demuxer:
//
//   1. Matroska via Media3's MatroskaExtractor: Annex B initialization data (start-code
//      delimited VPS/SPS/PPS) with samples whose NAL units carry 4-byte length prefixes. This
//      mismatched pair is what a device sees for MKV files, and what the packet normalisation in
//      VideoDecoder reconciles; without it, FFmpeg (configured for Annex B by the extradata)
//      cannot parse a single sample and every stream fails with ERROR_CODE_DECODING_FAILED.
//   2. MPEG-TS via Media3's TsExtractor: Annex B initialization data and Annex B samples — the
//      pass-through path, which the normalisation must not disturb.
//
// Both passes must decode the whole stream without a single rejected packet.
int testMedia3Mkv(const std::string& path, int maxFrames) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kVideo);
    if (trackIndex < 0) {
        printf("no video track\n");
        return 2;
    }
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    const std::string decoderName = ffmedia3::videoDecoderForMimeType(track.mimeType);
    if (decoderName != "hevc" && decoderName != "h264") {
        printf("not an H.264/HEVC track\n");
        return 2;
    }
    // FFmpeg's Matroska demuxer already delivers Annex B extradata and Annex B packets; that is
    // exactly the initialization data Media3's MatroskaExtractor builds from the hvcC record,
    // so it is used unchanged. (An avcC/hvcC record here means the track came from a length
    // prefixed container such as MP4; the "video" command already covers that flavour.)
    const std::vector<uint8_t>& annexb = track.extradata;
    const bool fourByte = annexb.size() >= 4 && annexb[0] == 0 && annexb[1] == 0 && annexb[2] == 0 && annexb[3] == 1;
    const bool threeByte = annexb.size() >= 3 && annexb[0] == 0 && annexb[1] == 0 && annexb[2] == 1;
    if (!fourByte && !threeByte) {
        printf("extradata is not Annex B (container flavour not supported by this test)\n");
        return 2;
    }

    // Reads every packet of the track into memory (the samples are tiny for generated media).
    std::vector<std::vector<uint8_t>> samples;
    std::vector<int64_t> timestamps;
    const AVPacket* packet = nullptr;
    while (demuxer.readPacket(&packet) == 0) {
        if (packet->stream_index != trackIndex) continue;
        samples.emplace_back(packet->data, packet->data + packet->size);
        timestamps.push_back(packet->pts);
        if (samples.size() >= static_cast<size_t>(maxFrames)) break;
    }

    int pass1Errors = 0;
    int pass1Frames = 0;
    try {
        ffmedia3::VideoDecoder decoder(decoderName, annexb.data(), static_cast<int>(annexb.size()), track.width,
                                       track.height);
        for (size_t i = 0; i < samples.size(); i++) {
            const std::vector<uint8_t> prefixed = annexbToLengthPrefixed(samples[i].data(), samples[i].size());
            if (prefixed.empty()) {
                pass1Errors++;
                continue;
            }
            if (decoder.sendPacket(prefixed.data(), static_cast<int>(prefixed.size()), timestamps[i], false) < 0) {
                pass1Errors++;
            }
            while (decoder.receiveFrame() > 0) pass1Frames++;
        }
    } catch (const std::exception& e) {
        printf("pass 1 decoder error: %s\n", e.what());
        return 1;
    }
    printf("pass1 (Annex B extradata, 4-byte length-prefixed samples): frames=%d rejected=%d\n", pass1Frames,
           pass1Errors);

    int pass2Errors = 0;
    int pass2Frames = 0;
    try {
        ffmedia3::VideoDecoder decoder(decoderName, annexb.data(), static_cast<int>(annexb.size()), track.width,
                                       track.height);
        for (size_t i = 0; i < samples.size(); i++) {
            if (decoder.sendPacket(samples[i].data(), static_cast<int>(samples[i].size()), timestamps[i], false) < 0) {
                pass2Errors++;
            }
            while (decoder.receiveFrame() > 0) pass2Frames++;
        }
    } catch (const std::exception& e) {
        printf("pass 2 decoder error: %s\n", e.what());
        return 1;
    }
    printf("pass2 (Annex B extradata, Annex B samples): frames=%d rejected=%d\n", pass2Frames, pass2Errors);

    const bool ok = pass1Errors == 0 && pass2Errors == 0 && pass1Frames > 0 && pass2Frames > 0 &&
                    pass1Frames >= static_cast<int>(samples.size()) / 2;
    printf("media3mkv %s\n", ok ? "ok" : "FAILED");
    return ok ? 0 : 1;
}

// Frame handle safety and decoder lifetime: handles that are stale, repeated or forged must be
// harmless, the end of the stream must be reported after the last frame, colour metadata left
// unspecified by the decoder must be completed from the container's transfer characteristic, and
// the decoder must reclaim frames that were never released. Must be leak-free.
int testHandles(const std::string& path) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kVideo);
    if (trackIndex < 0) return 2;
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    std::string decoderName = ffmedia3::videoDecoderForMimeType(track.mimeType);
    printf("codecs=%s\n", track.codecs.empty() ? "(none)" : track.codecs.c_str());
    std::vector<int64_t> kept;
    int frames = 0;
    int packets = 0;
    int failures = 0;
    int eof = 0;
    bool hintApplied = true;
    const bool h264OrHevc = track.mimeType == "video/hevc" || track.mimeType == "video/avc";
    const bool codecsOk = h264OrHevc == !track.codecs.empty();
    {
        // The stream is SDR with unspecified colour metadata; announcing PQ must complete it.
        ffmedia3::VideoDecoder decoder(decoderName, track.extradata.empty() ? nullptr : track.extradata.data(),
                                       static_cast<int>(track.extradata.size()), track.width, track.height, false,
                                       AVCOL_TRC_SMPTE2084);
        const AVPacket* packet = nullptr;
        while (demuxer.readPacket(&packet) == 0) {
            if (packet->stream_index != trackIndex) continue;
            packets++;
            decoder.sendPacket(packet->data, packet->size, packet->pts, false);
            int64_t handle;
            while ((handle = decoder.receiveFrame()) > 0) {
                if (frames % 2 == 0) {
                    ffmedia3::VideoDecoder::releaseFrame(handle);
                } else {
                    kept.push_back(handle);
                }
                frames++;
            }
        }
        decoder.sendPacket(nullptr, 0, 0, true);
        int64_t handle;
        while ((handle = decoder.receiveFrame()) > 0) {
            kept.push_back(handle);
            frames++;
        }
        eof = decoder.receiveFrame() == AVERROR_EOF;
        // Repeated release, stale resolve and stale info of every kept handle.
        for (int64_t stale : kept) {
            const AVFrame* frame = ffmedia3::VideoDecoder::frameOf(stale);
            if (frame == nullptr) {
                failures++;
                continue;
            }
            // Frames with their own HDR metadata keep it (the HLG file); frames with unspecified
            // metadata take the announced transfer.
            const bool keepsOwn = frame->color_trc != AVCOL_TRC_UNSPECIFIED &&
                                  frame->color_trc != AVCOL_TRC_SMPTE2084;
            if ((!keepsOwn && frame->color_trc != AVCOL_TRC_SMPTE2084) ||
                frame->color_primaries != AVCOL_PRI_BT2020 || frame->colorspace != AVCOL_SPC_BT2020_NCL) {
                hintApplied = false;
            }
            ffmedia3::VideoDecoder::releaseFrame(stale);
            ffmedia3::VideoDecoder::releaseFrame(stale);
            int64_t info[ffmedia3::VideoDecoder::kFrameInfoSize];
            if (ffmedia3::VideoDecoder::frameOf(stale) != nullptr || ffmedia3::VideoDecoder::fillFrameInfo(stale, info)) {
                failures++;
            }
        }
        // Forged handles: never issued, including values that alias live slots with wrong generations.
        const int64_t forged[] = {0, 1, -1, INT64_MIN, INT64_MAX, (int64_t) 1 << 32, ((int64_t) 1 << 32) - 1,
                                  kept.empty() ? 0 : kept.front() ^ (1 << 32)};
        for (int64_t handleValue : forged) {
            int64_t info[ffmedia3::VideoDecoder::kFrameInfoSize];
            ffmedia3::VideoDecoder::releaseFrame(handleValue);
            if (ffmedia3::VideoDecoder::frameOf(handleValue) != nullptr ||
                ffmedia3::VideoDecoder::fillFrameInfo(handleValue, info)) {
                failures++;
            }
        }
        // Every other frame is released here; the destructor must reclaim the rest. The decoder is
        // destroyed by a caller that never released the frames it still holds.
        for (size_t i = 0; i < kept.size(); i += 2) ffmedia3::VideoDecoder::releaseFrame(kept[i]);
        kept.clear();
    }
    FFMEDIA3_LEAK_CHECK();
    printf("handle test: packets=%d frames=%d eof=%s hintApplied=%s failures=%d\n", packets, frames,
           eof ? "yes" : "NO", hintApplied ? "yes" : "NO", failures);
    bool ok = frames > 0 && eof && hintApplied && failures == 0 && packets > 0 && codecsOk;
    printf("handle test: %s\n", ok ? "ok" : "FAILED");
    return ok ? 0 : 1;
}

// The frame a thumbnail is made of, obtained as the Kotlin thumbnail module obtains it: the
// demuxer's packets of the video track feed the video decoder, and the frame shown at the target
// time is scaled.
bool thumbnailAt(ffmedia3::Demuxer& demuxer, int trackIndex, int64_t timeUs, bool accurateSeek,
                 ffmedia3::RgbaImage* out) {
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    ffmedia3::VideoDecoder decoder(ffmedia3::preferredVideoDecoder(track.mimeType),
                                   track.extradata.empty() ? nullptr : track.extradata.data(),
                                   static_cast<int>(track.extradata.size()), track.width, track.height,
                                   /*lowLatency=*/true, AVCOL_TRC_UNSPECIFIED);
    // `timeUs` counts from the first frame of the video; the file's own clock may start later.
    const int64_t target = (track.startTimeUs < 0 ? 0 : track.startTimeUs) + timeUs;
    demuxer.seekToTime(target);
    decoder.flush();
    int64_t result = 0;
    int64_t beforeTarget = 0;
    AVPacket* packet = av_packet_alloc();
    while (packet != nullptr && result == 0) {
        av_packet_unref(packet);
        if (demuxer.takePacket(packet) < 0) break;
        if (packet->stream_index != trackIndex) {
            av_packet_unref(packet);
            continue;
        }
        const int64_t pts = packet->pts;
        decoder.sendPacket(packet->data, packet->size, pts, false);
        av_packet_unref(packet);
        for (int64_t frame = decoder.receiveFrame(); frame != 0 && result == 0; frame = decoder.receiveFrame()) {
            if (frame < 0) break;
            int64_t info[ffmedia3::VideoDecoder::kFrameInfoSize];
            ffmedia3::VideoDecoder::fillFrameInfo(frame, info);
            if (!accurateSeek || info[ffmedia3::VideoDecoder::kInfoPresentationTimeUs] >= target) {
                result = frame;
            } else {
                ffmedia3::VideoDecoder::releaseFrame(beforeTarget);
                beforeTarget = frame;
            }
        }
    }
    if (result == 0) result = beforeTarget;
    av_packet_free(&packet);
    if (result == 0) return false;
    ffmedia3::FrameScaler scaler;
    const bool scaled = scaler.scale(ffmedia3::VideoDecoder::frameOf(result), 320, 320, track.rotationDegrees, out);
    ffmedia3::VideoDecoder::releaseFrame(result);
    return scaled;
}

int testThumb(const std::string& path, long timeMs, const std::string& outPath, bool accurate) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    const int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kVideo);
    if (trackIndex < 0) {
        printf("no video track\n");
        return 1;
    }
    ffmedia3::RgbaImage image;
    if (!thumbnailAt(demuxer, trackIndex, timeMs * 1000, accurate, &image)) {
        printf("thumbnail failed\n");
        return 1;
    }
    writePpm(outPath, image);
    printf("thumbnail %dx%d -> %s\n", image.width, image.height, outPath.c_str());
    return 0;
}

// Cover art is an image attachment of the container (the Kotlin media module decodes it with the
// platform's image decoder); the harness writes the attached bytes out as they are.
int testCover(const std::string& path, const std::string& outPath) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    for (const ffmedia3::AttachmentInfo& attachment : demuxer.attachments()) {
        if (attachment.isFont || attachment.data.empty() || attachment.mimeType.rfind("image/", 0) != 0) continue;
        FILE* out = fopen(outPath.c_str(), "wb");
        if (out == nullptr) return 1;
        const size_t written = fwrite(attachment.data.data(), 1, attachment.data.size(), out);
        fclose(out);
        printf("cover %s, %zu bytes -> %s\n", attachment.mimeType.c_str(), attachment.data.size(), outPath.c_str());
        return written == attachment.data.size() ? 0 : 1;
    }
    printf("no cover art\n");
    return 1;
}

int testSeek(const std::string& path) {
    FileByteReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (openDemuxer(path, &reader, &demuxer) != 0) return 1;
    int64_t duration = demuxer.durationUs();
    if (duration < 0 || !demuxer.isSeekable()) {
        printf("not seekable\n");
        return 2;
    }
    int trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kVideo);
    if (trackIndex < 0) trackIndex = findTrack(demuxer, ffmedia3::TrackInfo::kAudio);
    for (double fraction : {0.75, 0.25, 0.5, 0.0}) {
        int64_t position = demuxer.seekToTime(static_cast<int64_t>(duration * fraction));
        const AVPacket* packet = nullptr;
        int64_t firstPts = AV_NOPTS_VALUE;
        while (demuxer.readPacket(&packet) == 0) {
            if (packet->stream_index != trackIndex) continue;
            firstPts = packet->pts;
            break;
        }
        printf("seek %3.0f%% -> position %lld, first packet pts %.3f s\n", fraction * 100,
               static_cast<long long>(position), firstPts == AV_NOPTS_VALUE ? -1.0 : firstPts / 1e6);
    }
    return 0;
}

#ifdef FFMEDIA3_HOST_HAS_LIBASS
int testAss(const std::string& path, long timeMs, const std::string& outPath, const std::string& fontsDir, const std::string& languageTag) {
    FILE* file = fopen(path.c_str(), "rb");
    if (file == nullptr) return 1;
    std::string script;
    char buffer[4096];
    size_t n;
    while ((n = fread(buffer, 1, sizeof(buffer), file)) > 0) script.append(buffer, n);
    fclose(file);
    try {
        ffmedia3::AssFontConfig fonts;
        if (!fontsDir.empty()) fonts.directories.push_back(fontsDir);
        fonts.languageTag = languageTag;
        ffmedia3::AssTrack track(script, fonts);
        std::vector<int64_t> times = track.eventTimes(100000);
        printf("events=%d times=%zu (%lld..%lld us)\n", track.eventCount(), times.size(),
               static_cast<long long>(times.empty() ? -1 : times.front()),
               static_cast<long long>(times.empty() ? -1 : times.back()));
        int64_t bounds[4] = {0, 0, 0, 0};
        ffmedia3::RgbaImage image;
        if (!track.render(timeMs * 1000, 640, 360, bounds, &image)) {
            printf("nothing rendered at %ld ms\n", timeMs);
            return 1;
        }
        writeOverlayPpm(outPath, image, 640, 360, bounds);
        printf("rendered %dx%d at (%lld,%lld) -> %s\n", image.width, image.height, static_cast<long long>(bounds[0]),
               static_cast<long long>(bounds[1]), outPath.c_str());
        return 0;
    } catch (const std::exception& e) {
        fprintf(stderr, "libass error: %s\n", e.what());
        return 1;
    }
}
#endif

}  // namespace

int main(int argc, char** argv) {
    av_log_set_level(getenv("FFMEDIA3_DEBUG") != nullptr ? AV_LOG_DEBUG : AV_LOG_ERROR);
    if (argc < 3) {
        fprintf(stderr, "usage: %s <info|probe|audio|video|thumb|cover|seek|ass> <file> [...]\n", argv[0]);
        return 2;
    }
    std::string command = argv[1];
    std::string path = argv[2];
    if (command == "decs") {
        void* iterator = nullptr;
        const AVCodec* codec = nullptr;
        while ((codec = av_codec_iterate(&iterator)) != nullptr) {
            if (av_codec_is_decoder(codec) && strstr(codec->name, path.c_str()) != nullptr) {
                printf("%s (%s)\n", codec->name, av_get_media_type_string(codec->type));
            }
        }
        return 0;
    }
    if (command == "info") return testInfo(path);
    if (command == "probe") return testProbe(path);
    if (command == "audio") return testAudio(path, argc > 3 ? atoi(argv[3]) : 100000);
    if (command == "video") return testVideo(path, argc > 3 ? atoi(argv[3]) : 30, argc > 4 ? argv[4] : "/tmp/frame.ppm");
    if (command == "handles") return testHandles(path);
    if (command == "media3mkv") return testMedia3Mkv(path, argc > 3 ? atoi(argv[3]) : 40);
    if (command == "thumb") {
        return testThumb(path, argc > 3 ? atol(argv[3]) : 1000, argc > 4 ? argv[4] : "/tmp/thumb.ppm",
                         argc > 5 ? strcmp(argv[5], "fast") != 0 : true);
    }
    if (command == "cover") return testCover(path, argc > 3 ? argv[3] : "/tmp/cover.ppm");
    if (command == "seek") return testSeek(path);
#ifdef FFMEDIA3_HOST_HAS_LIBASS
    if (command == "ass") {
        return testAss(path, argc > 3 ? atol(argv[3]) : 1000, argc > 4 ? argv[4] : "/tmp/ass.ppm",
                       argc > 5 ? argv[5] : "", argc > 6 ? argv[6] : "");
    }
#endif
    fprintf(stderr, "unknown command %s\n", command.c_str());
    return 2;
}
