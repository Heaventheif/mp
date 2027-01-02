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
#include <libavformat/avformat.h>
}

#include "extractor/stream_mime.h"
#include "extractor/demuxer.h"
#include "extractor/subtitle_decoder.h"

namespace {

// Names this library in the messages of exceptions translated from C++ ones.
constexpr const char* kLayer = "FFmpeg demuxer";
// The class whose external functions the table at the end registers (kept by consumer-rules.pro).
constexpr const char* kNativeClass = "io/ffmedia3/extractor/internal/ExtractorNative";

// The helpers every JNI shell needs (handles, exceptions, entry-point guards); see jni_support.h.
using ffmedia3::jni::bytesFromJava;
using ffmedia3::jni::bytesToJava;
using ffmedia3::jni::checkedHandle;
using ffmedia3::jni::checkOutLength;
using ffmedia3::jni::clearExceptions;
using ffmedia3::jni::handleToPointer;
using ffmedia3::jni::listDecoders;
using ffmedia3::jni::packetBytes;
using ffmedia3::jni::pointerToHandle;
using ffmedia3::jni::setArrayElement;
using ffmedia3::jni::stringArray;
using ffmedia3::jni::throwIllegalArgument;
using ffmedia3::jni::throwIllegalState;
using ffmedia3::jni::toJavaString;
using ffmedia3::jni::utf8FromJava;
using ffmedia3::jni::guarded;

// The JVM, for the byte reader's destructor (see JniByteReader); set in JNI_OnLoad.
JavaVM* javaVm = nullptr;

// ByteReader backed by io.ffmedia3.extractor.NativeReader.

class JniByteReader : public ffmedia3::ByteReader {
public:
    JniByteReader(JNIEnv* env, jobject reader) {
        reader_ = env->NewGlobalRef(reader);
        if (reader_ == nullptr) throw std::runtime_error("Could not reference the reader");
        jclass clazz = env->GetObjectClass(reader_);
        // One lookup at a time: a failed GetMethodID leaves NoSuchMethodError pending, and no
        // JNI function may be called while an exception is pending (CheckJNI aborts on it).
        readMethod_ = env->GetMethodID(clazz, "read", "(Ljava/nio/ByteBuffer;I)I");
        if (readMethod_ != nullptr) seekMethod_ = env->GetMethodID(clazz, "seek", "(J)J");
        if (seekMethod_ != nullptr) sizeMethod_ = env->GetMethodID(clazz, "size", "()J");
        env->DeleteLocalRef(clazz);
        if (readMethod_ == nullptr || seekMethod_ == nullptr || sizeMethod_ == nullptr) {
            // NoSuchMethodError is pending; release what was acquired (the destructor does not
            // run for an object whose constructor threw). DeleteGlobalRef is allowed with a
            // pending exception.
            env->DeleteGlobalRef(reader_);
            reader_ = nullptr;
            throw std::runtime_error("NativeReader lacks read/seek/size");
        }
    }

    ~JniByteReader() override {
        if (reader_ == nullptr || javaVm == nullptr) return;
        JNIEnv* env = nullptr;
        bool detach = false;
        // The reader can be destroyed on a thread the JVM does not know (one that never called
        // into Java); attach it for the DeleteGlobalRef so the reference cannot leak.
        jint state = javaVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (state == JNI_EDETACHED) {
#if defined(__ANDROID__)
            // The NDK's jni.h takes JNIEnv**, the desktop JDK's takes void**.
            if (javaVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
#else
            if (javaVm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK) return;
#endif
            detach = true;
        } else if (state != JNI_OK) {
            return;
        }
        env->DeleteGlobalRef(reader_);
        reader_ = nullptr;
        if (detach) javaVm->DetachCurrentThread();
    }

    int read(uint8_t* buffer, int size) override {
        JNIEnv* env = attachedEnv();
        if (env == nullptr) return AVERROR(EIO);
        jobject byteBuffer = env->NewDirectByteBuffer(buffer, size);
        if (byteBuffer == nullptr) {
            clearExceptions(env);
            return AVERROR(ENOMEM);
        }
        // Signature "(Ljava/nio/ByteBuffer;I)I": the destination buffer and the byte count.
        int result = env->CallIntMethod(reader_, readMethod_, byteBuffer, size);
        env->DeleteLocalRef(byteBuffer);
        return clearExceptions(env) ? result : AVERROR(EIO);
    }

    int64_t seek(int64_t position) override {
        JNIEnv* env = attachedEnv();
        if (env == nullptr) return AVERROR(EIO);
        int64_t result = env->CallLongMethod(reader_, seekMethod_, position);
        return clearExceptions(env) ? result : AVERROR(EIO);
    }

    int64_t size() override {
        JNIEnv* env = attachedEnv();
        if (env == nullptr) return AVERROR(EIO);
        int64_t result = env->CallLongMethod(reader_, sizeMethod_);
        return clearExceptions(env) ? result : AVERROR(EIO);
    }

private:
    static JNIEnv* attachedEnv() {
        JNIEnv* env = nullptr;
        if (javaVm == nullptr || javaVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
            return nullptr;
        }
        return env;
    }

    jobject reader_ = nullptr;
    jmethodID readMethod_ = nullptr;
    jmethodID seekMethod_ = nullptr;
    jmethodID sizeMethod_ = nullptr;
};

// ---------------------------------------------------------------------------------------------
// Demuxer

// A demuxed packet handed to Java. It owns the packet (moved out of the demuxer, so the data is
// not copied) until demuxerPacketRelease().
struct PacketHandle {
    AVPacket* packet = av_packet_alloc();

    ~PacketHandle() { av_packet_free(&packet); }
};

struct DemuxerHandle {
    std::unique_ptr<JniByteReader> reader;
    std::unique_ptr<ffmedia3::Demuxer> demuxer;
};

// The demuxer of `handle`, or nullptr with IllegalStateException pending.
ffmedia3::Demuxer* demuxerOf(JNIEnv* env, jlong handle) {
    auto* handlePtr = checkedHandle<DemuxerHandle>(env, handle);
    return handlePtr != nullptr ? handlePtr->demuxer.get() : nullptr;
}

// Track `index` of the demuxer, or nullptr with IllegalArgumentException pending when the
// index is out of range. Callers must return right away in that case: no JNI function may be
// used while an exception is pending (CheckJNI aborts the process on it).
const ffmedia3::TrackInfo* checkedTrack(JNIEnv* env, const ffmedia3::Demuxer* demuxer, jint index) {
    if (demuxer == nullptr || index < 0 || index >= demuxer->trackCount()) {
        throwIllegalArgument(env, "Track index " + std::to_string(index) + " is out of range");
        return nullptr;
    }
    return &demuxer->track(index);
}

jstring demuxerProbe(JNIEnv* env, jobject, jbyteArray data, jint size) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        // `size` is the caller's claim about how many bytes of `data` are valid; it can never
        // exceed what the array holds, otherwise the probe would read past it.
        if (data == nullptr || size <= 0 || static_cast<jsize>(size) > env->GetArrayLength(data)) return nullptr;
        // A copy keeps the probe exception-safe: pinned array elements that are not released
        // when a C++ exception unwinds would stay pinned until the next collection.
        std::vector<uint8_t> bytes(static_cast<size_t>(size));
        env->GetByteArrayRegion(data, 0, static_cast<jsize>(size), reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return nullptr;
        return toJavaString(env, ffmedia3::Demuxer::probe(bytes.data(), size));
    });
}

jlong demuxerCreate(JNIEnv* env, jobject, jobject reader) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        auto handle = std::make_unique<DemuxerHandle>();
        handle->reader = std::make_unique<JniByteReader>(env, reader);
        handle->demuxer = std::make_unique<ffmedia3::Demuxer>(handle->reader.get());
        return pointerToHandle(handle.release());
    });
}

jint demuxerOpen(JNIEnv* env, jobject, jlong handle) {
    return guarded<jint>(env, AVERROR(EINVAL), kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->open() : AVERROR(EINVAL);
    });
}

jint demuxerTrackCount(JNIEnv* env, jobject, jlong handle) {
    return guarded<jint>(env, 0, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->trackCount() : 0;
    });
}

jstring demuxerTrackMimeType(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return toJavaString(env, track->mimeType);
    });
}

jstring demuxerTrackCodecName(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return toJavaString(env, track->codecName);
    });
}

jstring demuxerTrackCodecs(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return track->codecs.empty() ? nullptr : toJavaString(env, track->codecs);
    });
}

jstring demuxerTrackLanguage(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return toJavaString(env, track->language);
    });
}

jstring demuxerTrackTitle(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return toJavaString(env, track->title);
    });
}

jbyteArray demuxerTrackExtradata(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jbyteArray>(env, nullptr, kLayer, [&]() -> jbyteArray {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return nullptr;
        return bytesToJava(env, track->extradata);
    });
}

void demuxerTrackInfo(JNIEnv* env, jobject, jlong handle, jint index, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr || !checkOutLength(env, out, 17)) return false;
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        if (track == nullptr) return false;
        // {type, width, height, fpsNum, fpsDen, sarNum, sarDen, rotation, bitRate, sampleRate,
        //  channels, pcmEncoding, colorRange, colorSpace, colorPrimaries, colorTransfer, blockAlign}
        jlong values[17] = {
            static_cast<jlong>(track->type), track->width,         track->height,         track->fpsNum,
            track->fpsDen,                  track->sarNum,         track->sarDen,         track->rotationDegrees,
            track->bitRate,                 track->sampleRate,     track->channels,       track->pcmEncoding,
            track->colorRange,              track->colorSpace,     track->colorPrimaries, track->colorTransfer,
            track->blockAlign,
        };
        env->SetLongArrayRegion(out, 0, 17, values);
        return false;
    });
}

jobjectArray demuxerMetadata(JNIEnv* env, jobject, jlong handle) {
    return guarded<jobjectArray>(env, nullptr, kLayer, [&]() -> jobjectArray {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        std::vector<std::pair<std::string, std::string>> entries = demuxer->metadata();
        jclass stringClass = env->FindClass("java/lang/String");
        if (stringClass == nullptr) return nullptr;
        jobjectArray array = env->NewObjectArray(static_cast<jsize>(entries.size() * 2), stringClass, nullptr);
        env->DeleteLocalRef(stringClass);
        if (array == nullptr) return nullptr;
        for (size_t i = 0; i < entries.size(); i++) {
            setArrayElement(env, array, static_cast<jsize>(i * 2), toJavaString(env, entries[i].first));
            setArrayElement(env, array, static_cast<jsize>(i * 2 + 1), toJavaString(env, entries[i].second));
            if (env->ExceptionCheck()) return nullptr;
        }
        return array;
    });
}

jlong demuxerDurationUs(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, -1, kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->durationUs() : -1;
    });
}

jboolean demuxerIsSeekable(JNIEnv* env, jobject, jlong handle) {
    return guarded<jboolean>(env, JNI_FALSE, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr && demuxer->isSeekable() ? JNI_TRUE : JNI_FALSE;
    });
}

jstring demuxerContainerName(JNIEnv* env, jobject, jlong handle) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? toJavaString(env, demuxer->containerName()) : nullptr;
    });
}

jlong demuxerBitRate(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, -1, kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->bitRate() : -1;
    });
}

jint demuxerChapterCount(JNIEnv* env, jobject, jlong handle) {
    return guarded<jint>(env, 0, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? static_cast<jint>(demuxer->chapters().size()) : 0;
    });
}

const ffmedia3::ChapterInfo* checkedChapter(JNIEnv* env, const ffmedia3::Demuxer* demuxer, jint index) {
    if (demuxer == nullptr || index < 0 || static_cast<size_t>(index) >= demuxer->chapters().size()) {
        throwIllegalArgument(env, "Chapter index " + std::to_string(index) + " is out of range");
        return nullptr;
    }
    return &demuxer->chapters()[index];
}

jstring demuxerChapterTitle(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::ChapterInfo* chapter = checkedChapter(env, demuxer, index);
        if (chapter == nullptr) return nullptr;
        return toJavaString(env, chapter->title);
    });
}

/** Fills {startUs, endUs} of a chapter; endUs is -1 when the container does not give it. */
void demuxerChapterTimes(JNIEnv* env, jobject, jlong handle, jint index, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr || !checkOutLength(env, out, 2)) return false;
        const ffmedia3::ChapterInfo* chapter = checkedChapter(env, demuxer, index);
        if (chapter == nullptr) return false;
        jlong values[2] = {chapter->startUs, chapter->endUs};
        env->SetLongArrayRegion(out, 0, 2, values);
        return false;
    });
}

jint demuxerAttachmentCount(JNIEnv* env, jobject, jlong handle) {
    return guarded<jint>(env, 0, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? static_cast<jint>(demuxer->attachments().size()) : 0;
    });
}

const ffmedia3::AttachmentInfo* checkedAttachment(JNIEnv* env, const ffmedia3::Demuxer* demuxer, jint index) {
    if (demuxer == nullptr || index < 0 || static_cast<size_t>(index) >= demuxer->attachments().size()) {
        throwIllegalArgument(env, "Attachment index " + std::to_string(index) + " is out of range");
        return nullptr;
    }
    return &demuxer->attachments()[index];
}

jstring demuxerAttachmentName(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::AttachmentInfo* attachment = checkedAttachment(env, demuxer, index);
        if (attachment == nullptr) return nullptr;
        return toJavaString(env, attachment->fileName);
    });
}

jstring demuxerAttachmentMimeType(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jstring>(env, nullptr, kLayer, [&]() -> jstring {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::AttachmentInfo* attachment = checkedAttachment(env, demuxer, index);
        if (attachment == nullptr) return nullptr;
        return toJavaString(env, attachment->mimeType);
    });
}

jboolean demuxerAttachmentIsFont(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jboolean>(env, JNI_FALSE, kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return JNI_FALSE;
        const ffmedia3::AttachmentInfo* attachment = checkedAttachment(env, demuxer, index);
        return attachment != nullptr && attachment->isFont ? JNI_TRUE : JNI_FALSE;
    });
}

/** The attachment's bytes, or null until the packet carrying it has been read. */
jbyteArray demuxerAttachmentData(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jbyteArray>(env, nullptr, kLayer, [&]() -> jbyteArray {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return nullptr;
        const ffmedia3::AttachmentInfo* attachment = checkedAttachment(env, demuxer, index);
        if (attachment == nullptr || !attachment->complete) return nullptr;
        return bytesToJava(env, attachment->data);
    });
}

/** Returns a packet handle, 0 at the end of input, or a negative FFmpeg error code. */
jlong demuxerReadPacket(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, static_cast<jlong>(AVERROR(EIO)), kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        if (demuxer == nullptr) return static_cast<jlong>(AVERROR(EINVAL));
        auto owned = std::make_unique<PacketHandle>();
        int result = demuxer->takePacket(owned->packet);
        // The demuxer reports the end of the input with AVERROR_EOF; the Java side expects 0
        // for that and treats every negative value as a failure.
        if (result == AVERROR_EOF) return 0LL;
        if (result < 0) return static_cast<jlong>(result);
        return pointerToHandle(owned.release());
    });
}

/** Fills {trackIndex, pts, dts, duration, keyFrame(1)|corrupt(2), size}; times in microseconds. */
void demuxerPacketInfo(JNIEnv* env, jobject, jlong packetHandle, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        auto* handle = checkedHandle<PacketHandle>(env, packetHandle);
        if (handle == nullptr || !checkOutLength(env, out, 6)) return false;
        const AVPacket* packet = handle->packet;
        const int64_t flags = ((packet->flags & AV_PKT_FLAG_KEY) != 0 ? 1 : 0) |
                              ((packet->flags & AV_PKT_FLAG_CORRUPT) != 0 ? 2 : 0);
        // Timestamps are already in microseconds (see Demuxer::readPacket).
        // stream_index holds the track index (see Demuxer::readPacket).
        jlong values[6] = {packet->stream_index, packet->pts, packet->dts, packet->duration, flags,
                           static_cast<jlong>(packet->size)};
        env->SetLongArrayRegion(out, 0, 6, values);
        return false;
    });
}

jobject demuxerPacketData(JNIEnv* env, jobject, jlong packetHandle) {
    return guarded<jobject>(env, nullptr, kLayer, [&]() -> jobject {
        auto* handle = checkedHandle<PacketHandle>(env, packetHandle);
        if (handle == nullptr) return nullptr;
        const AVPacket* packet = handle->packet;
        // A zero-capacity buffer still needs a non-null address.
        static uint8_t emptyStorage = 0;
        return env->NewDirectByteBuffer(packet->size > 0 ? packet->data : &emptyStorage,
                                        static_cast<jlong>(std::max(packet->size, 0)));
    });
}

void demuxerPacketRelease(JNIEnv*, jobject, jlong packetHandle) { delete handleToPointer<PacketHandle>(packetHandle); }

jlong demuxerSeek(JNIEnv* env, jobject, jlong handle, jlong timeUs) {
    return guarded<jlong>(env, -1, kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->seekToTime(timeUs) : -1;
    });
}

jlong demuxerPendingSeekPosition(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, -1, kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->pendingSeekPosition() : -1;
    });
}

jint demuxerSeekAt(JNIEnv* env, jobject, jlong handle, jlong position, jlong timeUs) {
    return guarded<jint>(env, AVERROR(EINVAL), kLayer, [&] {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        return demuxer != nullptr ? demuxer->seekAtPosition(position, timeUs) : AVERROR(EINVAL);
    });
}

void demuxerRelease(JNIEnv*, jobject, jlong handle) { delete handleToPointer<DemuxerHandle>(handle); }

// Where the timestamps of track `index` start, in microseconds: a request for "second n of this
// track" means this time in the file. A track that carries no start time shares the file's.
jlong demuxerTrackStartTimeUs(JNIEnv* env, jobject, jlong handle, jint index) {
    return guarded<jlong>(env, -1, kLayer, [&]() -> jlong {
        ffmedia3::Demuxer* demuxer = demuxerOf(env, handle);
        const ffmedia3::TrackInfo* track = checkedTrack(env, demuxer, index);
        return track != nullptr ? track->startTimeUs : -1;
    });
}

jobjectArray availableDemuxers(JNIEnv* env, jobject) {
    return guarded<jobjectArray>(env, nullptr, kLayer, [&]() -> jobjectArray {
        std::vector<std::string> names;
        void* iterator = nullptr;
        const AVInputFormat* format = nullptr;
        while ((format = av_demuxer_iterate(&iterator)) != nullptr) names.emplace_back(format->name);
        return stringArray(env, names);
    });
}
// ---------------------------------------------------------------------------------------------
// Bitmap subtitles (demux/subtitle_decoder.h)

jobjectArray availableSubtitleDecoders(JNIEnv* env, jobject) { return listDecoders(env, AVMEDIA_TYPE_SUBTITLE); }

using SubtitleCues = std::vector<ffmedia3::SubtitleCue>;
// Values of one cue: start and duration in microseconds, then x, y, width and height in pixels
// of the frame, then the frame's width and height.
constexpr jsize kCueInfoSize = 8;

// Decodes one subtitle packet and returns the handle of the cues it shows (a handle to no cues
// when it shows nothing; release it with subtitleCuesRelease), or 0 when the packet is damaged
// or the decoder cannot be opened. The decoder is opened for the one packet and closed again:
// subtitle streams carry few packets, and nothing is left to release when a track is dropped.
jlong subtitleDecode(JNIEnv* env, jobject, jstring decoderName, jbyteArray extradata, jint frameWidth, jint frameHeight,
                     jbyteArray data, jint offset, jint size) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        if (data == nullptr || offset < 0 || size < 0 || static_cast<jsize>(offset) > env->GetArrayLength(data) - size) {
            throwIllegalArgument(env, "Subtitle sample lies outside its data");
            return 0LL;
        }
        std::vector<uint8_t> bytes(static_cast<size_t>(size));
        if (size > 0) env->GetByteArrayRegion(data, offset, size, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return 0LL;
        std::vector<uint8_t> extradataCopy = bytesFromJava(env, extradata);
        if (env->ExceptionCheck()) return 0LL;
        ffmedia3::SubtitleDecoder decoder(utf8FromJava(env, decoderName),
                                          extradataCopy.empty() ? nullptr : extradataCopy.data(),
                                          static_cast<int>(extradataCopy.size()), frameWidth, frameHeight);
        auto cues = std::make_unique<SubtitleCues>();
        if (!decoder.decode(size > 0 ? bytes.data() : nullptr, size, cues.get())) return 0LL;
        return pointerToHandle(cues.release());
    });
}

jint subtitleCueCount(JNIEnv*, jobject, jlong cuesHandle) {
    auto* cues = handleToPointer<SubtitleCues>(cuesHandle);
    return cues == nullptr ? 0 : static_cast<jint>(cues->size());
}

void subtitleCueInfo(JNIEnv* env, jobject, jlong cuesHandle, jint index, jlongArray out) {
    guarded<bool>(env, false, kLayer, [&] {
        if (!checkOutLength(env, out, kCueInfoSize)) return false;
        auto* cues = checkedHandle<SubtitleCues>(env, cuesHandle);
        if (cues == nullptr) return false;
        if (index < 0 || static_cast<size_t>(index) >= cues->size()) {
            throwIllegalArgument(env, "There is no subtitle cue " + std::to_string(index));
            return false;
        }
        const ffmedia3::SubtitleCue& cue = (*cues)[static_cast<size_t>(index)];
        const int64_t values[kCueInfoSize] = {cue.startUs, cue.durationUs, cue.x,  cue.y,
                                              cue.width,  cue.height,   cue.canvasWidth, cue.canvasHeight};
        env->SetLongArrayRegion(out, 0, kCueInfoSize, values);
        return false;
    });
}

jintArray subtitleCuePixels(JNIEnv* env, jobject, jlong cuesHandle, jint index) {
    return guarded<jintArray>(env, nullptr, kLayer, [&]() -> jintArray {
        auto* cues = checkedHandle<SubtitleCues>(env, cuesHandle);
        if (cues == nullptr) return nullptr;
        if (index < 0 || static_cast<size_t>(index) >= cues->size()) {
            throwIllegalArgument(env, "There is no subtitle cue " + std::to_string(index));
            return nullptr;
        }
        const std::vector<uint32_t>& rgba = (*cues)[static_cast<size_t>(index)].rgba;
        if (rgba.empty()) return nullptr;
        const jsize count = static_cast<jsize>(rgba.size());
        jintArray array = env->NewIntArray(count);
        if (array == nullptr) return nullptr;
        env->SetIntArrayRegion(array, 0, count, reinterpret_cast<const jint*>(rgba.data()));
        if (env->ExceptionCheck()) return nullptr;
        return array;
    });
}

void subtitleCuesRelease(JNIEnv*, jobject, jlong cuesHandle) { delete handleToPointer<SubtitleCues>(cuesHandle); }

jstring ffmpegVersion(JNIEnv* env, jobject) { return ffmedia3::jni::ffmpegVersion(env); }

jstring buildInfo(JNIEnv* env, jobject) { return ffmedia3::jni::buildInfo(env, kLayer); }

}  // namespace

const JNINativeMethod kMethods[] = {
    {"ffmpegVersion", "()Ljava/lang/String;", reinterpret_cast<void*>(ffmpegVersion)},
    {"buildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(buildInfo)},
    {"availableDemuxers", "()[Ljava/lang/String;", reinterpret_cast<void*>(availableDemuxers)},
    {"availableSubtitleDecoders", "()[Ljava/lang/String;", reinterpret_cast<void*>(availableSubtitleDecoders)},
    {"demuxerProbe", "([BI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerProbe)},
    {"demuxerCreate", "(Lio/ffmedia3/extractor/NativeReader;)J", reinterpret_cast<void*>(demuxerCreate)},
    {"demuxerOpen", "(J)I", reinterpret_cast<void*>(demuxerOpen)},
    {"demuxerTrackCount", "(J)I", reinterpret_cast<void*>(demuxerTrackCount)},
    {"demuxerTrackMimeType", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerTrackMimeType)},
    {"demuxerTrackCodecName", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerTrackCodecName)},
    {"demuxerTrackCodecs", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerTrackCodecs)},
    {"demuxerTrackLanguage", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerTrackLanguage)},
    {"demuxerTrackTitle", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerTrackTitle)},
    {"demuxerTrackExtradata", "(JI)[B", reinterpret_cast<void*>(demuxerTrackExtradata)},
    {"demuxerTrackInfo", "(JI[J)V", reinterpret_cast<void*>(demuxerTrackInfo)},
    {"demuxerTrackStartTimeUs", "(JI)J", reinterpret_cast<void*>(demuxerTrackStartTimeUs)},
    {"demuxerMetadata", "(J)[Ljava/lang/String;", reinterpret_cast<void*>(demuxerMetadata)},
    {"demuxerDurationUs", "(J)J", reinterpret_cast<void*>(demuxerDurationUs)},
    {"demuxerIsSeekable", "(J)Z", reinterpret_cast<void*>(demuxerIsSeekable)},
    {"demuxerContainerName", "(J)Ljava/lang/String;", reinterpret_cast<void*>(demuxerContainerName)},
    {"demuxerBitRate", "(J)J", reinterpret_cast<void*>(demuxerBitRate)},
    {"demuxerChapterCount", "(J)I", reinterpret_cast<void*>(demuxerChapterCount)},
    {"demuxerChapterTitle", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerChapterTitle)},
    {"demuxerChapterTimes", "(JI[J)V", reinterpret_cast<void*>(demuxerChapterTimes)},
    {"demuxerAttachmentCount", "(J)I", reinterpret_cast<void*>(demuxerAttachmentCount)},
    {"demuxerAttachmentName", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerAttachmentName)},
    {"demuxerAttachmentMimeType", "(JI)Ljava/lang/String;", reinterpret_cast<void*>(demuxerAttachmentMimeType)},
    {"demuxerAttachmentIsFont", "(JI)Z", reinterpret_cast<void*>(demuxerAttachmentIsFont)},
    {"demuxerAttachmentData", "(JI)[B", reinterpret_cast<void*>(demuxerAttachmentData)},
    {"demuxerReadPacket", "(J)J", reinterpret_cast<void*>(demuxerReadPacket)},
    {"demuxerPacketInfo", "(J[J)V", reinterpret_cast<void*>(demuxerPacketInfo)},
    {"demuxerPacketData", "(J)Ljava/nio/ByteBuffer;", reinterpret_cast<void*>(demuxerPacketData)},
    {"demuxerPacketRelease", "(J)V", reinterpret_cast<void*>(demuxerPacketRelease)},
    {"demuxerSeek", "(JJ)J", reinterpret_cast<void*>(demuxerSeek)},
    {"demuxerPendingSeekPosition", "(J)J", reinterpret_cast<void*>(demuxerPendingSeekPosition)},
    {"demuxerSeekAt", "(JJJ)I", reinterpret_cast<void*>(demuxerSeekAt)},
    {"demuxerRelease", "(J)V", reinterpret_cast<void*>(demuxerRelease)},
    {"subtitleDecode", "(Ljava/lang/String;[BII[BII)J", reinterpret_cast<void*>(subtitleDecode)},
    {"subtitleCueCount", "(J)I", reinterpret_cast<void*>(subtitleCueCount)},
    {"subtitleCueInfo", "(JI[J)V", reinterpret_cast<void*>(subtitleCueInfo)},
    {"subtitleCuePixels", "(JI)[I", reinterpret_cast<void*>(subtitleCuePixels)},
    {"subtitleCuesRelease", "(J)V", reinterpret_cast<void*>(subtitleCuesRelease)},};

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    javaVm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass clazz = env->FindClass(kNativeClass);
    if (clazz == nullptr) return JNI_ERR;
    if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != 0) return JNI_ERR;
    env->DeleteLocalRef(clazz);
    return JNI_VERSION_1_6;
}
