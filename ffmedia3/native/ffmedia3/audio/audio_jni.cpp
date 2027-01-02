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

#include "audio/audio_mime.h"
#include "audio/audio_decoder.h"

namespace {

// Names this library in the messages of exceptions translated from C++ ones.
constexpr const char* kLayer = "FFmpeg audio";
// The class whose external functions the table at the end registers (kept by consumer-rules.pro).
constexpr const char* kNativeClass = "io/ffmedia3/audio/internal/AudioNative";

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


struct AudioDecoderHandle {
    std::unique_ptr<ffmedia3::AudioDecoder> decoder;
    // PCM handed to Java and not yet released; freed FIFO by audioFrameRelease.
    std::deque<std::unique_ptr<std::vector<uint8_t>>> handedOut;
};

// Media3's C.ENCODING_PCM_16BIT and C.ENCODING_PCM_FLOAT.
constexpr jint kPcmEncodingInt16 = 2;
constexpr jint kPcmEncodingFloat = 4;

jlong audioCreate(JNIEnv* env, jobject, jstring decoderName, jbyteArray extradata, jint sampleRate, jint channels,
                  jint blockAlign, jint pcmEncoding) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        std::vector<uint8_t> extradataCopy = bytesFromJava(env, extradata);
        if (env->ExceptionCheck()) return 0LL;
        if (pcmEncoding != kPcmEncodingInt16 && pcmEncoding != kPcmEncodingFloat) {
            throwIllegalArgument(env, "Unsupported PCM encoding " + std::to_string(pcmEncoding));
            return 0LL;
        }
        auto handle = std::make_unique<AudioDecoderHandle>();
        handle->decoder = std::make_unique<ffmedia3::AudioDecoder>(
            utf8FromJava(env, decoderName), extradataCopy.empty() ? nullptr : extradataCopy.data(),
            static_cast<int>(extradataCopy.size()), sampleRate, channels, blockAlign,
            pcmEncoding == kPcmEncodingFloat ? ffmedia3::AudioDecoder::PcmOutput::kFloat
                                             : ffmedia3::AudioDecoder::PcmOutput::kInt16);
        return pointerToHandle(handle.release());
    });
}

jint audioSendPacket(JNIEnv* env, jobject, jlong handle, jobject data, jint size, jlong ptsUs, jboolean eos) {
    return guarded<jint>(env, AVERROR(EINVAL), kLayer, [&] {
        auto* handlePtr = checkedHandle<AudioDecoderHandle>(env, handle);
        if (handlePtr == nullptr) return AVERROR(EINVAL);
        const uint8_t* bytes = nullptr;
        if (!packetBytes(env, data, size, &bytes)) return AVERROR(EINVAL);
        return handlePtr->decoder->sendPacket(bytes, size, ptsUs, eos == JNI_TRUE);
    });
}

jobject audioReceiveFrame(JNIEnv* env, jobject, jlong handle) {
    return guarded<jobject>(env, nullptr, kLayer, [&]() -> jobject {
        auto* handlePtr = checkedHandle<AudioDecoderHandle>(env, handle);
        if (handlePtr == nullptr || !handlePtr->decoder->hasFrame()) return nullptr;
        // The PCM vector moves out of the decoder; nothing is copied.
        auto pcm = std::make_unique<std::vector<uint8_t>>(std::move(handlePtr->decoder->takeFrame().pcm));
        // A zero-capacity buffer still needs a non-null address.
        static uint8_t emptyStorage = 0;
        jobject buffer = env->NewDirectByteBuffer(pcm->empty() ? &emptyStorage : pcm->data(), pcm->size());
        if (buffer == nullptr) return nullptr;  // OutOfMemoryError is pending
        handlePtr->handedOut.push_back(std::move(pcm));
        return buffer;
    });
}

/** Frees the oldest PCM buffer handed out (the renderer releases output buffers in order). */
void audioFrameRelease(JNIEnv*, jobject, jlong handle) {
    auto* handlePtr = handleToPointer<AudioDecoderHandle>(handle);
    if (handlePtr != nullptr && !handlePtr->handedOut.empty()) handlePtr->handedOut.pop_front();
}

/** Fills {presentationTimeUs, sizeInBytes, sampleRate, channelCount, endOfStream, pcmEncoding}. */
void audioFrameInfo(JNIEnv* env, jobject, jlong handle, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        auto* handlePtr = checkedHandle<AudioDecoderHandle>(env, handle);
        if (handlePtr == nullptr || !checkOutLength(env, out, 6)) return false;
        const ffmedia3::AudioDecoder::Frame* frame = nullptr;
        if (handlePtr->decoder->hasFrame()) frame = &handlePtr->decoder->peekFrame();
        // The encoding is a property of the decoder, also while no frame is pending.
        const bool isFloat = handlePtr->decoder->bytesPerSample() == 4;
        const jlong encoding = isFloat ? kPcmEncodingFloat : kPcmEncodingInt16;
        jlong values[6] = {frame != nullptr ? frame->presentationTimeUs : 0,
                           frame != nullptr ? static_cast<jlong>(frame->pcm.size()) : 0,
                           frame != nullptr ? frame->sampleRate : 0, frame != nullptr ? frame->channels : 0,
                           frame != nullptr && frame->endOfStream ? 1 : 0, encoding};
        env->SetLongArrayRegion(out, 0, 6, values);
        return false;
    });
}

void audioFlush(JNIEnv* env, jobject, jlong handle) {
    guarded<bool>(env, false, kLayer, [&] {
        auto* handlePtr = checkedHandle<AudioDecoderHandle>(env, handle);
        if (handlePtr != nullptr) {
            handlePtr->handedOut.clear();
            handlePtr->decoder->flush();
        }
        return false;
    });
}

void audioRelease(JNIEnv*, jobject, jlong handle) { delete handleToPointer<AudioDecoderHandle>(handle); }

jstring audioDecoderName(JNIEnv* env, jobject, jstring mimeType) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        std::string decoder = ffmedia3::audioDecoderForMimeType(utf8FromJava(env, mimeType));
        if (decoder.empty() || avcodec_find_decoder_by_name(decoder.c_str()) == nullptr) return nullptr;
        return toJavaString(env, decoder);
    });
}
jobjectArray availableAudioDecoders(JNIEnv* env, jobject) { return listDecoders(env, AVMEDIA_TYPE_AUDIO); }

jstring ffmpegVersion(JNIEnv* env, jobject) { return ffmedia3::jni::ffmpegVersion(env); }

jstring buildInfo(JNIEnv* env, jobject) { return ffmedia3::jni::buildInfo(env, kLayer); }

}  // namespace

const JNINativeMethod kMethods[] = {
    {"ffmpegVersion", "()Ljava/lang/String;", reinterpret_cast<void*>(ffmpegVersion)},
    {"buildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(buildInfo)},
    {"audioDecoderName", "(Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(audioDecoderName)},
    {"availableAudioDecoders", "()[Ljava/lang/String;", reinterpret_cast<void*>(availableAudioDecoders)},
    {"audioCreate", "(Ljava/lang/String;[BIIII)J", reinterpret_cast<void*>(audioCreate)},
    {"audioSendPacket", "(JLjava/nio/ByteBuffer;IJZ)I", reinterpret_cast<void*>(audioSendPacket)},
    {"audioReceiveFrame", "(J)Ljava/nio/ByteBuffer;", reinterpret_cast<void*>(audioReceiveFrame)},
    {"audioFrameInfo", "(J[J)V", reinterpret_cast<void*>(audioFrameInfo)},
    {"audioFrameRelease", "(J)V", reinterpret_cast<void*>(audioFrameRelease)},
    {"audioFlush", "(J)V", reinterpret_cast<void*>(audioFlush)},
    {"audioRelease", "(J)V", reinterpret_cast<void*>(audioRelease)},};

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass clazz = env->FindClass(kNativeClass);
    if (clazz == nullptr) return JNI_ERR;
    if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != 0) return JNI_ERR;
    env->DeleteLocalRef(clazz);
    return JNI_VERSION_1_6;
}
