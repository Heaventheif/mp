#include "common/jni_support.h"
#include "common/jni_ffmpeg.h"

#include <memory>
#include <new>
#include <stdexcept>
#include <string>
#include <vector>

extern "C" {
#include <libavutil/error.h>
#include <libavcodec/avcodec.h>
}

#include "video/video_mime.h"
#include "video/frame_scaler.h"
#include "video/video_decoder.h"

#if defined(__ANDROID__)
#include <android/native_window_jni.h>

#include "video/gl_renderer.h"
#endif

namespace {

// Names this library in the messages of exceptions translated from C++ ones.
constexpr const char* kLayer = "FFmpeg video";
// The class whose external functions the table at the end registers (kept by consumer-rules.pro).
constexpr const char* kNativeClass = "io/ffmedia3/video/internal/VideoNative";

// The helpers every JNI shell needs (handles, exceptions, entry-point guards); see jni_support.h.
using ffmedia3::jni::bytesFromJava;
using ffmedia3::jni::checkOutLength;
using ffmedia3::jni::checkedHandle;
using ffmedia3::jni::handleToPointer;
using ffmedia3::jni::listDecoders;
using ffmedia3::jni::packetBytes;
using ffmedia3::jni::pointerToHandle;
using ffmedia3::jni::throwIllegalArgument;
using ffmedia3::jni::throwIllegalState;
using ffmedia3::jni::toJavaString;
using ffmedia3::jni::utf8FromJava;
using ffmedia3::jni::guarded;

// ---------------------------------------------------------------------------------------------
// Video decoder

jlong videoCreate(JNIEnv* env, jobject, jstring decoderName, jbyteArray extradata, jint width, jint height,
                   jint signalledTransfer, jboolean lowLatency) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        std::vector<uint8_t> extradataCopy = bytesFromJava(env, extradata);
        if (env->ExceptionCheck()) return 0LL;
        return pointerToHandle(new ffmedia3::VideoDecoder(utf8FromJava(env, decoderName),
                                                         extradataCopy.empty() ? nullptr : extradataCopy.data(),
                                                         static_cast<int>(extradataCopy.size()), width, height,
                                                         lowLatency == JNI_TRUE, signalledTransfer));
    });
}

jint videoSendPacket(JNIEnv* env, jobject, jlong handle, jobject data, jint size, jlong ptsUs, jboolean eos) {
    return guarded<jint>(env, AVERROR(EINVAL), kLayer, [&] {
        auto* decoder = checkedHandle<ffmedia3::VideoDecoder>(env, handle);
        if (decoder == nullptr) return AVERROR(EINVAL);
        const uint8_t* bytes = nullptr;
        if (!packetBytes(env, data, size, &bytes)) return AVERROR(EINVAL);
        return decoder->sendPacket(bytes, size, ptsUs, eos == JNI_TRUE);
    });
}

jlong videoReceiveFrame(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, static_cast<jlong>(AVERROR(EINVAL)), kLayer, [&] {
        auto* decoder = checkedHandle<ffmedia3::VideoDecoder>(env, handle);
        if (decoder == nullptr) return static_cast<jlong>(AVERROR(EINVAL));
        return decoder->receiveFrame();
    });
}

void videoFrameInfo(JNIEnv* env, jobject, jlong frameHandle, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        if (!checkOutLength(env, out, ffmedia3::VideoDecoder::kFrameInfoSize)) return false;
        int64_t values[ffmedia3::VideoDecoder::kFrameInfoSize];
        if (ffmedia3::VideoDecoder::fillFrameInfo(frameHandle, values)) {
            env->SetLongArrayRegion(out, 0, ffmedia3::VideoDecoder::kFrameInfoSize, values);
        } else {
            throwIllegalState(env, "Frame has already been released");
        }
        return false;
    });
}

void videoFrameRelease(JNIEnv*, jobject, jlong frameHandle) { ffmedia3::VideoDecoder::releaseFrame(frameHandle); }

void videoDiscardBefore(JNIEnv* env, jobject, jlong handle, jlong timeUs) {
    guarded<bool>(env, false, kLayer, [&] {
        auto* decoder = checkedHandle<ffmedia3::VideoDecoder>(env, handle);
        if (decoder != nullptr) decoder->setDiscardBefore(timeUs);
        return false;
    });
}

void videoFlush(JNIEnv* env, jobject, jlong handle) {
    guarded<bool>(env, false, kLayer, [&] {
        auto* decoder = checkedHandle<ffmedia3::VideoDecoder>(env, handle);
        if (decoder != nullptr) decoder->flush();
        return false;
    });
}

void videoRelease(JNIEnv*, jobject, jlong handle) { delete handleToPointer<ffmedia3::VideoDecoder>(handle); }

#if defined(__ANDROID__)
// The renderer of the calling thread. EGL contexts, surfaces and GL objects belong to one
// thread, so there is one per thread and videoGlRelease() destroys it. It must be reached
// through this single function: `thread_local` variables declared in different functions are
// distinct objects, so a second declaration would reset an (always empty) different pointer
// and leak the real renderer.
std::unique_ptr<ffmedia3::GlRenderer>& threadGlRenderer() {
    thread_local std::unique_ptr<ffmedia3::GlRenderer> renderer;
    return renderer;
}
#endif

jboolean videoRenderFrame(JNIEnv* env, jobject, jlong frameHandle, jobject surface, jlong presentationTimeNs,
                          jint rotationDegrees) {
#if defined(__ANDROID__)
    return guarded<jboolean>(env, JNI_FALSE, kLayer, [&]() -> jboolean {
        if (frameHandle == 0 || surface == nullptr) return JNI_FALSE;
        const AVFrame* frame = ffmedia3::VideoDecoder::frameOf(frameHandle);
        if (frame == nullptr) return JNI_FALSE;  // stale handle: nothing to draw
        ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
        if (window == nullptr) return JNI_FALSE;
        std::unique_ptr<ffmedia3::GlRenderer>& renderer = threadGlRenderer();
        bool result = false;
        if (renderer == nullptr) renderer = std::make_unique<ffmedia3::GlRenderer>();
        if (renderer != nullptr) result = renderer->render(frame, window, presentationTimeNs, rotationDegrees);
        ANativeWindow_release(window);
        return result ? JNI_TRUE : JNI_FALSE;
    });
#else
    (void) env;
    (void) frameHandle;
    (void) surface;
    (void) presentationTimeNs;
    (void) rotationDegrees;
    return JNI_FALSE;
#endif
}

void videoGlRelease(JNIEnv*, jobject) {
#if defined(__ANDROID__)
    threadGlRenderer().reset();
#endif
}

jstring videoDecoderName(JNIEnv* env, jobject, jstring mimeType) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        std::string decoder = ffmedia3::preferredVideoDecoder(utf8FromJava(env, mimeType));
        if (decoder.empty()) return nullptr;
        if (avcodec_find_decoder_by_name(decoder.c_str()) == nullptr) return nullptr;
        return toJavaString(env, decoder);
    });
}
jobjectArray availableVideoDecoders(JNIEnv* env, jobject) { return listDecoders(env, AVMEDIA_TYPE_VIDEO); }

// Scales the frame `frameHandle` into a new bitmap (see FrameScaler::scale). The frame stays
// valid: release it with videoFrameRelease. Null when the frame cannot be scaled (a stale
// handle, a pixel format without a scaler, edges that would shrink below 2 pixels).
jobject videoFrameToBitmap(JNIEnv* env, jobject, jlong frameHandle, jint maxWidth, jint maxHeight, jint rotationDegrees) {
#if defined(__ANDROID__)
    return guarded<jobject>(env, nullptr, kLayer, [&]() -> jobject {
        const AVFrame* frame = ffmedia3::VideoDecoder::frameOf(frameHandle);
        if (frame == nullptr) return nullptr;  // stale handle: nothing to scale
        ffmedia3::RgbaImage image;
        ffmedia3::FrameScaler scaler;
        if (!scaler.scale(frame, maxWidth, maxHeight, rotationDegrees, &image)) return nullptr;
        return ffmedia3::jni::bitmapFromImage(env, image);
    });
#else
    (void) env;
    (void) frameHandle;
    (void) maxWidth;
    (void) maxHeight;
    (void) rotationDegrees;
    return nullptr;
#endif
}

jstring ffmpegVersion(JNIEnv* env, jobject) { return ffmedia3::jni::ffmpegVersion(env); }

jstring buildInfo(JNIEnv* env, jobject) { return ffmedia3::jni::buildInfo(env, kLayer); }

}  // namespace

const JNINativeMethod kMethods[] = {
    {"ffmpegVersion", "()Ljava/lang/String;", reinterpret_cast<void*>(ffmpegVersion)},
    {"buildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(buildInfo)},
    {"videoDecoderName", "(Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(videoDecoderName)},
    {"availableVideoDecoders", "()[Ljava/lang/String;", reinterpret_cast<void*>(availableVideoDecoders)},
    {"videoCreate", "(Ljava/lang/String;[BIIIZ)J", reinterpret_cast<void*>(videoCreate)},
    {"videoSendPacket", "(JLjava/nio/ByteBuffer;IJZ)I", reinterpret_cast<void*>(videoSendPacket)},
    {"videoReceiveFrame", "(J)J", reinterpret_cast<void*>(videoReceiveFrame)},
    {"videoFrameInfo", "(J[J)V", reinterpret_cast<void*>(videoFrameInfo)},
    {"videoFrameRelease", "(J)V", reinterpret_cast<void*>(videoFrameRelease)},
    {"videoFlush", "(J)V", reinterpret_cast<void*>(videoFlush)},
    {"videoDiscardBefore", "(JJ)V", reinterpret_cast<void*>(videoDiscardBefore)},
    {"videoRelease", "(J)V", reinterpret_cast<void*>(videoRelease)},
    {"videoFrameToBitmap", "(JIII)Landroid/graphics/Bitmap;", reinterpret_cast<void*>(videoFrameToBitmap)},
    {"videoRenderFrame", "(JLandroid/view/Surface;JI)Z", reinterpret_cast<void*>(videoRenderFrame)},
    {"videoGlRelease", "()V", reinterpret_cast<void*>(videoGlRelease)},};

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass clazz = env->FindClass(kNativeClass);
    if (clazz == nullptr) return JNI_ERR;
    if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != 0) return JNI_ERR;
    env->DeleteLocalRef(clazz);
    return JNI_VERSION_1_6;
}
