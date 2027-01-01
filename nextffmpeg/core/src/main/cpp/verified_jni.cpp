// JNI bridge for the Lean 4 verified bitstream parsers.
//
// The heavy lifting is in verification/lean (Lean proofs, generated C) and is
// archived as libnextffmpeg_verified.a. This file only moves byte arrays across
// the JNI boundary.

#include <jni.h>

#include <vector>

#include "nextffmpeg_verified.h"

namespace {

std::vector<uint8_t> CopyByteArray(JNIEnv* env, jbyteArray array) {
    if (array == nullptr) return {};
    const jsize size = env->GetArrayLength(array);
    if (size <= 0) return {};
    std::vector<uint8_t> bytes(static_cast<size_t>(size));
    env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    return bytes;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeH264ParseNalHeader(
    JNIEnv* env, jobject /*thiz*/, jbyteArray data) {
    nextffmpeg_verified_init();
    const std::vector<uint8_t> bytes = CopyByteArray(env, data);
    return static_cast<jlong>(nextffmpeg_verified_h264_nal_header(bytes.data(), bytes.size()));
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeH264ParseSpsHeader(
    JNIEnv* env, jobject /*thiz*/, jbyteArray data) {
    nextffmpeg_verified_init();
    const std::vector<uint8_t> bytes = CopyByteArray(env, data);
    return static_cast<jlong>(nextffmpeg_verified_h264_sps_header(bytes.data(), bytes.size()));
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeAacParseAdtsHeader(
    JNIEnv* env, jobject /*thiz*/, jbyteArray data) {
    nextffmpeg_verified_init();
    const std::vector<uint8_t> bytes = CopyByteArray(env, data);
    return static_cast<jlong>(nextffmpeg_verified_aac_adts_header(bytes.data(), bytes.size()));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegNative_nativeH264UnescapeRbsp(
    JNIEnv* env, jobject /*thiz*/, jbyteArray data) {
    nextffmpeg_verified_init();
    const std::vector<uint8_t> bytes = CopyByteArray(env, data);
    // Unescaping never increases the size, so the input length is enough.
    std::vector<uint8_t> out(bytes.size() + 1);
    const int64_t written = nextffmpeg_verified_h264_unescape_rbsp(
        bytes.data(), bytes.size(), out.data(), out.size());
    if (written < 0 || static_cast<size_t>(written) > out.size()) return nullptr;
    jbyteArray result = env->NewByteArray(static_cast<jsize>(written));
    if (result == nullptr) return nullptr;
    if (written > 0) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(written),
                                reinterpret_cast<const jbyte*>(out.data()));
    }
    return result;
}
