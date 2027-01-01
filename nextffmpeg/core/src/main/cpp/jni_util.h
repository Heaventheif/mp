#pragma once

// JNI and logging helpers that do not depend on FFmpeg. ass_jni.cpp includes
// this file so pack-ass can build without FFmpeg headers.

#include <android/log.h>
#include <jni.h>

#include <string>
#include <vector>

#define NEXTFFMPEG_LOG_TAG "NextFFmpeg"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, NEXTFFMPEG_LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, NEXTFFMPEG_LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, NEXTFFMPEG_LOG_TAG, __VA_ARGS__)

namespace nextffmpeg {

inline std::string JStringToString(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

inline std::vector<uint8_t> JByteArrayToVector(JNIEnv* env, jbyteArray array) {
    if (array == nullptr) return {};
    const jsize size = env->GetArrayLength(array);
    if (size <= 0) return {};
    std::vector<uint8_t> result(static_cast<size_t>(size));
    env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte*>(result.data()));
    return result;
}

}  // namespace nextffmpeg
