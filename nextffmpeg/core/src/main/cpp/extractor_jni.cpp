// JNI adapter for the FFmpeg extractor: connects FfmpegExtractorIo (Kotlin,
// which owns the Media3 ExtractorInput and its byte cache) to a custom
// AVIOContext, and exposes the Demuxer core to FfmpegNative.
#include "common.h"
#include "extractor_core.h"

#include <cerrno>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <vector>

namespace {

using namespace nextffmpeg;
using nextffmpeg::extractor::Demuxer;
using nextffmpeg::extractor::kResultEndOfInput;
using nextffmpeg::extractor::kResultError;
using nextffmpeg::extractor::kResultOk;
using nextffmpeg::extractor::kResultSeekNeeded;

// nativeExtractorReadPacket status values. kResultOk, kResultSeekNeeded and
// kResultEndOfInput are shared with the other calls.
constexpr int kResultBufferTooSmall = 3;

constexpr int kIoBufferSize = 64 * 1024;
// Returned by FfmpegExtractorIo.read() when the input has to be repositioned.
constexpr int kIoSeekNeeded = -2;
constexpr int kIoEndOfInput = -1;
constexpr int kAvSeekSize = 0x10000;  // AVSEEK_SIZE

// JNI view of FfmpegExtractorIo.
struct IoMethods {
    jmethodID read = nullptr;
    jmethodID seek = nullptr;
};

struct InterruptMethods {
    jclass threadClass = nullptr;
    jmethodID currentThread = nullptr;
    jmethodID isInterrupted = nullptr;
};

std::mutex gJniMutex;
InterruptMethods gInterruptMethods;

// The interrupt callback runs on the loading thread: asking that thread
// whether it was interrupted lets FFmpeg stop between two reads.
bool IsLoadingThreadInterrupted(JNIEnv* env) {
    std::lock_guard<std::mutex> lock(gJniMutex);
    if (gInterruptMethods.threadClass == nullptr) {
        jclass threadClass = env->FindClass("java/lang/Thread");
        if (threadClass == nullptr) {
            env->ExceptionClear();
            return false;
        }
        jmethodID currentThread = env->GetStaticMethodID(threadClass, "currentThread", "()Ljava/lang/Thread;");
        jmethodID isInterrupted = env->GetMethodID(threadClass, "isInterrupted", "()Z");
        if (currentThread == nullptr || isInterrupted == nullptr) {
            env->ExceptionClear();
            env->DeleteLocalRef(threadClass);
            return false;
        }
        gInterruptMethods.threadClass = static_cast<jclass>(env->NewGlobalRef(threadClass));
        gInterruptMethods.currentThread = currentThread;
        gInterruptMethods.isInterrupted = isInterrupted;
        env->DeleteLocalRef(threadClass);
    }
    jobject thread = env->CallStaticObjectMethod(gInterruptMethods.threadClass, gInterruptMethods.currentThread);
    if (thread == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    const jboolean interrupted = env->CallBooleanMethod(thread, gInterruptMethods.isInterrupted);
    env->DeleteLocalRef(thread);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return interrupted == JNI_TRUE;
}

struct ExtractorState {
    Demuxer demuxer;
    // Custom I/O over the Kotlin side. Replaced when Media3 repositions the input.
    AVIOContext* avio = nullptr;
    // Valid for the duration of one JNI call.
    JNIEnv* env = nullptr;
    jobject io = nullptr;
    IoMethods methods;
    jbyteArray scratch = nullptr;
    // Set when the Kotlin side asked for a reposition during the last call.
    bool seekNeeded = false;
    // A packet was read and waits to be copied; it is delivered on the next call.
    bool packetPending = false;
    std::string fileName;

    ~ExtractorState() { DestroyAvio(); }

    void DestroyAvio() {
        if (avio == nullptr) return;
        av_freep(&avio->buffer);
        avio_context_free(&avio);
    }

    bool Attach(JNIEnv* jniEnv, jobject ioObject) {
        env = jniEnv;
        io = ioObject;
        seekNeeded = false;
        if (io == nullptr) return false;
        jclass clazz = env->GetObjectClass(io);
        if (clazz == nullptr) return false;
        methods.read = env->GetMethodID(clazz, "read", "([BII)I");
        methods.seek = env->GetMethodID(clazz, "seek", "(JI)J");
        env->DeleteLocalRef(clazz);
        if (methods.read == nullptr || methods.seek == nullptr) {
            env->ExceptionClear();
            io = nullptr;
            return false;
        }
        if (scratch == nullptr) {
            scratch = env->NewByteArray(kIoBufferSize);
            if (scratch == nullptr) {
                env->ExceptionClear();
                io = nullptr;
                return false;
            }
        }
        return true;
    }

    void Detach() {
        if (scratch != nullptr && env != nullptr) env->DeleteLocalRef(scratch);
        scratch = nullptr;
        env = nullptr;
        io = nullptr;
    }

    // Creates the AVIOContext reading through the Kotlin side.
    bool CreateAvio() {
        DestroyAvio();
        auto* buffer = static_cast<uint8_t*>(av_malloc(kIoBufferSize));
        if (buffer == nullptr) return false;
        avio = avio_alloc_context(buffer, kIoBufferSize, 0, this, &ReadThunk, nullptr, &SeekThunk);
        return avio != nullptr;
    }

    // Interrupt callback of the AVFormatContext.
    static int InterruptThunk(void* opaque) {
        auto* state = static_cast<ExtractorState*>(opaque);
        if (state->env == nullptr) return 0;
        // A pending exception from a callback stops FFmpeg too; JNI calls
        // other than the ones in Detach() are not allowed while it is pending.
        if (state->env->ExceptionCheck()) return 1;
        return IsLoadingThreadInterrupted(state->env) ? 1 : 0;
    }

    static int ReadThunk(void* opaque, uint8_t* target, int size) {
        auto* state = static_cast<ExtractorState*>(opaque);
        if (state->env == nullptr || state->io == nullptr || state->scratch == nullptr) return AVERROR(EIO);
        JNIEnv* env = state->env;
        const int request = std::min(size, kIoBufferSize);
        const jint count = env->CallIntMethod(state->io, state->methods.read, state->scratch, 0, request);
        if (env->ExceptionCheck()) {
            // IOException or InterruptedException from the ExtractorInput. The
            // exception stays pending and is thrown to Media3 when the outer
            // call returns; no other JNI call is made until then.
            return AVERROR_EXIT;
        }
        if (count == kIoSeekNeeded) {
            state->seekNeeded = true;
            return AVERROR_EXIT;
        }
        if (count == kIoEndOfInput) return AVERROR_EOF;
        if (count <= 0 || count > request) return AVERROR(EIO);
        env->GetByteArrayRegion(state->scratch, 0, count, reinterpret_cast<jbyte*>(target));
        if (env->ExceptionCheck()) return AVERROR_EXIT;
        return count;
    }

    static int64_t SeekThunk(void* opaque, int64_t offset, int whence) {
        auto* state = static_cast<ExtractorState*>(opaque);
        if (state->env == nullptr || state->io == nullptr) return AVERROR(EIO);
        JNIEnv* env = state->env;
        const jlong result = env->CallLongMethod(state->io, state->methods.seek, static_cast<jlong>(offset), static_cast<jint>(whence));
        if (env->ExceptionCheck()) return AVERROR_EXIT;
        if (result == kIoSeekNeeded) {
            state->seekNeeded = true;
            return AVERROR(ESPIPE);
        }
        return result;
    }
};

ExtractorState* State(jlong handle) { return reinterpret_cast<ExtractorState*>(handle); }

AVIOContext* EnsureAvio(ExtractorState* state) {
    if (state->avio == nullptr && !state->CreateAvio()) return nullptr;
    return state->avio;
}

}  // namespace

// ===========================================================================
// Demuxer JNI
// ===========================================================================

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorCreate(JNIEnv*, jobject) {
    auto state = std::make_unique<ExtractorState>();
    return reinterpret_cast<jlong>(state.release());
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorRelease(JNIEnv*, jobject, jlong handle) {
    delete State(handle);
}

// Probes the format through a temporary AVIOContext. The Kotlin side serves
// these reads from its peek buffer, so sniffing consumes nothing.
extern "C" JNIEXPORT jstring JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorSniff(
    JNIEnv* env, jobject, jlong handle, jobject io, jstring fileName) {
    auto* state = State(handle);
    if (state == nullptr || !state->Attach(env, io)) return nullptr;
    const std::string name = JStringToString(env, fileName);
    std::string probed;
    if (state->CreateAvio()) {
        probed = Demuxer::Probe(state->avio, name.empty() ? nullptr : name.c_str());
    }
    state->DestroyAvio();
    state->Detach();
    if (probed.empty() || env->ExceptionCheck()) return nullptr;
    return NewUtf8String(env, probed);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorOpen(
    JNIEnv* env, jobject, jlong handle, jobject io, jstring formatName, jstring fileName, jobjectArray options) {
    auto* state = State(handle);
    if (state == nullptr || !state->Attach(env, io)) return kResultError;
    std::vector<std::pair<std::string, std::string>> optionPairs;
    if (options != nullptr) {
        const jsize length = env->GetArrayLength(options);
        for (jsize i = 0; i + 1 < length; i += 2) {
            auto key = static_cast<jstring>(env->GetObjectArrayElement(options, i));
            auto value = static_cast<jstring>(env->GetObjectArrayElement(options, i + 1));
            optionPairs.emplace_back(JStringToString(env, key), JStringToString(env, value));
            env->DeleteLocalRef(key);
            env->DeleteLocalRef(value);
        }
    }
    const std::string format = JStringToString(env, formatName);
    state->fileName = JStringToString(env, fileName);
    AVIOContext* avio = EnsureAvio(state);
    int result = kResultError;
    if (avio != nullptr) {
        result = state->demuxer.Open(avio, format, state->fileName.empty() ? nullptr : state->fileName.c_str(),
                                     optionPairs, AVIOInterruptCB{&ExtractorState::InterruptThunk, state});
    }
    if (state->seekNeeded) {
        // Retry from the new position with a fresh demuxer and AVIO buffer.
        state->demuxer.Close();
        state->DestroyAvio();
        state->Detach();
        return kResultSeekNeeded;
    }
    // An exception from a read callback is thrown to the caller as is.
    const bool pending = env->ExceptionCheck();
    state->Detach();
    return !pending && result == kResultOk ? 0 : kResultError;
}

// Media3 repositioned the input: the old AVIOContext holds bytes of the old
// position, so a fresh one starts at the new position.
extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorResetIo(JNIEnv* env, jobject, jlong handle, jobject io) {
    auto* state = State(handle);
    if (state == nullptr || !state->Attach(env, io)) return kResultError;
    const bool created = state->CreateAvio();
    if (created) state->demuxer.ReplaceIo(state->avio);
    state->Detach();
    return created ? kResultOk : kResultError;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorTrackCount(JNIEnv*, jobject, jlong handle) {
    auto* state = State(handle);
    return state != nullptr ? static_cast<jint>(state->demuxer.tracks().size()) : 0;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorTrackInfo(JNIEnv* env, jobject, jlong handle, jint index) {
    auto* state = State(handle);
    if (state == nullptr || index < 0 || static_cast<size_t>(index) >= state->demuxer.tracks().size()) return nullptr;
    return ToStringArray(env, nextffmpeg::extractor::TrackToStrings(state->demuxer.tracks()[static_cast<size_t>(index)]));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorTrackExtradata(JNIEnv* env, jobject, jlong handle, jint index) {
    auto* state = State(handle);
    if (state == nullptr || index < 0 || static_cast<size_t>(index) >= state->demuxer.tracks().size()) return nullptr;
    const auto& extradata = state->demuxer.tracks()[static_cast<size_t>(index)].extradata;
    if (extradata.empty()) return nullptr;
    jbyteArray array = env->NewByteArray(static_cast<jsize>(extradata.size()));
    if (array == nullptr) return nullptr;
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(extradata.size()), reinterpret_cast<const jbyte*>(extradata.data()));
    return array;
}

// Returns {status, size, timeUs, streamIndex, flags, durationUs}. status is 0
// when the packet was copied, 1 when the input must be repositioned, 2 at the
// end of input, 3 when the buffer is too small (retry with a larger one) and
// -1 on error. flags bit 0 marks a key frame.
extern "C" JNIEXPORT jlongArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorReadPacket(JNIEnv* env, jobject, jlong handle, jobject io, jbyteArray buffer) {
    auto* state = State(handle);
    jlongArray result = env->NewLongArray(6);
    if (state == nullptr || result == nullptr) return result;
    jlong values[6] = {-1, 0, 0, -1, 0, 0};
    auto finish = [&]() {
        // SetLongArrayRegion is not allowed with a pending exception; the
        // array then keeps its zeros, which Kotlin never reads (it throws).
        if (!env->ExceptionCheck()) env->SetLongArrayRegion(result, 0, 6, values);
        return result;
    };
    if (state == nullptr || !state->Attach(env, io)) return finish();
    if (!state->packetPending) {
        const int read = state->demuxer.ReadPacket();
        if (read == kResultEndOfInput) {
            values[0] = kResultEndOfInput;
            state->Detach();
            return finish();
        }
        if (read != kResultOk) {
            values[0] = state->seekNeeded ? kResultSeekNeeded : kResultError;
            state->Detach();
            return finish();
        }
        state->packetPending = true;
    }
    const auto& packet = state->demuxer.packet();
    const jsize capacity = buffer != nullptr ? env->GetArrayLength(buffer) : 0;
    if (capacity < packet.size) {
        values[0] = kResultBufferTooSmall;
        values[1] = packet.size;
        state->Detach();
        return finish();
    }
    if (packet.size > 0) env->SetByteArrayRegion(buffer, 0, packet.size, reinterpret_cast<const jbyte*>(packet.data));
    state->packetPending = false;
    values[0] = 0;
    values[1] = packet.size;
    values[2] = packet.timeUs;
    values[3] = packet.streamIndex;
    values[4] = packet.keyFrame ? 1 : 0;
    values[5] = packet.durationUs;
    state->Detach();
    return finish();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorSeek(JNIEnv* env, jobject, jlong handle, jobject io, jlong timeUs) {
    auto* state = State(handle);
    if (state == nullptr || !state->Attach(env, io)) return kResultError;
    const int result = state->demuxer.SeekTo(timeUs);
    state->packetPending = false;
    if (state->seekNeeded) {
        state->Detach();
        return kResultSeekNeeded;
    }
    const bool pending = env->ExceptionCheck();
    state->Detach();
    return !pending && result == kResultOk ? kResultOk : kResultError;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorDurationUs(JNIEnv*, jobject, jlong handle) {
    auto* state = State(handle);
    return state != nullptr ? state->demuxer.DurationUs() : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorIsSeekable(JNIEnv*, jobject, jlong handle) {
    auto* state = State(handle);
    return state != nullptr && state->demuxer.IsSeekable() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeExtractorFormatName(JNIEnv* env, jobject, jlong handle) {
    auto* state = State(handle);
    if (state == nullptr) return nullptr;
    return NewUtf8String(env, state->demuxer.formatName());
}

// Every demuxer of this build as "name ext1,ext2", sorted, so apps can ask
// which file extensions the loaded pack can open.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeListDemuxers(JNIEnv* env, jobject) {
    std::vector<std::string> entries;
    void* opaque = nullptr;
    while (const AVInputFormat* format = av_demuxer_iterate(&opaque)) {
        std::string entry = format->name != nullptr ? format->name : "";
        entry += '\t';
        entry += format->extensions != nullptr ? format->extensions : "";
        entries.push_back(std::move(entry));
    }
    std::sort(entries.begin(), entries.end());
    return ToStringArray(env, entries);
}
