#include "common.h"
#include "egl_surface_renderer.h"
#include "video_math.h"

#include <android/bitmap.h>
#include <android/native_window_jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_set>
#include <utility>
#include <new>
#include <vector>

namespace {

using namespace nextffmpeg;

constexpr int kAudioErrorInvalidData = -1;
constexpr int kAudioErrorOther = -2;
constexpr int kOutputTooSmallBase = 100;

constexpr int kVideoSuccess = 0;
constexpr int kVideoErrorInvalidData = -1;
constexpr int kVideoErrorOther = -2;
constexpr int kVideoTryAgain = -3;
constexpr int kVideoEndOfStream = -4;
constexpr int kVideoFrameSkipped = -5;
constexpr int64_t kTimeUnset = INT64_MIN + 1;  // Media3 C.TIME_UNSET

constexpr int kOutputModeYuv = 0;        // C.VIDEO_OUTPUT_MODE_YUV
constexpr int kOutputModeSurface = 1;    // C.VIDEO_OUTPUT_MODE_SURFACE_YUV

constexpr int kMaxDimension = nextffmpeg::kMaxVideoDimension;
constexpr size_t kMaxPendingFrames = 16;

// ---------------------------------------------------------------------------
// Library information
// ---------------------------------------------------------------------------

static const AVCodec* FindDecoderByName(JNIEnv* env, jstring name) {
    const std::string codecName = JStringToString(env, name);
    if (codecName.empty()) return nullptr;
    return avcodec_find_decoder_by_name(codecName.c_str());
}

// ---------------------------------------------------------------------------
// Audio decoding
// ---------------------------------------------------------------------------

struct PcmBlock {
    std::vector<uint8_t> data;
    size_t offset = 0;
    int sampleRate = 0;
    int channels = 0;
};

struct AudioContext {
    AVCodecContext* codec = nullptr;
    SwrContext* swr = nullptr;
    AVSampleFormat outputFormat = AV_SAMPLE_FMT_S16;
    // Input and output shape that the current swr was built for. A change in
    // any of them rebuilds the resampler instead of writing wrong PCM.
    int swrChannels = 0;
    int swrInputFormat = AV_SAMPLE_FMT_NONE;
    int swrInputRate = 0;
    int swrInputChannels = 0;
    int swrOutputRate = 0;
    int swrOutputChannels = 0;
    // Shape of the PCM in the most recent non-empty DeliverAudioBlocks call.
    // A mid-stream format change can leave blocks of the old and new shape
    // queued together, so the getters report what was actually delivered.
    int lastDeliveredRate = 0;
    int lastDeliveredChannels = 0;
    std::string codecName;
    std::deque<PcmBlock> blocks;
    bool drainingSent = false;
    bool eof = false;

    ~AudioContext() {
        if (swr != nullptr) swr_free(&swr);
        avcodec_free_context(&codec);
    }
};

bool ConvertAudioFrame(AudioContext* context, const AVFrame* frame) {
    const int inputRate = frame->sample_rate > 0 ? frame->sample_rate : context->codec->sample_rate;
    const int outputRate = context->codec->sample_rate > 0 ? context->codec->sample_rate : inputRate;
    const int inputChannels = frame->ch_layout.nb_channels > 0
        ? frame->ch_layout.nb_channels
        : context->codec->ch_layout.nb_channels;
    const int desiredOutputChannels = context->codec->ch_layout.nb_channels > 0
        ? context->codec->ch_layout.nb_channels
        : 2;
    const bool rebuild = context->swr == nullptr ||
        context->swrInputFormat != frame->format ||
        context->swrInputRate != inputRate ||
        context->swrInputChannels != inputChannels ||
        context->swrOutputRate != outputRate ||
        context->swrOutputChannels != desiredOutputChannels;
    if (rebuild) {
        if (context->swr != nullptr) swr_free(&context->swr);
        AVChannelLayout outputLayout{};
        if (context->codec->ch_layout.nb_channels > 0) {
            av_channel_layout_copy(&outputLayout, &context->codec->ch_layout);
        } else {
            av_channel_layout_default(&outputLayout, 2);
        }
        AVChannelLayout inputLayout{};
        if (frame->ch_layout.nb_channels > 0) {
            av_channel_layout_copy(&inputLayout, &frame->ch_layout);
        } else if (context->codec->ch_layout.nb_channels > 0) {
            av_channel_layout_copy(&inputLayout, &context->codec->ch_layout);
        } else {
            av_channel_layout_copy(&inputLayout, &outputLayout);
        }
        const int channels = outputLayout.nb_channels;
        int result = swr_alloc_set_opts2(
            &context->swr,
            &outputLayout,
            context->outputFormat,
            outputRate,
            &inputLayout,
            static_cast<AVSampleFormat>(frame->format),
            inputRate,
            0,
            nullptr);
        av_channel_layout_uninit(&outputLayout);
        av_channel_layout_uninit(&inputLayout);
        if (result < 0 || context->swr == nullptr || swr_init(context->swr) < 0) {
            LOGE("Unable to initialize audio resampler: %s", AvErrorString(result).c_str());
            if (context->swr != nullptr) swr_free(&context->swr);
            context->swrChannels = 0;
            return false;
        }
        context->swrChannels = channels > 0 ? channels : 1;
        context->swrInputFormat = frame->format;
        context->swrInputRate = inputRate;
        context->swrInputChannels = inputChannels;
        context->swrOutputRate = outputRate;
        context->swrOutputChannels = desiredOutputChannels;
    }

    // Use the channel count the resampler was configured with, so the block
    // size always matches what swr_convert writes.
    const int channels = context->swrChannels > 0 ? context->swrChannels : 1;
    const int bytesPerSample = av_get_bytes_per_sample(context->outputFormat) * channels;
    if (bytesPerSample <= 0) return false;

    const int maxOutSamples = swr_get_out_samples(context->swr, frame->nb_samples);
    if (maxOutSamples <= 0) return true;

    std::vector<uint8_t> block(static_cast<size_t>(maxOutSamples) * bytesPerSample);
    uint8_t* outputPlanes[1] = {block.data()};
    const int converted = swr_convert(
        context->swr,
        outputPlanes,
        maxOutSamples,
        const_cast<const uint8_t**>(frame->extended_data),
        frame->nb_samples);
    if (converted < 0) {
        LOGE("Audio resampling failed: %s", AvErrorString(converted).c_str());
        return false;
    }
    if (converted > 0) {
        block.resize(static_cast<size_t>(converted) * bytesPerSample);
        context->blocks.push_back(PcmBlock{std::move(block), 0, outputRate, channels});
    }
    return true;
}

int ReceiveAllAudioFrames(AudioContext* context) {
    AVFrame* frame = av_frame_alloc();
    if (frame == nullptr) return kAudioErrorOther;
    int result = 0;
    while (true) {
        const int received = avcodec_receive_frame(context->codec, frame);
        if (received == 0) {
            const bool converted = ConvertAudioFrame(context, frame);
            av_frame_unref(frame);
            if (!converted) {
                result = kAudioErrorOther;
                break;
            }
            continue;
        }
        if (received == AVERROR(EAGAIN)) break;
        if (received == AVERROR_EOF) {
            context->eof = true;
            break;
        }
        LOGE("avcodec_receive_frame failed: %s", AvErrorString(received).c_str());
        result = kAudioErrorOther;
        break;
    }
    av_frame_free(&frame);
    return result;
}

// Sends one compressed packet. If FFmpeg asks for output first (EAGAIN),
// receive frames until it accepts the packet.
int SendAudioPacket(AudioContext* context, const uint8_t* data, int size) {
    AVPacket* packet = av_packet_alloc();
    if (packet == nullptr) return kAudioErrorOther;
    if (av_new_packet(packet, size) < 0) {
        av_packet_free(&packet);
        return kAudioErrorOther;
    }
    memcpy(packet->data, data, static_cast<size_t>(size));

    int outcome = 0;
    while (true) {
        const int sent = avcodec_send_packet(context->codec, packet);
        if (sent == 0) break;
        if (sent == AVERROR(EAGAIN)) {
            AVFrame* frame = av_frame_alloc();
            if (frame == nullptr) {
                outcome = kAudioErrorOther;
                break;
            }
            const int received = avcodec_receive_frame(context->codec, frame);
            if (received == 0) {
                const bool converted = ConvertAudioFrame(context, frame);
                av_frame_unref(frame);
                av_frame_free(&frame);
                if (!converted) {
                    outcome = kAudioErrorOther;
                    break;
                }
                continue;
            }
            av_frame_free(&frame);
            LOGE("Audio decoder requested output before accepting input: %s", AvErrorString(received).c_str());
            outcome = kAudioErrorOther;
            break;
        }
        LOGE("avcodec_send_packet failed: %s", AvErrorString(sent).c_str());
        outcome = (sent == AVERROR_INVALIDDATA || sent == AVERROR(EINVAL))
            ? kAudioErrorInvalidData
            : kAudioErrorOther;
        break;
    }
    av_packet_free(&packet);
    return outcome;
}

int DrainAudioDecoder(AudioContext* context) {
    while (true) {
        const int sent = avcodec_send_packet(context->codec, nullptr);
        if (sent == 0 || sent == AVERROR_EOF) {
            context->drainingSent = true;
            return ReceiveAllAudioFrames(context);
        }
        if (sent == AVERROR(EAGAIN)) {
            AVFrame* frame = av_frame_alloc();
            if (frame == nullptr) return kAudioErrorOther;
            const int received = avcodec_receive_frame(context->codec, frame);
            if (received == 0) {
                const bool converted = ConvertAudioFrame(context, frame);
                av_frame_unref(frame);
                av_frame_free(&frame);
                if (!converted) return kAudioErrorOther;
                continue;
            }
            av_frame_free(&frame);
            LOGE("Audio drain requested output before starting: %s", AvErrorString(received).c_str());
            return kAudioErrorOther;
        }
        LOGE("avcodec_send_packet(NULL) failed: %s", AvErrorString(sent).c_str());
        return kAudioErrorOther;
    }
}

// Copies all pending PCM into out. If it does not fit, nothing is copied and
// the return value is -(required + 100) so the Java buffer can grow and retry.
int DeliverAudioBlocks(AudioContext* context, uint8_t* out, int capacity) {
    if (context->blocks.empty()) return 0;
    // Never mix two sample rates or channel layouts in one output buffer.
    // Stop at the first block with a different shape; the next call delivers it.
    const int rate = context->blocks.front().sampleRate;
    const int channels = context->blocks.front().channels;
    size_t total = 0;
    size_t count = 0;
    for (const PcmBlock& block : context->blocks) {
        if (block.sampleRate != rate || block.channels != channels) break;
        total += block.data.size() - block.offset;
        count++;
    }
    if (total == 0) {
        context->blocks.clear();
        return 0;
    }
    if (out == nullptr || total > static_cast<size_t>(capacity)) {
        const int required = static_cast<int>(std::min<size_t>(total, 0x3FFFFFFF));
        return -(required + kOutputTooSmallBase);
    }
    size_t written = 0;
    for (size_t i = 0; i < count; ++i) {
        const PcmBlock& block = context->blocks.front();
        const size_t remaining = block.data.size() - block.offset;
        memcpy(out + written, block.data.data() + block.offset, remaining);
        written += remaining;
        context->blocks.pop_front();
    }
    context->lastDeliveredRate = rate;
    context->lastDeliveredChannels = channels;
    return static_cast<int>(written);
}

// ---------------------------------------------------------------------------
// Video decoding
// ---------------------------------------------------------------------------

struct FrameHolder {
    AVFrame* frame = nullptr;
    int rotation = 0;
    long long decodeNs = 0;
};

struct PendingFrame {
    AVFrame* frame = nullptr;
    int64_t pts = kTimeUnset;
    long long decodeNs = 0;
};

// Frame time, or kTimeUnset when the frame carries no timestamp. Never
// pretend a missing timestamp is zero.
int64_t FramePts(const AVFrame* frame) {
    if (frame->best_effort_timestamp != AV_NOPTS_VALUE) return frame->best_effort_timestamp;
    if (frame->pts != AV_NOPTS_VALUE) return frame->pts;
    return kTimeUnset;
}

struct VideoContext {
    AVCodecContext* codec = nullptr;
    std::mutex stateMutex;   // guards codec, pending frames and holders
    std::mutex renderMutex;  // guards surface and render scaling state
    std::deque<PendingFrame> pendingFrames;
    std::vector<FrameHolder*> holders;

    ANativeWindow* window = nullptr;
    jobject surface = nullptr;
    int windowWidth = 0;
    int windowHeight = 0;
    // Draws frames through an EGL window surface, which can be disconnected
    // so MediaCodec can take over the same Surface. glFailed means the device
    // or thread could not use it and frames go through ANativeWindow_lock.
    EglSurfaceRenderer glRenderer;
    bool glFailed = false;

    std::vector<uint8_t> rgbaScratch;

    SwsContext* yuvSws = nullptr;
    int yuvWidth = 0;
    int yuvHeight = 0;
    int yuvFormat = AV_PIX_FMT_NONE;
    int yuvColorspace = -1;
    int yuvRange = -1;
    // Color-managed converters are separate for render and YUV paths because
    // decoding and rendering run on different threads.
    SwsContext* hdrRenderSws = nullptr;
    SwsContext* hdrYuvSws = nullptr;
    bool hdr10 = false;

    // Cached non-HDR RGBA converter for the surface path. Creating a swscale
    // context for every frame costs more than the conversion itself.
    SwsContext* rgbaSws = nullptr;
    int rgbaWidth = 0;
    int rgbaHeight = 0;
    int rgbaFormat = AV_PIX_FMT_NONE;
    int rgbaColorspace = -1;
    int rgbaRange = -1;

    // Counts frames dropped before conversion since the last timing log.
    std::atomic<long long> timingSkipped{0};

    ~VideoContext() {
        for (FrameHolder* holder : holders) {
            if (holder != nullptr) {
                av_frame_free(&holder->frame);
                delete holder;
            }
        }
        holders.clear();
        for (auto& entry : pendingFrames) av_frame_free(&entry.frame);
        pendingFrames.clear();
        if (window != nullptr) {
            ANativeWindow_release(window);
            window = nullptr;
        }
        if (yuvSws != nullptr) sws_freeContext(yuvSws);
        if (hdrRenderSws != nullptr) sws_freeContext(hdrRenderSws);
        if (hdrYuvSws != nullptr) sws_freeContext(hdrYuvSws);
        if (rgbaSws != nullptr) sws_freeContext(rgbaSws);
        avcodec_free_context(&codec);
    }
};

void ReleaseVideoSurface(JNIEnv* env, VideoContext* context) {
    // eglDestroySurface disconnects the EGL producer. ANativeWindow_release
    // alone would leave the producer connected, because the application still
    // owns the Surface and MediaCodec could not connect to it.
    context->glRenderer.Release();
    if (context->window != nullptr) {
        ANativeWindow_release(context->window);
        context->window = nullptr;
    }
    if (context->surface != nullptr) {
        if (env != nullptr) env->DeleteGlobalRef(context->surface);
        context->surface = nullptr;
    }
    context->windowWidth = 0;
    context->windowHeight = 0;
}

int ColorspaceToMedia3(AVColorSpace colorspace) {
    switch (colorspace) {
        case AVCOL_SPC_BT709:
            return 2;
        case AVCOL_SPC_BT470BG:
        case AVCOL_SPC_SMPTE170M:
            return 1;
        case AVCOL_SPC_BT2020_NCL:
        case AVCOL_SPC_BT2020_CL:
            return 3;
        default:
            return 0;
    }
}

using SteadyClock = std::chrono::steady_clock;

long long ElapsedNs(SteadyClock::time_point start) {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(SteadyClock::now() - start).count();
}
// Logs decode time (avcodec_receive_frame) and convert time (swscale, rotation,
// copy and surface post) for one frame. skipped is the number of frames dropped
// before conversion since the previous log line.
void LogFrameTiming(VideoContext* context, int64_t ptsUs, long long decodeNs, long long convertNs) {
    const long long skipped = context->timingSkipped.exchange(0, std::memory_order_relaxed);
    LOGI("video timing pts_us=%lld decode_ms=%.2f convert_ms=%.2f skipped=%lld",
         static_cast<long long>(ptsUs),
         static_cast<double>(decodeNs) / 1e6,
         static_cast<double>(convertNs) / 1e6,
         skipped);
}

// Returns the cached non-HDR RGBA converter for this frame geometry. Only HDR
// frames use the slower color-managed graph.
int SwsColorspaceFor(const AVFrame* frame) {
    if (frame->colorspace == AVCOL_SPC_BT709) return SWS_CS_ITU709;
    if (frame->colorspace == AVCOL_SPC_BT2020_NCL || frame->colorspace == AVCOL_SPC_BT2020_CL) return SWS_CS_BT2020;
    if (frame->colorspace == AVCOL_SPC_UNSPECIFIED && frame->height >= 720) return SWS_CS_ITU709;
    return SWS_CS_ITU601;
}

int SwsRangeFor(const AVFrame* frame) {
    return frame->color_range == AVCOL_RANGE_JPEG ? 1 : 0;
}

SwsContext* GetRgbaConverter(VideoContext* context, const AVFrame* frame) {
    const int colorspace = SwsColorspaceFor(frame);
    const int sourceRange = SwsRangeFor(frame);
    if (context->rgbaSws != nullptr && context->rgbaWidth == frame->width &&
        context->rgbaHeight == frame->height && context->rgbaFormat == frame->format &&
        context->rgbaColorspace == colorspace && context->rgbaRange == sourceRange) {
        return context->rgbaSws;
    }
    if (context->rgbaSws != nullptr) {
        sws_freeContext(context->rgbaSws);
        context->rgbaSws = nullptr;
    }
    SwsContext* sws = sws_getContext(
        frame->width,
        frame->height,
        static_cast<AVPixelFormat>(frame->format),
        frame->width,
        frame->height,
        AV_PIX_FMT_RGBA,
        SWS_FAST_BILINEAR,
        nullptr,
        nullptr,
        nullptr);
    if (sws == nullptr) return nullptr;
    const int* coefficients = sws_getCoefficients(colorspace);
    sws_setColorspaceDetails(sws, coefficients, sourceRange, coefficients, 1, 0, 1 << 16, 1 << 16);
    context->rgbaSws = sws;
    context->rgbaWidth = frame->width;
    context->rgbaHeight = frame->height;
    context->rgbaFormat = frame->format;
    context->rgbaColorspace = colorspace;
    context->rgbaRange = sourceRange;
    return sws;
}

// Renders an AVFrame to an RGBA Surface with optional clockwise rotation. The
// caller must hold context->renderMutex.
int RenderFrameToSurface(JNIEnv* env, VideoContext* context, jobject newSurface, FrameHolder* holder) {
    if (newSurface == nullptr || holder == nullptr || holder->frame == nullptr) return kVideoErrorOther;
    AVFrame* frame = holder->frame;
    const int rotation = NormalizeRotation(holder->rotation);
    const bool quarterTurn = rotation == 90 || rotation == 270;
    const int displayWidth = quarterTurn ? frame->height : frame->width;
    const int displayHeight = quarterTurn ? frame->width : frame->height;
    if (displayWidth <= 0 || displayHeight <= 0 || displayWidth > kMaxDimension || displayHeight > kMaxDimension) {
        return kVideoErrorOther;
    }

    if (context->surface == nullptr || !env->IsSameObject(context->surface, newSurface)) {
        ReleaseVideoSurface(env, context);
        // A failure belongs to the window it happened on; try OpenGL ES again
        // for the new Surface.
        context->glFailed = false;
        context->window = ANativeWindow_fromSurface(env, newSurface);
        if (context->window == nullptr) {
            LOGE("ANativeWindow_fromSurface failed.");
            return kVideoErrorOther;
        }
        context->surface = env->NewGlobalRef(newSurface);
        if (context->surface == nullptr) {
            ANativeWindow_release(context->window);
            context->window = nullptr;
            return kVideoErrorOther;
        }
    }

    const auto convertStart = SteadyClock::now();
    // Convert at the coded frame size. Rotation happens afterwards, so the
    // converter always writes frameWidth x frameHeight pixels with a stride of
    // frameWidth * 4, even for 90 and 270 degree rotation.
    const int frameWidth = frame->width;
    const int frameHeight = frame->height;
    if (!IsValidVideoDimension(frameWidth, frameHeight)) return kVideoErrorOther;
    const size_t rgbaBytes = static_cast<size_t>(frameWidth) * static_cast<size_t>(frameHeight) * 4u;
    try {
        context->rgbaScratch.resize(rgbaBytes);
    } catch (const std::bad_alloc&) {
        LOGE("Unable to allocate the RGBA conversion buffer.");
        return kVideoErrorOther;
    }
    uint8_t* destination[4] = {context->rgbaScratch.data(), nullptr, nullptr, nullptr};
    int destinationStride[4] = {frameWidth * 4, 0, 0, 0};
    int convertedRows = 0;
    if (IsHdrTransfer(frame)) {
        convertedRows = ConvertFrameWithColorManagement(
            &context->hdrRenderSws,
            frame,
            frameWidth,
            frameHeight,
            AV_PIX_FMT_RGBA,
            destination,
            destinationStride,
            AVCOL_SPC_RGB,
            AVCOL_RANGE_JPEG,
            AVCOL_TRC_IEC61966_2_1)
            ? frameHeight
            : 0;
    } else {
        SwsContext* sws = GetRgbaConverter(context, frame);
        if (sws == nullptr) {
            return kVideoErrorOther;
        }
        convertedRows = sws_scale(sws, frame->data, frame->linesize, 0, frameHeight, destination, destinationStride);
    }
    if (convertedRows <= 0) {
        return kVideoErrorOther;
    }
    const int64_t framePtsUs = holder->frame->best_effort_timestamp != AV_NOPTS_VALUE
        ? holder->frame->best_effort_timestamp
        : (holder->frame->pts != AV_NOPTS_VALUE ? holder->frame->pts : 0);

    // Preferred path: upload the converted image to a texture and let OpenGL ES
    // rotate and scale it. It keeps the CPU copy and the per-pixel rotation
    // loop out of the frame path, and the EGL producer can be disconnected
    // again when the decoder changes.
    if (!context->glFailed) {
        // rgbaScratch is tightly packed: one row is frameWidth RGBA pixels.
        if (context->glRenderer.Render(
                context->window, context->rgbaScratch.data(), frameWidth, frameHeight, rotation)) {
            LogFrameTiming(context, framePtsUs, holder->decodeNs, ElapsedNs(convertStart));
            return kVideoSuccess;
        }
        context->glFailed = true;
        LOGW("OpenGL ES surface rendering is unavailable on this device; drawing video frames with the CPU path."
             " MediaCodec cannot share this Surface until it is recreated.");
    }

    // CPU fallback: copy into the locked window buffer, rotating while copying.
    if (context->windowWidth != displayWidth || context->windowHeight != displayHeight) {
        if (ANativeWindow_setBuffersGeometry(context->window, displayWidth, displayHeight, WINDOW_FORMAT_RGBA_8888) != 0) {
            LOGE("ANativeWindow_setBuffersGeometry failed.");
            return kVideoErrorOther;
        }
        context->windowWidth = displayWidth;
        context->windowHeight = displayHeight;
    }
    ANativeWindow_Buffer windowBuffer{};
    if (ANativeWindow_lock(context->window, &windowBuffer, nullptr) != 0 || windowBuffer.bits == nullptr) {
        LOGE("ANativeWindow_lock failed.");
        return kVideoErrorOther;
    }

    if (windowBuffer.format != WINDOW_FORMAT_RGBA_8888) {
        ANativeWindow_unlockAndPost(context->window);
        LOGE("Unsupported Surface buffer format: %d", windowBuffer.format);
        return kVideoErrorOther;
    }
    int copyWidth = std::min(displayWidth, windowBuffer.width);
    copyWidth = std::min(copyWidth, windowBuffer.stride);
    const int copyHeight = std::min(displayHeight, windowBuffer.height);
    if (copyWidth <= 0 || copyHeight <= 0) {
        ANativeWindow_unlockAndPost(context->window);
        LOGE("Surface buffer is smaller than the video frame.");
        return kVideoErrorOther;
    }
    const uint8_t* source = context->rgbaScratch.data();
    auto* windowPixels = static_cast<uint8_t*>(windowBuffer.bits);
    if (rotation == 0) {
        for (int y = 0; y < copyHeight; ++y) {
            memcpy(
                windowPixels + static_cast<size_t>(y) * windowBuffer.stride * 4,
                source + static_cast<size_t>(y) * frameWidth * 4,
                static_cast<size_t>(copyWidth) * 4);
        }
    } else {
        const uint32_t* src = reinterpret_cast<const uint32_t*>(source);
        for (int y = 0; y < copyHeight; ++y) {
            auto* row = reinterpret_cast<uint32_t*>(windowPixels + static_cast<size_t>(y) * windowBuffer.stride * 4);
            for (int x = 0; x < copyWidth; ++x) {
                int sx;
                int sy;
                RotatedSourcePixel(rotation, frameWidth, frameHeight, x, y, &sx, &sy);
                row[x] = src[static_cast<size_t>(sy) * static_cast<size_t>(frameWidth) + static_cast<size_t>(sx)];
            }
        }
    }

    const int unlockResult = ANativeWindow_unlockAndPost(context->window);
    if (unlockResult != 0) {
        LOGE("ANativeWindow_unlockAndPost failed: %d", unlockResult);
        return kVideoErrorOther;
    }
    LogFrameTiming(context, framePtsUs, holder->decodeNs, ElapsedNs(convertStart));
    return kVideoSuccess;
}

// Cached JNI IDs for VideoDecoderOutputBuffer. Looking them up for every
// frame is expensive and creates local references in the hot path.
struct VideoOutputBufferJni {
    jclass clazz = nullptr;
    jmethodID init = nullptr;
    jmethodID initForPrivateFrame = nullptr;
    jmethodID initForYuvFrame = nullptr;
    jfieldID decoderPrivate = nullptr;
    jfieldID data = nullptr;
};

VideoOutputBufferJni& GetVideoOutputBufferJni(JNIEnv* env) {
    static VideoOutputBufferJni cached;
    static std::mutex mutex;
    std::lock_guard<std::mutex> lock(mutex);
    if (cached.clazz != nullptr) return cached;
    jclass local = env->FindClass("androidx/media3/decoder/VideoDecoderOutputBuffer");
    if (local == nullptr) {
        env->ExceptionClear();
        return cached;
    }
    VideoOutputBufferJni next;
    next.clazz = static_cast<jclass>(env->NewGlobalRef(local));
    next.init = env->GetMethodID(local, "init", "(JILjava/nio/ByteBuffer;)V");
    next.initForPrivateFrame = env->GetMethodID(local, "initForPrivateFrame", "(II)V");
    next.initForYuvFrame = env->GetMethodID(local, "initForYuvFrame", "(IIIII)Z");
    next.decoderPrivate = env->GetFieldID(local, "decoderPrivate", "J");
    next.data = env->GetFieldID(local, "data", "Ljava/nio/ByteBuffer;");
    env->DeleteLocalRef(local);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (next.clazz != nullptr) env->DeleteGlobalRef(next.clazz);
        return cached;
    }
    if (next.clazz == nullptr || next.init == nullptr || next.initForPrivateFrame == nullptr ||
        next.initForYuvFrame == nullptr || next.decoderPrivate == nullptr || next.data == nullptr) {
        if (next.clazz != nullptr) env->DeleteGlobalRef(next.clazz);
        return cached;
    }
    // Store only after every lookup succeeded, so a transient failure does
    // not poison the cache for the rest of the process.
    cached = next;
    return cached;
}

}  // namespace

// ===========================================================================
// Library JNI
// ===========================================================================

extern "C" JNIEXPORT jstring JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeGetVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF(av_version_info());
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeGetInputBufferPaddingSize(JNIEnv*, jobject) {
    return static_cast<jint>(AV_INPUT_BUFFER_PADDING_SIZE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeHasDecoder(JNIEnv* env, jobject, jstring codecName) {
    return FindDecoderByName(env, codecName) != nullptr ? JNI_TRUE : JNI_FALSE;
}

// Lists the decoders this build contains, so the app can check what the
// loaded pack supports. Names are sorted so callers see a stable order.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeListDecoders(JNIEnv* env, jobject) {
    std::vector<std::string> names;
    void* opaque = nullptr;
    while (const AVCodec* codec = av_codec_iterate(&opaque)) {
        if (codec->name != nullptr && av_codec_is_decoder(codec)) {
            names.emplace_back(codec->name);
        }
    }
    std::sort(names.begin(), names.end());
    names.erase(std::unique(names.begin(), names.end()), names.end());

    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(names.size()), stringClass, nullptr);
    if (result == nullptr) return nullptr;
    for (size_t i = 0; i < names.size(); ++i) {
        jstring name = env->NewStringUTF(names[i].c_str());
        if (name == nullptr) return nullptr;
        env->SetObjectArrayElement(result, static_cast<jsize>(i), name);
        env->DeleteLocalRef(name);
    }
    return result;
}

// ===========================================================================
// Audio JNI
// ===========================================================================

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioCreate(
    JNIEnv* env,
    jobject,
    jstring codecName,
    jbyteArray extraData,
    jboolean outputFloat,
    jint sampleRate,
    jint channelCount) {
    const std::string name = JStringToString(env, codecName);
    const AVCodec* decoder = avcodec_find_decoder_by_name(name.c_str());
    if (decoder == nullptr) {
        LOGE("FFmpeg audio decoder not found: %s", name.c_str());
        return 0;
    }
    auto context = std::make_unique<AudioContext>();
    context->codecName = name;
    context->codec = avcodec_alloc_context3(decoder);
    if (context->codec == nullptr) return 0;

    const std::vector<uint8_t> extra = CopyExtradata(env, extraData);
    int extraSize = 0;
    uint8_t* extradata = AllocateExtradata(extra, &extraSize);
    if (!extra.empty() && extradata == nullptr) return 0;
    context->codec->extradata = extradata;
    context->codec->extradata_size = extraSize;
    if (sampleRate > 0) context->codec->sample_rate = sampleRate;
    if (channelCount > 0) av_channel_layout_default(&context->codec->ch_layout, channelCount);
    context->codec->pkt_timebase = AVRational{1, AV_TIME_BASE};
    context->codec->err_recognition = AV_EF_IGNORE_ERR;
    context->outputFormat = outputFloat ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16;

    const int opened = avcodec_open2(context->codec, decoder, nullptr);
    if (opened < 0) {
        LOGE("avcodec_open2(%s) failed: %s", name.c_str(), AvErrorString(opened).c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(context.release());
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioDecode(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobject input,
    jint inputPosition,
    jint inputSize,
    jobject output,
    jint outputCapacity) {
    // inputSize == -1 drains the decoder. -2 retries pending output only.
    auto* context = reinterpret_cast<AudioContext*>(handle);
    if (context == nullptr || context->codec == nullptr || output == nullptr || outputCapacity < 0) {
        return kAudioErrorOther;
    }
    auto* out = static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
    if (out == nullptr || static_cast<jlong>(outputCapacity) > env->GetDirectBufferCapacity(output)) {
        return kAudioErrorOther;
    }

    if (inputSize > 0) {
        if (input == nullptr || inputPosition < 0) return kAudioErrorInvalidData;
        auto* in = static_cast<const uint8_t*>(env->GetDirectBufferAddress(input));
        const jlong inputCapacity = env->GetDirectBufferCapacity(input);
        if (in == nullptr || inputPosition > inputCapacity || inputSize > inputCapacity - inputPosition) {
            return kAudioErrorInvalidData;
        }
        in += inputPosition;
        const int sendResult = SendAudioPacket(context, in, inputSize);
        if (sendResult != 0) return sendResult;
        const int receiveResult = ReceiveAllAudioFrames(context);
        if (receiveResult != 0) return receiveResult;
    } else if (inputSize == -1 && !context->drainingSent && !context->eof) {
        const int drainResult = DrainAudioDecoder(context);
        if (drainResult != 0) return drainResult;
    }
    // inputSize == -2 means "retry after growing the output buffer".
    return DeliverAudioBlocks(context, out, outputCapacity);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioGetChannelCount(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<AudioContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return 0;
    // Report the layout of the PCM that was just delivered. This follows a
    // mid-stream layout change. Before any delivery, report the layout the
    // resampler writes; the codec layout can be empty for some streams.
    if (context->lastDeliveredChannels > 0) return static_cast<jint>(context->lastDeliveredChannels);
    return static_cast<jint>(context->swrChannels > 0 ? context->swrChannels : context->codec->ch_layout.nb_channels);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioGetSampleRate(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<AudioContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return 0;
    if (context->lastDeliveredRate > 0) return static_cast<jint>(context->lastDeliveredRate);
    return static_cast<jint>(context->swrOutputRate > 0 ? context->swrOutputRate : context->codec->sample_rate);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioReset(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<AudioContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return JNI_FALSE;
    avcodec_flush_buffers(context->codec);
    if (context->swr != nullptr) swr_free(&context->swr);
    context->swrChannels = 0;
    context->swrInputFormat = AV_SAMPLE_FMT_NONE;
    context->swrInputRate = 0;
    context->swrInputChannels = 0;
    context->swrOutputRate = 0;
    context->swrOutputChannels = 0;
    context->lastDeliveredRate = 0;
    context->lastDeliveredChannels = 0;
    context->blocks.clear();
    context->drainingSent = false;
    context->eof = false;
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAudioRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<AudioContext*>(handle);
}

// ===========================================================================
// Video JNI
// ===========================================================================

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoCreate(
    JNIEnv* env,
    jobject,
    jstring codecName,
    jbyteArray extraData,
    jint threads,
    jint width,
    jint height,
    jboolean hdr10) {
    const std::string name = JStringToString(env, codecName);
    const AVCodec* decoder = avcodec_find_decoder_by_name(name.c_str());
    if (decoder == nullptr) {
        LOGE("FFmpeg video decoder not found: %s", name.c_str());
        return 0;
    }
    auto context = std::make_unique<VideoContext>();
    context->hdr10 = hdr10 == JNI_TRUE;
    context->codec = avcodec_alloc_context3(decoder);
    if (context->codec == nullptr) return 0;

    const std::vector<uint8_t> extra = CopyExtradata(env, extraData);
    int extraSize = 0;
    uint8_t* extradata = AllocateExtradata(extra, &extraSize);
    if (!extra.empty() && extradata == nullptr) return 0;
    context->codec->extradata = extradata;
    context->codec->extradata_size = extraSize;
    context->codec->pkt_timebase = AVRational{1, AV_TIME_BASE};
    context->codec->thread_count = std::max(1, static_cast<int>(threads));
    context->codec->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
    context->codec->err_recognition = AV_EF_IGNORE_ERR;
    if (width > kMaxDimension || height > kMaxDimension) {
        LOGE("Video dimensions %dx%d exceed the %d pixel limit per side.", width, height, kMaxDimension);
        return 0;
    }
    context->codec->max_pixels = static_cast<int64_t>(kMaxDimension) * kMaxDimension;
    if (width > 0) context->codec->width = width;
    if (height > 0) context->codec->height = height;

    const int opened = avcodec_open2(context->codec, decoder, nullptr);
    if (opened < 0) {
        LOGE("avcodec_open2(%s) failed: %s", name.c_str(), AvErrorString(opened).c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(context.release());
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoSendPacket(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobject data,
    jint position,
    jint size,
    jlong timeUs,
    jboolean endOfStream) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return kVideoErrorOther;
    std::lock_guard<std::mutex> lock(context->stateMutex);

    const bool flush = endOfStream == JNI_TRUE;
    // Zero-size data is not end of stream. Only the explicit flag flushes.
    if (!flush && (data == nullptr || size <= 0)) return kVideoErrorInvalidData;
    AVPacket* packet = nullptr;
    if (!flush) {
        auto* input = static_cast<const uint8_t*>(env->GetDirectBufferAddress(data));
        const jlong capacity = env->GetDirectBufferCapacity(data);
        if (input == nullptr || position < 0 || position > capacity || size > capacity - position) {
            return kVideoErrorInvalidData;
        }
        input += position;
        packet = av_packet_alloc();
        if (packet == nullptr) return kVideoErrorOther;
        if (av_new_packet(packet, size) < 0) {
            av_packet_free(&packet);
            return kVideoErrorOther;
        }
        memcpy(packet->data, input, size);
        // Media3's C.TIME_UNSET is not a timestamp. FFmpeg must see
        // AV_NOPTS_VALUE so that frames without a clock value stay unmarked
        // instead of inheriting a huge negative one.
        const int64_t packetTime = timeUs == kTimeUnset ? AV_NOPTS_VALUE : timeUs;
        packet->pts = packetTime;
        packet->dts = packetTime;
    }

    int outcome = kVideoSuccess;
    while (true) {
        const int sent = avcodec_send_packet(context->codec, flush ? nullptr : packet);
        if (sent == 0) break;
        if (sent == AVERROR(EAGAIN)) {
            // FFmpeg wants us to consume output before it accepts this packet.
            AVFrame* frame = av_frame_alloc();
            if (frame == nullptr) {
                outcome = kVideoErrorOther;
                break;
            }
            const auto receiveStart = SteadyClock::now();
            const int received = avcodec_receive_frame(context->codec, frame);
            const long long receiveNs = ElapsedNs(receiveStart);
            if (received == 0) {
                if (context->pendingFrames.size() >= kMaxPendingFrames) {
                    av_frame_free(&frame);
                    outcome = kVideoErrorOther;
                    break;
                }
                context->pendingFrames.push_back(PendingFrame{frame, FramePts(frame), receiveNs});
                continue;
            }
            av_frame_free(&frame);
            LOGE("Video decoder requested output before accepting input: %s", AvErrorString(received).c_str());
            outcome = kVideoErrorOther;
            break;
        }
        LOGE("avcodec_send_packet failed: %s", AvErrorString(sent).c_str());
        outcome = (sent == AVERROR_INVALIDDATA || sent == AVERROR(EINVAL))
            ? kVideoErrorInvalidData
            : kVideoErrorOther;
        break;
    }
    if (packet != nullptr) av_packet_free(&packet);
    return outcome;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoReceiveFrame(
    JNIEnv* env,
    jobject,
    jlong handle,
    jint outputMode,
    jobject outputBuffer,
    jint rotationDegrees,
    jlong minPtsUs) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || context->codec == nullptr || outputBuffer == nullptr) return kVideoErrorOther;
    if (outputMode != kOutputModeYuv && outputMode != kOutputModeSurface) return kVideoErrorOther;
    std::lock_guard<std::mutex> lock(context->stateMutex);

    AVFrame* frame = nullptr;
    int64_t pts = kTimeUnset;
    long long decodeNs = 0;
    if (!context->pendingFrames.empty()) {
        PendingFrame pending = context->pendingFrames.front();
        context->pendingFrames.pop_front();
        frame = pending.frame;
        pts = pending.pts;
        decodeNs = pending.decodeNs;
    } else {
        frame = av_frame_alloc();
        if (frame == nullptr) return kVideoErrorOther;
        const auto decodeStart = SteadyClock::now();
        const int received = avcodec_receive_frame(context->codec, frame);
        decodeNs = ElapsedNs(decodeStart);
        if (received == AVERROR(EAGAIN)) {
            av_frame_free(&frame);
            return kVideoTryAgain;
        }
        if (received == AVERROR_EOF) {
            av_frame_free(&frame);
            return kVideoEndOfStream;
        }
        if (received < 0) {
            LOGE("avcodec_receive_frame failed: %s", AvErrorString(received).c_str());
            av_frame_free(&frame);
            return kVideoErrorOther;
        }
        pts = FramePts(frame);
    }

    // A frame before the requested start time is dropped here, before any
    // conversion or buffer copy. This is the seek catch-up path. A frame with
    // no timestamp is never dropped by this check.
    if (minPtsUs != kTimeUnset && pts != kTimeUnset && pts < static_cast<int64_t>(minPtsUs)) {
        av_frame_free(&frame);
        context->timingSkipped.fetch_add(1, std::memory_order_relaxed);
        return kVideoFrameSkipped;
    }

    VideoOutputBufferJni& outputJni = GetVideoOutputBufferJni(env);
    if (outputJni.clazz == nullptr || outputJni.init == nullptr || outputJni.decoderPrivate == nullptr) {
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    env->CallVoidMethod(outputBuffer, outputJni.init, static_cast<jlong>(pts), outputMode, nullptr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        av_frame_free(&frame);
        return kVideoErrorOther;
    }

    if (context->hdr10) ApplyHdr10ColorDefaults(frame);

    const int rotation = NormalizeRotation(rotationDegrees);
    if (outputMode == kOutputModeSurface) {
        const bool quarterTurn = rotation == 90 || rotation == 270;
        const int displayWidth = quarterTurn ? frame->height : frame->width;
        const int displayHeight = quarterTurn ? frame->width : frame->height;
        if (outputJni.initForPrivateFrame == nullptr) {
            av_frame_free(&frame);
            return kVideoErrorOther;
        }
        auto* holder = new (std::nothrow) FrameHolder{frame, rotation, decodeNs};
        if (holder == nullptr) {
            av_frame_free(&frame);
            return kVideoErrorOther;
        }
        context->holders.push_back(holder);
        env->SetLongField(outputBuffer, outputJni.decoderPrivate, reinterpret_cast<jlong>(holder));
        env->CallVoidMethod(outputBuffer, outputJni.initForPrivateFrame, displayWidth, displayHeight);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            // The buffer never reached the renderer, so free the holder now.
            env->SetLongField(outputBuffer, outputJni.decoderPrivate, 0);
            context->holders.erase(std::find(context->holders.begin(), context->holders.end(), holder));
            av_frame_free(&holder->frame);
            delete holder;
            return kVideoErrorOther;
        }
        return kVideoSuccess;
    }

    // YUV mode: Media3 expects planar 8-bit YUV420P. This path intentionally
    // keeps the coded orientation; the Surface path applies rotation. HDR is
    // converted to 8-bit SDR BT.709, matching the output color space reported
    // to Media3.
    const int width = frame->width;
    const int height = frame->height;
    if (!IsValidVideoDimension(width, height)) {
        LOGE("Decoded frame dimensions %dx%d are out of range.", width, height);
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    const Yuv420Layout layout = GetYuv420Layout(width, height);
    const int yStride = layout.yStride;
    const int uvStride = layout.uvStride;
    const bool toneMap = IsHdrTransfer(frame);
    const AVColorSpace outputColorspace = toneMap ? AVCOL_SPC_BT709 : frame->colorspace;
    const auto convertStart = SteadyClock::now();
    if (outputJni.initForYuvFrame == nullptr || outputJni.data == nullptr) {
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    const jboolean initialized = env->CallBooleanMethod(
        outputBuffer, outputJni.initForYuvFrame, width, height, yStride, uvStride, ColorspaceToMedia3(outputColorspace));
    if (env->ExceptionCheck() || !initialized) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    jobject dataObject = env->GetObjectField(outputBuffer, outputJni.data);
    auto* data = dataObject != nullptr ? static_cast<uint8_t*>(env->GetDirectBufferAddress(dataObject)) : nullptr;
    const jlong dataCapacity = dataObject != nullptr ? env->GetDirectBufferCapacity(dataObject) : -1;
    if (dataObject != nullptr) env->DeleteLocalRef(dataObject);

    const size_t yLength = layout.yLength;
    const size_t uvLength = layout.uvLength;
    const size_t requiredBytes = yLength + 2 * uvLength;
    if (data == nullptr || dataCapacity < 0 || static_cast<size_t>(dataCapacity) < requiredBytes) {
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    uint8_t* destinations[4] = {data, data + yLength, data + yLength + uvLength, nullptr};
    int strides[4] = {yStride, uvStride, uvStride, 0};
    if (toneMap) {
        const bool converted = ConvertFrameWithColorManagement(
            &context->hdrYuvSws,
            frame,
            width,
            height,
            AV_PIX_FMT_YUV420P,
            destinations,
            strides,
            AVCOL_SPC_BT709,
            AVCOL_RANGE_MPEG,
            AVCOL_TRC_BT709);
        if (converted) LogFrameTiming(context, pts, decodeNs, ElapsedNs(convertStart));
        av_frame_free(&frame);
        return converted ? kVideoSuccess : kVideoErrorOther;
    }
    const int yuvColorspace = SwsColorspaceFor(frame);
    const int yuvRange = SwsRangeFor(frame);
    if (context->yuvSws == nullptr || context->yuvWidth != width || context->yuvHeight != height ||
        context->yuvFormat != frame->format || context->yuvColorspace != yuvColorspace ||
        context->yuvRange != yuvRange) {
        if (context->yuvSws != nullptr) sws_freeContext(context->yuvSws);
        context->yuvSws = sws_getContext(
            width,
            height,
            static_cast<AVPixelFormat>(frame->format),
            width,
            height,
            AV_PIX_FMT_YUV420P,
            SWS_BILINEAR,
            nullptr,
            nullptr,
            nullptr);
        if (context->yuvSws != nullptr) {
            const int* coefficients = sws_getCoefficients(yuvColorspace);
            // Keep the source matrix and range: the YUV output is reported to
            // Media3 with the same colorspace, so only bit depth and
            // subsampling change here.
            sws_setColorspaceDetails(context->yuvSws, coefficients, yuvRange, coefficients, yuvRange, 0, 1 << 16, 1 << 16);
        }
        context->yuvWidth = width;
        context->yuvHeight = height;
        context->yuvFormat = frame->format;
        context->yuvColorspace = yuvColorspace;
        context->yuvRange = yuvRange;
    }
    if (context->yuvSws == nullptr) {
        av_frame_free(&frame);
        return kVideoErrorOther;
    }
    const int converted = sws_scale(context->yuvSws, frame->data, frame->linesize, 0, height, destinations, strides);
    if (converted > 0) LogFrameTiming(context, pts, decodeNs, ElapsedNs(convertStart));
    av_frame_free(&frame);
    return converted > 0 ? kVideoSuccess : kVideoErrorOther;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoRenderFrame(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobject surface,
    jobject outputBuffer) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || outputBuffer == nullptr || surface == nullptr) return kVideoErrorOther;

    // Lock order is stateMutex then renderMutex, the same as release. The
    // holder is validated under stateMutex so a concurrent release cannot free
    // the frame while it is being rendered.
    std::lock_guard<std::mutex> stateLock(context->stateMutex);
    VideoOutputBufferJni& outputJni = GetVideoOutputBufferJni(env);
    if (outputJni.decoderPrivate == nullptr) return kVideoErrorOther;
    auto* holder = reinterpret_cast<FrameHolder*>(env->GetLongField(outputBuffer, outputJni.decoderPrivate));
    if (holder == nullptr || holder->frame == nullptr) return kVideoErrorOther;
    if (std::find(context->holders.begin(), context->holders.end(), holder) == context->holders.end()) {
        return kVideoErrorOther;
    }
    std::lock_guard<std::mutex> renderLock(context->renderMutex);
    return RenderFrameToSurface(env, context, surface, holder);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoReleaseOutputBuffer(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobject outputBuffer) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || outputBuffer == nullptr) return;
    std::lock_guard<std::mutex> lock(context->stateMutex);
    VideoOutputBufferJni& outputJni = GetVideoOutputBufferJni(env);
    if (outputJni.decoderPrivate == nullptr) return;
    auto* holder = reinterpret_cast<FrameHolder*>(env->GetLongField(outputBuffer, outputJni.decoderPrivate));
    if (holder == nullptr) return;
    env->SetLongField(outputBuffer, outputJni.decoderPrivate, 0);
    auto it = std::find(context->holders.begin(), context->holders.end(), holder);
    if (it != context->holders.end()) {
        context->holders.erase(it);
        av_frame_free(&holder->frame);
        delete holder;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoSetSkip(
    JNIEnv*, jobject, jlong handle, jboolean skipLoopFilter, jboolean skipNonRef) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return;
    std::lock_guard<std::mutex> lock(context->stateMutex);
    context->codec->skip_loop_filter = skipLoopFilter == JNI_TRUE ? AVDISCARD_ALL : AVDISCARD_DEFAULT;
    context->codec->skip_frame = skipNonRef == JNI_TRUE ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoFlush(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr || context->codec == nullptr) return;
    std::lock_guard<std::mutex> lock(context->stateMutex);
    for (auto& entry : context->pendingFrames) av_frame_free(&entry.frame);
    context->pendingFrames.clear();
    context->codec->skip_loop_filter = AVDISCARD_DEFAULT;
    context->codec->skip_frame = AVDISCARD_DEFAULT;
    avcodec_flush_buffers(context->codec);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoReleaseSurface(JNIEnv* env, jobject, jlong handle) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr) return;
    std::lock_guard<std::mutex> lock(context->renderMutex);
    ReleaseVideoSurface(env, context);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeVideoRelease(JNIEnv* env, jobject, jlong handle) {
    auto* context = reinterpret_cast<VideoContext*>(handle);
    if (context == nullptr) return;
    {
        std::lock_guard<std::mutex> stateLock(context->stateMutex);
        std::lock_guard<std::mutex> renderLock(context->renderMutex);
        ReleaseVideoSurface(env, context);
    }
    delete context;
}
