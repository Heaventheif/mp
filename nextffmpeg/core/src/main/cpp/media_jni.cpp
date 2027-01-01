#include "common.h"
#include "video_math.h"

#include <android/bitmap.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

extern "C" {
#include <libavutil/display.h>
}

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <new>
#include <thread>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

using namespace nextffmpeg;

constexpr int kStreamVideo = 0;
constexpr int kStreamAudio = 1;
constexpr int kStreamSubtitle = 2;
constexpr int kStreamOther = 3;
constexpr int kIoBufferSize = 32 * 1024;
constexpr int kMaxDimension = nextffmpeg::kMaxVideoDimension;
constexpr int kMaxThumbnailPackets = 8192;
// One thousand years in milliseconds. Clamps unknown-duration requests so
// timestamp rescaling stays far below INT64_MAX.
constexpr int64_t kMaxThumbnailTimeMs = 1000LL * 60 * 60 * 24 * 365 * 1000;

// ---------------------------------------------------------------------------
// File-descriptor backed AVIO (content:// Uris). The native session owns a
// duplicate of the descriptor, so the caller can close its descriptor after
// open and the session still reads from the same open file.
// ---------------------------------------------------------------------------

struct FdIo {
    int fd = -1;
    int64_t start = 0;
    int64_t length = -1;
    int64_t position = 0;
    int64_t fileSize = -1;
    bool seekable = false;
};

bool SafeAdd(int64_t a, int64_t b, int64_t* out) {
    if (b > 0 && a > INT64_MAX - b) return false;
    if (b < 0 && a < INT64_MIN - b) return false;
    *out = a + b;
    return true;
}

int64_t FdSize(const FdIo* io) {
    if (io->length >= 0) return io->length;
    if (io->fileSize < 0) return -1;
    return std::max<int64_t>(0, io->fileSize - io->start);
}

int FdRead(void* opaque, uint8_t* buffer, int bufferSize) {
    auto* io = static_cast<FdIo*>(opaque);
    const int64_t total = FdSize(io);
    if (total >= 0 && io->position >= total) return AVERROR_EOF;
    int request = bufferSize;
    if (total >= 0) request = static_cast<int>(std::min<int64_t>(request, total - io->position));
    if (request <= 0) return AVERROR_EOF;
    int64_t absolute = 0;
    if (io->seekable && !SafeAdd(io->start, io->position, &absolute)) return AVERROR_EOF;
    // pread() fails with ESPIPE on pipes and other non-seekable descriptors.
    const ssize_t readBytes = io->seekable
        ? pread(io->fd, buffer, static_cast<size_t>(request), absolute)
        : read(io->fd, buffer, static_cast<size_t>(request));
    if (readBytes < 0) return AVERROR(errno == EINTR ? EAGAIN : errno);
    if (readBytes == 0) return AVERROR_EOF;
    io->position += readBytes;
    return static_cast<int>(readBytes);
}

int64_t FdSeek(void* opaque, int64_t offset, int whence) {
    auto* io = static_cast<FdIo*>(opaque);
    if (!io->seekable) return -1;
    const int64_t total = FdSize(io);
    int64_t target;
    if (whence == AVSEEK_SIZE) {
        return total;
    } else if (whence == SEEK_SET) {
        target = offset;
    } else if (whence == SEEK_CUR) {
        if (!SafeAdd(io->position, offset, &target)) return -1;
    } else if (whence == SEEK_END) {
        if (total < 0 || !SafeAdd(total, offset, &target)) return -1;
    } else {
        return -1;
    }
    if (target < 0) return -1;
    if (total >= 0 && target > total) target = total;
    io->position = target;
    return target;
}

// ---------------------------------------------------------------------------
// Media session
// ---------------------------------------------------------------------------

// Releases an AVIOContext created with avio_alloc_context() together with the
// buffer it took over. avformat_close_input() leaves custom I/O (opened with
// AVFMT_FLAG_CUSTOM_IO) to the caller, and avio_context_free() does not release
// the buffer (FFmpeg 9.0.1, libavformat/aviobuf.c), so the buffer is freed
// first. av_freep() clears the field, which also keeps this safe with a
// libavformat that releases the buffer itself.
void FreeCustomAvio(AVIOContext** avio) {
    if (*avio == nullptr) return;
    av_freep(&(*avio)->buffer);
    avio_context_free(avio);
}

struct MediaContext {
    AVFormatContext* format = nullptr;
    AVIOContext* avio = nullptr;
    FdIo* fdIo = nullptr;
    int fd = -1;

    AVCodecContext* videoCodec = nullptr;
    int videoStreamIndex = -1;
    AVFrame* frame = nullptr;
    AVFrame* selected = nullptr;
    std::vector<uint8_t> rotatedRgba;
    SwsContext* hdrSws = nullptr;

    ~MediaContext() {
        if (hdrSws != nullptr) sws_freeContext(hdrSws);
        av_frame_free(&frame);
        av_frame_free(&selected);
        avcodec_free_context(&videoCodec);
        if (format != nullptr) {
            avformat_close_input(&format);
        }
        FreeCustomAvio(&avio);
        delete fdIo;
        if (fd >= 0) close(fd);
    }
};

std::string MetadataValue(AVDictionary* metadata, const char* key) {
    if (metadata == nullptr) return {};
    const AVDictionaryEntry* entry = av_dict_get(metadata, key, nullptr, 0);
    return entry != nullptr && entry->value != nullptr ? entry->value : std::string();
}

// NewStringUTF needs Modified UTF-8. Metadata can hold 4-byte UTF-8 (emoji)
// or invalid bytes, which abort CheckJNI builds. Build the String from raw
// bytes with StandardCharsets.UTF_8 instead.
struct Utf8StringJni {
    jclass clazz = nullptr;
    jmethodID constructor = nullptr;
    jobject utf8 = nullptr;
};

Utf8StringJni& GetUtf8StringJni(JNIEnv* env) {
    static Utf8StringJni cached;
    static std::mutex mutex;
    std::lock_guard<std::mutex> lock(mutex);
    if (cached.clazz != nullptr) return cached;
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) {
        env->ExceptionClear();
        return cached;
    }
    Utf8StringJni next;
    next.clazz = static_cast<jclass>(env->NewGlobalRef(stringClass));
    next.constructor = env->GetMethodID(stringClass, "<init>", "([BLjava/nio/charset/Charset;)V");
    env->DeleteLocalRef(stringClass);
    jclass charsetsClass = env->FindClass("java/nio/charset/StandardCharsets");
    if (charsetsClass != nullptr) {
        jfieldID utf8Field = env->GetStaticFieldID(charsetsClass, "UTF_8", "Ljava/nio/charset/Charset;");
        if (utf8Field != nullptr) {
            jobject local = env->GetStaticObjectField(charsetsClass, utf8Field);
            if (local != nullptr) {
                next.utf8 = env->NewGlobalRef(local);
                env->DeleteLocalRef(local);
            }
        }
        env->DeleteLocalRef(charsetsClass);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (next.clazz == nullptr || next.constructor == nullptr || next.utf8 == nullptr) {
        if (next.clazz != nullptr) env->DeleteGlobalRef(next.clazz);
        if (next.utf8 != nullptr) env->DeleteGlobalRef(next.utf8);
        return cached;
    }
    cached = next;
    return cached;
}

jstring NewUtf8String(JNIEnv* env, const std::string& value) {
    Utf8StringJni& jni = GetUtf8StringJni(env);
    if (jni.clazz == nullptr || jni.constructor == nullptr || jni.utf8 == nullptr) return nullptr;
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(value.size()));
    if (bytes == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    if (!value.empty()) {
        env->SetByteArrayRegion(
            bytes, 0, static_cast<jsize>(value.size()),
            reinterpret_cast<const jbyte*>(value.data()));
    }
    jstring result = nullptr;
    if (!env->ExceptionCheck()) {
        result = static_cast<jstring>(env->NewObject(jni.clazz, jni.constructor, bytes, jni.utf8));
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        result = nullptr;
    }
    env->DeleteLocalRef(bytes);
    return result;
}

jobjectArray ToStringArray(JNIEnv* env, const std::vector<std::string>& values) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (array == nullptr) return nullptr;
    for (size_t i = 0; i < values.size(); ++i) {
        jstring value = NewUtf8String(env, values[i]);
        if (value == nullptr) {
            LOGW("Dropped a metadata string that could not be converted to a Java String.");
            value = env->NewStringUTF("");
        }
        env->SetObjectArrayElement(array, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return array;
}

int RotationFromStream(const AVStream* stream) {
    int rotation = 0;
    const AVPacketSideData* matrix = av_packet_side_data_get(
        stream->codecpar->coded_side_data,
        stream->codecpar->nb_coded_side_data,
        AV_PKT_DATA_DISPLAYMATRIX);
    if (matrix != nullptr && matrix->size >= 9 * static_cast<int>(sizeof(int32_t))) {
        const double theta = av_display_rotation_get(reinterpret_cast<const int32_t*>(matrix->data));
        if (std::isfinite(theta)) {
            rotation = static_cast<int>(-theta);
        }
    } else {
        const AVDictionaryEntry* rotateTag = av_dict_get(stream->metadata, "rotate", nullptr, 0);
        if (rotateTag != nullptr && rotateTag->value != nullptr) {
            rotation = atoi(rotateTag->value);
        }
    }
    return NormalizeRotation(rotation);
}

bool IsBitmapSubtitle(const AVCodecParameters* parameters) {
    switch (parameters->codec_id) {
        case AV_CODEC_ID_HDMV_PGS_SUBTITLE:
        case AV_CODEC_ID_DVD_SUBTITLE:
        case AV_CODEC_ID_DVB_SUBTITLE:
        case AV_CODEC_ID_XSUB:
            return true;
        default:
            return false;
    }
}

MediaContext* OpenWithFormat(JNIEnv*, AVFormatContext* format, AVIOContext* avio,
                             FdIo* fdIo, int fd) {
    if (format == nullptr) return nullptr;
    const int found = avformat_find_stream_info(format, nullptr);
    if (found < 0) {
        LOGE("avformat_find_stream_info failed: %s", AvErrorString(found).c_str());
        if (format->pb == avio) format->pb = nullptr;
        avformat_close_input(&format);
        FreeCustomAvio(&avio);
        delete fdIo;
        if (fd >= 0) close(fd);
        return nullptr;
    }
    auto context = std::make_unique<MediaContext>();
    context->format = format;
    context->avio = avio;
    context->fdIo = fdIo;
    context->fd = fd;
    context->frame = av_frame_alloc();
    context->selected = av_frame_alloc();
    if (context->frame == nullptr || context->selected == nullptr) return nullptr;
    return context.release();
}

int FindPrimaryVideoStream(const AVFormatContext* format) {
    int fallback = -1;
    for (unsigned i = 0; i < format->nb_streams; ++i) {
        const AVStream* stream = format->streams[i];
        if (stream->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) continue;
        if ((stream->disposition & AV_DISPOSITION_ATTACHED_PIC) != 0) continue;
        if (avcodec_find_decoder(stream->codecpar->codec_id) == nullptr) continue;
        if ((stream->disposition & AV_DISPOSITION_DEFAULT) != 0) return static_cast<int>(i);
        if (fallback < 0) fallback = static_cast<int>(i);
    }
    return fallback;
}

bool EnsureVideoCodec(MediaContext* context, AVStream* stream, int streamIndex) {
    if (context->videoCodec != nullptr && context->videoStreamIndex == streamIndex) return true;
    avcodec_free_context(&context->videoCodec);
    context->videoStreamIndex = -1;
    const AVCodec* decoder = avcodec_find_decoder(stream->codecpar->codec_id);
    if (decoder == nullptr) {
        LOGE("No decoder for thumbnail stream codec %d", static_cast<int>(stream->codecpar->codec_id));
        return false;
    }
    AVCodecContext* codec = avcodec_alloc_context3(decoder);
    if (codec == nullptr) return false;
    int result = avcodec_parameters_to_context(codec, stream->codecpar);
    if (result < 0) {
        avcodec_free_context(&codec);
        return false;
    }
    codec->pkt_timebase = stream->time_base;
    // One thumbnail is decoded at a time; a small pool is enough.
    codec->thread_count = std::min(4, std::max(1, static_cast<int>(std::thread::hardware_concurrency())));
    codec->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
    codec->err_recognition = AV_EF_IGNORE_ERR;
    if (stream->codecpar->width > kMaxDimension || stream->codecpar->height > kMaxDimension) {
        LOGE("Thumbnail stream dimensions %dx%d exceed the limit per side.",
             stream->codecpar->width, stream->codecpar->height);
        avcodec_free_context(&codec);
        return false;
    }
    codec->max_pixels = static_cast<int64_t>(kMaxDimension) * kMaxDimension;
    result = avcodec_open2(codec, decoder, nullptr);
    if (result < 0) {
        LOGE("Thumbnail decoder open failed: %s", AvErrorString(result).c_str());
        avcodec_free_context(&codec);
        return false;
    }
    context->videoCodec = codec;
    context->videoStreamIndex = streamIndex;
    return true;
}

int64_t FrameTimestamp(const AVFrame* frame) {
    if (frame->best_effort_timestamp != AV_NOPTS_VALUE) return frame->best_effort_timestamp;
    if (frame->pts != AV_NOPTS_VALUE) return frame->pts;
    return AV_NOPTS_VALUE;
}

// Consumes all currently available output frames. Moves the first frame at or
// after targetPts into selected, otherwise keeps the newest earlier frame as
// fallback. Returns false only on a fatal receive error.
bool ConsumeVideoFrames(MediaContext* context, int64_t targetPts, bool* reached, bool* endOfStream) {
    while (true) {
        av_frame_unref(context->frame);
        const int received = avcodec_receive_frame(context->videoCodec, context->frame);
        if (received == 0) {
            const int64_t pts = FrameTimestamp(context->frame);
            if (pts != AV_NOPTS_VALUE && pts >= targetPts) {
                av_frame_unref(context->selected);
                av_frame_move_ref(context->selected, context->frame);
                *reached = true;
                return true;
            }
            // Keep the last decodable frame before the target; it is the answer
            // when the stream ends before reaching the target.
            av_frame_unref(context->selected);
            av_frame_move_ref(context->selected, context->frame);
            continue;
        }
        if (received == AVERROR(EAGAIN)) return true;
        if (received == AVERROR_EOF) {
            *endOfStream = true;
            return true;
        }
        LOGE("avcodec_receive_frame(thumbnail) failed: %s", AvErrorString(received).c_str());
        return false;
    }
}

// Returns true when the decoder accepted the packet (or the null flush packet).
bool SendVideoPacket(MediaContext* context, AVPacket* packet, int64_t targetPts,
                     bool* reached, bool* endOfStream) {
    while (true) {
        const int sent = avcodec_send_packet(context->videoCodec, packet);
        if (sent == 0) return true;
        if (sent == AVERROR(EAGAIN)) {
            if (!ConsumeVideoFrames(context, targetPts, reached, endOfStream) || *reached || *endOfStream) {
                return *reached || *endOfStream;
            }
            continue;
        }
        if (sent == AVERROR_EOF) {
            *endOfStream = true;
            return false;
        }
        LOGE("avcodec_send_packet(thumbnail) failed: %s", AvErrorString(sent).c_str());
        return false;
    }
}

bool DecodeThumbnailFrame(MediaContext* context, AVStream* stream, int streamIndex, int64_t targetMs) {
    AVCodecContext* codec = context->videoCodec;
    if (stream->time_base.num <= 0 || stream->time_base.den <= 0) return false;
    av_frame_unref(context->selected);
    avcodec_flush_buffers(codec);

    const int64_t startPts = stream->start_time != AV_NOPTS_VALUE ? stream->start_time : 0;
    // Clamp before rescaling so a huge or unknown-duration request cannot
    // overflow targetPts.
    const int64_t safeTargetMs = std::clamp<int64_t>(targetMs, 0, kMaxThumbnailTimeMs);
    const int64_t scaledTarget = av_rescale_q(safeTargetMs, AVRational{1, 1000}, stream->time_base);
    int64_t targetPts = startPts;
    if (!SafeAdd(startPts, scaledTarget, &targetPts)) targetPts = startPts;

    int seekResult = av_seek_frame(context->format, streamIndex, targetPts, AVSEEK_FLAG_BACKWARD);
    if (seekResult < 0) {
        LOGW("Seek for thumbnail failed (%s); decoding from the current position.", AvErrorString(seekResult).c_str());
        avcodec_flush_buffers(codec);
    }

    AVPacket* packet = av_packet_alloc();
    if (packet == nullptr) return false;
    bool reached = false;
    bool endOfStream = false;
    bool fatal = false;
    int packetCount = 0;

    while (!reached && !endOfStream) {
        if (++packetCount > kMaxThumbnailPackets) {
            LOGW("Thumbnail decode stopped after %d packets without reaching the target.", kMaxThumbnailPackets);
            break;
        }
        const int read = av_read_frame(context->format, packet);
        if (read < 0) {
            // Flush delayed frames from the decoder.
            if (SendVideoPacket(context, nullptr, targetPts, &reached, &endOfStream)) {
                if (!reached && !endOfStream) {
                    if (!ConsumeVideoFrames(context, targetPts, &reached, &endOfStream)) fatal = true;
                }
            }
            break;
        }
        if (packet->stream_index == streamIndex) {
            if (!SendVideoPacket(context, packet, targetPts, &reached, &endOfStream)) {
                av_packet_unref(packet);
                if (!reached && !endOfStream) fatal = true;
                break;
            }
            if (!reached && !endOfStream && !ConsumeVideoFrames(context, targetPts, &reached, &endOfStream)) {
                fatal = true;
                av_packet_unref(packet);
                break;
            }
        }
        av_packet_unref(packet);
    }
    av_packet_free(&packet);
    if (fatal) return false;
    return context->selected != nullptr && context->selected->width > 0 && context->selected->data[0] != nullptr;
}

SwsContext* CreateThumbnailConverter(const AVFrame* frame, int outputWidth, int outputHeight) {
    SwsContext* sws = sws_getContext(
        frame->width,
        frame->height,
        static_cast<AVPixelFormat>(frame->format),
        outputWidth,
        outputHeight,
        AV_PIX_FMT_RGBA,
        SWS_BICUBIC,
        nullptr,
        nullptr,
        nullptr);
    if (sws == nullptr) return nullptr;
    int colorspace = SWS_CS_ITU601;
    if (frame->colorspace == AVCOL_SPC_BT709) {
        colorspace = SWS_CS_ITU709;
    } else if (frame->colorspace == AVCOL_SPC_BT2020_NCL || frame->colorspace == AVCOL_SPC_BT2020_CL) {
        colorspace = SWS_CS_BT2020;
    } else if (frame->colorspace == AVCOL_SPC_UNSPECIFIED && frame->height >= 720) {
        colorspace = SWS_CS_ITU709;
    }
    const int sourceRange = frame->color_range == AVCOL_RANGE_JPEG ? 1 : 0;
    const int* coefficients = sws_getCoefficients(colorspace);
    sws_setColorspaceDetails(sws, coefficients, sourceRange, coefficients, 1, 0, 1 << 16, 1 << 16);
    return sws;
}

jobject ThumbnailBitmap(JNIEnv* env, MediaContext* context, AVFrame* frame, int maxWidth, int maxHeight, int rotation) {
    const bool quarterTurn = rotation == 90 || rotation == 270;
    const int displayWidth = quarterTurn ? frame->height : frame->width;
    const int displayHeight = quarterTurn ? frame->width : frame->height;
    if (!IsValidVideoDimension(frame->width, frame->height) ||
        !IsValidVideoDimension(displayWidth, displayHeight)) {
        return nullptr;
    }

    const double scale = std::min({
        1.0,
        static_cast<double>(maxWidth) / displayWidth,
        static_cast<double>(maxHeight) / displayHeight,
    });
    const int outputWidth = std::max(1, static_cast<int>(std::lround(displayWidth * scale)));
    const int outputHeight = std::max(1, static_cast<int>(std::lround(displayHeight * scale)));

    jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
    if (configClass == nullptr) return nullptr;
    jfieldID argbField = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    jobject config = argbField != nullptr ? env->GetStaticObjectField(configClass, argbField) : nullptr;
    env->DeleteLocalRef(configClass);
    if (config == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
    if (bitmapClass == nullptr) {
        env->DeleteLocalRef(config);
        return nullptr;
    }
    jmethodID createBitmap = env->GetStaticMethodID(
        bitmapClass, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    jobject bitmap = createBitmap != nullptr
        ? env->CallStaticObjectMethod(bitmapClass, createBitmap, outputWidth, outputHeight, config)
        : nullptr;
    env->DeleteLocalRef(config);
    env->DeleteLocalRef(bitmapClass);
    if (bitmap == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    AndroidBitmapInfo info{};
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width != static_cast<uint32_t>(outputWidth) ||
        info.height != static_cast<uint32_t>(outputHeight) ||
        info.stride < static_cast<uint32_t>(outputWidth) * 4) {
        return nullptr;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr) {
        return nullptr;
    }

    // Convert at the scaled, pre-rotation size, then rotate while copying to
    // the bitmap. For a quarter turn, the pre-rotation dimensions are swapped.
    const int preWidth = quarterTurn ? outputHeight : outputWidth;
    const int preHeight = quarterTurn ? outputWidth : outputHeight;
    if (preWidth <= 0 || preHeight <= 0 || preWidth > kMaxDimension || preHeight > kMaxDimension) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return nullptr;
    }
    std::vector<uint8_t> converted;
    try {
        converted.resize(static_cast<size_t>(preWidth) * static_cast<size_t>(preHeight) * 4u);
    } catch (const std::bad_alloc&) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return nullptr;
    }
    uint8_t* destination[4] = {converted.data(), nullptr, nullptr, nullptr};
    int destinationStride[4] = {preWidth * 4, 0, 0, 0};
    int rows = 0;
    if (IsHdrTransfer(frame)) {
        const bool ok = ConvertFrameWithColorManagement(
            &context->hdrSws,
            frame,
            preWidth,
            preHeight,
            AV_PIX_FMT_RGBA,
            destination,
            destinationStride,
            AVCOL_SPC_RGB,
            AVCOL_RANGE_JPEG,
            AVCOL_TRC_IEC61966_2_1);
        rows = ok ? preHeight : 0;
    } else {
        SwsContext* sws = CreateThumbnailConverter(frame, preWidth, preHeight);
        if (sws == nullptr) {
            AndroidBitmap_unlockPixels(env, bitmap);
            return nullptr;
        }
        rows = sws_scale(sws, frame->data, frame->linesize, 0, frame->height, destination, destinationStride);
        sws_freeContext(sws);
    }
    if (rows <= 0) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return nullptr;
    }

    auto* output = static_cast<uint8_t*>(pixels);
    if (rotation == 0) {
        for (int y = 0; y < outputHeight; ++y) {
            memcpy(output + static_cast<size_t>(y) * info.stride, converted.data() + static_cast<size_t>(y) * preWidth * 4,
                   static_cast<size_t>(outputWidth) * 4);
        }
    } else {
        const uint32_t* src = reinterpret_cast<const uint32_t*>(converted.data());
        for (int y = 0; y < outputHeight; ++y) {
            auto* row = reinterpret_cast<uint32_t*>(output + static_cast<size_t>(y) * info.stride);
            for (int x = 0; x < outputWidth; ++x) {
                int sx;
                int sy;
                RotatedSourcePixel(rotation, preWidth, preHeight, x, y, &sx, &sy);
                row[x] = src[static_cast<size_t>(sy) * static_cast<size_t>(preWidth) + static_cast<size_t>(sx)];
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return bitmap;
}

}  // namespace

// ===========================================================================
// Media JNI
// ===========================================================================

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaOpenPath(JNIEnv* env, jobject, jstring path) {
    const std::string filePath = JStringToString(env, path);
    if (filePath.empty()) return 0;
    AVFormatContext* format = nullptr;
    // Only local files are allowed. This blocks pipe: and other protocols.
    AVDictionary* options = nullptr;
    av_dict_set(&options, "protocol_whitelist", "file", 0);
    const int opened = avformat_open_input(&format, filePath.c_str(), nullptr, &options);
    av_dict_free(&options);
    if (opened < 0) {
        LOGE("avformat_open_input(%s) failed: %s", filePath.c_str(), AvErrorString(opened).c_str());
        if (format != nullptr) avformat_free_context(format);
        return 0;
    }
    MediaContext* context = OpenWithFormat(env, format, nullptr, nullptr, -1);
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaOpenFd(
    JNIEnv* env,
    jobject,
    jint fd,
    jlong offset,
    jlong length) {
    if (fd < 0) return 0;
    const int duplicated = dup(fd);
    if (duplicated < 0) {
        LOGE("dup() failed for media descriptor: %s", strerror(errno));
        return 0;
    }
    auto* io = new (std::nothrow) FdIo();
    if (io == nullptr) {
        close(duplicated);
        return 0;
    }
    io->fd = duplicated;
    io->start = std::max<int64_t>(0, offset);
    io->length = length >= 0 ? length : -1;
    struct stat fileInfo{};
    if (fstat(duplicated, &fileInfo) == 0 && S_ISREG(fileInfo.st_mode)) {
        io->seekable = true;
        io->fileSize = fileInfo.st_size;
    } else {
        // Pipes and streams report st_size == 0 and reject pread(). Treat them
        // as non-seekable with unknown size so reads do not stop at byte zero.
        io->seekable = false;
        io->fileSize = -1;
        io->length = -1;
    }

    auto* avioBuffer = static_cast<uint8_t*>(av_malloc(kIoBufferSize));
    if (avioBuffer == nullptr) {
        close(duplicated);
        delete io;
        return 0;
    }
    AVIOContext* avio = avio_alloc_context(
        avioBuffer, kIoBufferSize, 0, io, &FdRead, nullptr, io->seekable ? &FdSeek : nullptr);
    if (avio == nullptr) {
        av_free(avioBuffer);
        close(duplicated);
        delete io;
        return 0;
    }
    AVFormatContext* format = avformat_alloc_context();
    if (format == nullptr) {
        FreeCustomAvio(&avio);
        close(duplicated);
        delete io;
        return 0;
    }
    format->pb = avio;
    format->flags |= AVFMT_FLAG_CUSTOM_IO;
    const int opened = avformat_open_input(&format, nullptr, nullptr, nullptr);
    if (opened < 0) {
        LOGE("avformat_open_input(fd) failed: %s", AvErrorString(opened).c_str());
        if (format != nullptr) {
            format->pb = nullptr;
            avformat_close_input(&format);
        }
        FreeCustomAvio(&avio);
        close(duplicated);
        delete io;
        return 0;
    }
    MediaContext* context = OpenWithFormat(env, format, avio, io, duplicated);
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetFormatInfo(JNIEnv* env, jobject, jlong handle) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr) return nullptr;
    AVFormatContext* format = context->format;
    std::vector<std::string> values;
    values.push_back(format->iformat != nullptr && format->iformat->name != nullptr ? format->iformat->name : "");
    values.push_back(format->iformat != nullptr && format->iformat->long_name != nullptr ? format->iformat->long_name : "");

    int64_t durationMs = 0;
    if (format->duration != AV_NOPTS_VALUE && format->duration > 0) {
        durationMs = av_rescale_q(format->duration, AV_TIME_BASE_Q, AVRational{1, 1000});
    }
    values.push_back(std::to_string(durationMs));
    values.push_back(std::to_string(format->bit_rate > 0 ? format->bit_rate : 0));

    int64_t sizeBytes = 0;
    if (format->pb != nullptr) {
        const int64_t probedSize = avio_size(format->pb);
        if (probedSize > 0) sizeBytes = probedSize;
    }
    if (sizeBytes == 0 && context->fdIo != nullptr) {
        const int64_t fdSize = FdSize(context->fdIo);
        if (fdSize > 0) sizeBytes = fdSize;
    }
    values.push_back(std::to_string(sizeBytes));

    if (format->metadata != nullptr) {
        const AVDictionaryEntry* entry = nullptr;
        while ((entry = av_dict_get(format->metadata, "", entry, AV_DICT_IGNORE_SUFFIX)) != nullptr) {
            if (entry->key != nullptr && entry->value != nullptr) {
                values.emplace_back(entry->key);
                values.emplace_back(entry->value);
            }
        }
    }
    return ToStringArray(env, values);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetStreamCount(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr) return 0;
    return static_cast<jint>(context->format->nb_streams);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetStreamInfo(JNIEnv* env, jobject, jlong handle, jint streamIndex) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr || streamIndex < 0 ||
        static_cast<unsigned>(streamIndex) >= context->format->nb_streams) {
        return nullptr;
    }
    const AVStream* stream = context->format->streams[streamIndex];
    const AVCodecParameters* parameters = stream->codecpar;
    const AVCodecDescriptor* descriptor = avcodec_descriptor_get(parameters->codec_id);

    int type = kStreamOther;
    switch (parameters->codec_type) {
        case AVMEDIA_TYPE_VIDEO: type = kStreamVideo; break;
        case AVMEDIA_TYPE_AUDIO: type = kStreamAudio; break;
        case AVMEDIA_TYPE_SUBTITLE: type = kStreamSubtitle; break;
        default: break;
    }

    // Layout expected by FfmpegMediaSession.parseStream.
    std::vector<std::string> v(19);
    v[0] = std::to_string(type);
    v[1] = std::to_string(streamIndex);
    const char* codecName = avcodec_get_name(parameters->codec_id);
    v[2] = codecName != nullptr ? codecName : "";
    v[3] = descriptor != nullptr && descriptor->long_name != nullptr ? descriptor->long_name : v[2];
    const char* profile = avcodec_profile_name(parameters->codec_id, parameters->profile);
    v[4] = profile != nullptr ? profile : "";
    v[5] = MetadataValue(stream->metadata, "language");
    v[6] = MetadataValue(stream->metadata, "title");
    v[7] = std::to_string(parameters->bit_rate > 0 ? parameters->bit_rate : 0);
    v[8] = std::to_string(stream->disposition);
    v[18] = "0";

    if (type == kStreamVideo) {
        v[9] = std::to_string(parameters->width > 0 ? parameters->width : 0);
        v[10] = std::to_string(parameters->height > 0 ? parameters->height : 0);
        v[11] = std::to_string(RotationFromStream(stream));
        const AVRational rate = av_guess_frame_rate(context->format, const_cast<AVStream*>(stream), nullptr);
        const double frameRate = rate.den > 0 ? static_cast<double>(rate.num) / rate.den : 0.0;
        char rateBuffer[64];
        snprintf(rateBuffer, sizeof(rateBuffer), "%.6f", frameRate);
        // Some locales print a decimal comma, but Media3 parses a dot.
        for (char* p = rateBuffer; *p != '\0'; ++p) {
            if (*p == ',') *p = '.';
        }
        v[12] = rateBuffer;
        const char* pixelFormat = av_get_pix_fmt_name(static_cast<AVPixelFormat>(parameters->format));
        v[13] = pixelFormat != nullptr ? pixelFormat : "";
    } else if (type == kStreamAudio) {
        v[14] = std::to_string(parameters->sample_rate > 0 ? parameters->sample_rate : 0);
        v[15] = std::to_string(parameters->ch_layout.nb_channels);
        char layout[128] = {};
        if (parameters->ch_layout.nb_channels > 0) {
            av_channel_layout_describe(&parameters->ch_layout, layout, sizeof(layout));
        }
        v[16] = layout;
        const char* sampleFormat = av_get_sample_fmt_name(static_cast<AVSampleFormat>(parameters->format));
        v[17] = sampleFormat != nullptr ? sampleFormat : "";
    } else if (type == kStreamSubtitle) {
        v[18] = IsBitmapSubtitle(parameters) ? "1" : "0";
    }
    return ToStringArray(env, v);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetChapterCount(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr) return 0;
    return static_cast<jint>(context->format->nb_chapters);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetChapterInfo(JNIEnv* env, jobject, jlong handle, jint chapterIndex) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr || chapterIndex < 0 ||
        static_cast<unsigned>(chapterIndex) >= context->format->nb_chapters) {
        return nullptr;
    }
    const AVChapter* chapter = context->format->chapters[chapterIndex];
    const int64_t startMs = chapter->start != AV_NOPTS_VALUE
        ? av_rescale_q(chapter->start, chapter->time_base, AVRational{1, 1000})
        : 0;
    const int64_t endMs = chapter->end != AV_NOPTS_VALUE
        ? av_rescale_q(chapter->end, chapter->time_base, AVRational{1, 1000})
        : 0;
    std::vector<std::string> v = {
        std::to_string(chapter->id),
        std::to_string(startMs),
        std::to_string(endMs),
        MetadataValue(chapter->metadata, "title"),
    };
    return ToStringArray(env, v);
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaGetThumbnail(
    JNIEnv* env,
    jobject,
    jlong handle,
    jlong timeMs,
    jint maxWidth,
    jint maxHeight) {
    auto* context = reinterpret_cast<MediaContext*>(handle);
    if (context == nullptr || context->format == nullptr || maxWidth <= 0 || maxHeight <= 0) return nullptr;
    AVFormatContext* format = context->format;
    const int streamIndex = FindPrimaryVideoStream(format);
    if (streamIndex < 0) return nullptr;
    AVStream* stream = format->streams[streamIndex];
    if (!EnsureVideoCodec(context, stream, streamIndex)) return nullptr;

    int64_t requestedMs = timeMs;
    int64_t durationMs = 0;
    if (format->duration != AV_NOPTS_VALUE && format->duration > 0) {
        durationMs = av_rescale_q(format->duration, AV_TIME_BASE_Q, AVRational{1, 1000});
    }
    if (requestedMs < 0) requestedMs = durationMs > 0 ? durationMs / 3 : 0;
    if (requestedMs > kMaxThumbnailTimeMs) requestedMs = kMaxThumbnailTimeMs;
    if (durationMs > 0 && requestedMs >= durationMs) requestedMs = std::max<int64_t>(0, durationMs - 1);

    if (!DecodeThumbnailFrame(context, stream, streamIndex, requestedMs)) {
        LOGE("No video frame could be decoded for thumbnail at %lld ms.", static_cast<long long>(requestedMs));
        return nullptr;
    }
    const int rotation = RotationFromStream(stream);
    return ThumbnailBitmap(env, context, context->selected, maxWidth, maxHeight, rotation);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeMediaRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<MediaContext*>(handle);
}
