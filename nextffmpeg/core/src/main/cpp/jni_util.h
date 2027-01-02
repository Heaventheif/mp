#pragma once

// JNI and logging helpers that do not depend on FFmpeg. ass_jni.cpp includes
// this file so pack-ass can build without FFmpeg headers.

#include <android/log.h>
#include <jni.h>

#include <cstdint>
#include <mutex>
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

// NewStringUTF needs Modified UTF-8. Metadata can hold 4-byte UTF-8 (emoji)
// or invalid bytes, which abort CheckJNI builds. Build the String from raw
// bytes with StandardCharsets.UTF_8 instead.
struct Utf8StringJni {
    jclass clazz = nullptr;
    jmethodID constructor = nullptr;
    jobject utf8 = nullptr;
};

inline Utf8StringJni& GetUtf8StringJni(JNIEnv* env) {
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

inline jstring NewUtf8String(JNIEnv* env, const std::string& value) {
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

inline jobjectArray ToStringArray(JNIEnv* env, const std::vector<std::string>& values) {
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

}  // namespace nextffmpeg
