// Helpers shared by the JNI shells of the native libraries (libffmedia3_extractor.so,
// libffmedia3_audio.so, libffmedia3_video.so and libffmedia3_ass.so). They are compiled into
// each, so everything here is inline or a template; nothing here includes FFmpeg, whose parts
// differ between the libraries (see jni_ffmpeg.h for the helpers that need it).
#pragma once

#include <jni.h>

#include <cstdint>
#include <cstring>
#include <deque>
#include <new>
#include <string>
#include <vector>

#include "common/rgba_image.h"

#if defined(__ANDROID__)
#include <android/bitmap.h>
#endif

namespace ffmedia3::jni {

// Opaque handles cross JNI as 64-bit integers; Java uses 0 for "released".

template <typename T>
T* handleToPointer(jlong handle) {
    return reinterpret_cast<T*>(static_cast<intptr_t>(handle));
}

template <typename T>
jlong pointerToHandle(T* pointer) {
    return static_cast<jlong>(reinterpret_cast<intptr_t>(pointer));
}

// ---------------------------------------------------------------------------------------------
// Exceptions

// Throws a Java exception unless one is already pending (the first error is the informative one).
inline void throwJava(JNIEnv* env, const char* className, const std::string& message) {
    if (env->ExceptionCheck()) return;
    jclass clazz = env->FindClass(className);
    if (clazz == nullptr) return;
    env->ThrowNew(clazz, message.c_str());
    env->DeleteLocalRef(clazz);
}

inline void throwIllegalState(JNIEnv* env, const std::string& message) {
    throwJava(env, "java/lang/IllegalStateException", message);
}

inline void throwIllegalArgument(JNIEnv* env, const std::string& message) {
    throwJava(env, "java/lang/IllegalArgumentException", message);
}

// Translates a C++ exception into a Java one, so that none ever unwinds through JNI (which
// would abort the process). `layer` names the library in the messages, e.g. "FFmpeg".
inline void translateException(JNIEnv* env, const char* layer) {
    if (env->ExceptionCheck()) return;
    try {
        throw;
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", std::string("The ") + layer + " native layer ran out of memory");
    } catch (const std::exception& e) {
        throwIllegalState(env, e.what());
    } catch (...) {
        throwIllegalState(env, std::string("Unknown error in the ") + layer + " native layer");
    }
}

// Runs `body()` for a native entry point: a Java exception pending on entry is left alone and
// `fallback` is returned; a C++ exception thrown inside is reported as a Java exception and
// `fallback` is returned; a Java exception raised by a JNI call inside is kept.
template <typename R, typename F>
R guarded(JNIEnv* env, R fallback, const char* layer, F&& body) {
    if (env->ExceptionCheck()) return fallback;
    try {
        R result = body();
        if (env->ExceptionCheck()) return fallback;
        return result;
    } catch (...) {
        translateException(env, layer);
        return fallback;
    }
}

// ---------------------------------------------------------------------------------------------
// Strings and bitmaps

// The characters of `value` as UTF-16 code units, or null when they could not be obtained
// (out of memory; an exception is pending then). Call releaseStringChars when done.
inline const jchar* stringChars(JNIEnv* env, jstring value) {
    return env->GetStringChars(value, nullptr);
}

inline void releaseStringChars(JNIEnv* env, jstring value, const jchar* chars) {
    if (chars != nullptr) env->ReleaseStringChars(value, chars);
}

inline void appendUtf8(std::string& out, uint32_t code) {
    if (code < 0x80) {
        out += static_cast<char>(code);
    } else if (code < 0x800) {
        out += static_cast<char>(0xC0 | (code >> 6));
        out += static_cast<char>(0x80 | (code & 0x3F));
    } else if (code < 0x10000) {
        out += static_cast<char>(0xE0 | (code >> 12));
        out += static_cast<char>(0x80 | ((code >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (code & 0x3F));
    } else {
        out += static_cast<char>(0xF0 | (code >> 18));
        out += static_cast<char>(0x80 | ((code >> 12) & 0x3F));
        out += static_cast<char>(0x80 | ((code >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (code & 0x3F));
    }
}

// Appends one UTF-16 code unit pair to `units`; returns how many units were appended (1 or 2).
inline size_t appendUtf16(jchar* units, uint32_t code) {
    if (code < 0x10000) {
        units[0] = static_cast<jchar>(code);
        return 1;
    }
    code -= 0x10000;
    units[0] = static_cast<jchar>(0xD800 + (code >> 10));
    units[1] = static_cast<jchar>(0xDC00 + (code & 0x3FF));
    return 2;
}

// The text of `value` in standard UTF-8, or an empty string for null. (JNI's GetStringUTFChars
// gives *modified* UTF-8, in which a character outside the Basic Multilingual Plane (an emoji, a
// rare ideograph) is two three-byte sequences instead of one four-byte one: libass and every
// other consumer of the text reads standard UTF-8.) An unpaired surrogate becomes U+FFFD.
inline std::string utf8FromJava(JNIEnv* env, jstring value) {
    if (value == nullptr) return std::string();
    const jsize length = env->GetStringLength(value);
    const jchar* units = stringChars(env, value);
    if (units == nullptr) return std::string();
    std::string result;
    try {
        result.reserve(static_cast<size_t>(length));
        for (jsize i = 0; i < length; i++) {
            uint32_t code = units[i];
            if (code >= 0xD800 && code <= 0xDBFF && i + 1 < length && units[i + 1] >= 0xDC00 && units[i + 1] <= 0xDFFF) {
                code = 0x10000 + ((code - 0xD800) << 10) + (units[i + 1] - 0xDC00);
                i++;
            } else if (code >= 0xD800 && code <= 0xDFFF) {
                code = 0xFFFD;
            }
            appendUtf8(result, code);
        }
    } catch (...) {
        releaseStringChars(env, value, units);
        throw;
    }
    releaseStringChars(env, value, units);
    return result;
}

#if defined(__ANDROID__)
// Copies `image` into the locked bitmap row by row. The bitmap's stride decides where each row
// starts: Android may pad rows, and a single memcpy over the whole buffer would both ignore that
// padding and write past the buffer's end.
inline bool copyIntoBitmap(JNIEnv* env, jobject bitmap, const RgbaImage& image) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width != static_cast<uint32_t>(image.width) ||
        info.height != static_cast<uint32_t>(image.height) ||
        info.stride < static_cast<uint32_t>(image.width) * 4u) {
        return false;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr) {
        return false;
    }
    const size_t rowBytes = static_cast<size_t>(image.width) * 4;
    const uint8_t* source = image.pixels.data();
    uint8_t* target = static_cast<uint8_t*>(pixels);
    for (int y = 0; y < image.height; y++) {
        memcpy(target + static_cast<size_t>(y) * info.stride, source + static_cast<size_t>(y) * rowBytes, rowBytes);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return true;
}

// Creates an ARGB_8888 bitmap holding `image` (the same memory layout, RGBA at 8 bits per
// channel), or returns null (with a Java exception pending when a JNI call failed).
inline jobject bitmapFromImage(JNIEnv* env, const RgbaImage& image) {
    if (image.width <= 0 || image.height <= 0 ||
        image.pixels.size() < static_cast<size_t>(image.width) * static_cast<size_t>(image.height) * 4) {
        return nullptr;
    }
    jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
    if (bitmapClass == nullptr) return nullptr;
    jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
    if (configClass == nullptr) {
        env->DeleteLocalRef(bitmapClass);
        return nullptr;
    }
    jmethodID createBitmapMethod = env->GetStaticMethodID(
        bitmapClass, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    if (createBitmapMethod == nullptr) {
        // A failed lookup leaves an exception pending; with one, no further JNI function may be
        // called (CheckJNI aborts the process on it). Answer before looking anything else up.
        env->DeleteLocalRef(configClass);
        env->DeleteLocalRef(bitmapClass);
        return nullptr;
    }
    jfieldID argb8888Field = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    if (argb8888Field == nullptr) {
        env->DeleteLocalRef(configClass);
        env->DeleteLocalRef(bitmapClass);
        return nullptr;
    }
    jobject argb8888 = env->GetStaticObjectField(configClass, argb8888Field);
    jobject bitmap =
        env->CallStaticObjectMethod(bitmapClass, createBitmapMethod, image.width, image.height, argb8888);
    env->DeleteLocalRef(argb8888);
    env->DeleteLocalRef(configClass);
    env->DeleteLocalRef(bitmapClass);
    if (bitmap == nullptr || env->ExceptionCheck()) return nullptr;
    if (!copyIntoBitmap(env, bitmap, image)) {
        env->DeleteLocalRef(bitmap);
        return nullptr;
    }
    return bitmap;
}
#endif

// ---------------------------------------------------------------------------------------------
// Handles and output arrays

// Resolves an opaque handle. Java uses 0 for "released"; that throws IllegalStateException
// (nullptr is returned then, which the callers check).
template <typename T>
T* checkedHandle(JNIEnv* env, jlong handle) {
    T* pointer = handleToPointer<T>(handle);
    if (pointer == nullptr) throwIllegalState(env, "Native handle is 0 (already released?)");
    return pointer;
}

// Checks that `out` has room for `required` elements; throws IllegalStateException otherwise.
inline bool checkOutLength(JNIEnv* env, jlongArray out, jsize required) {
    if (out != nullptr && env->GetArrayLength(out) >= required) return true;
    throwIllegalState(env, "Output array is too small (" + std::to_string(required) + " values required)");
    return false;
}

// ---------------------------------------------------------------------------------------------
// Arrays and strings

// The UTF-8 `value` as a Java string (through UTF-16, so that characters outside the Basic
// Multilingual Plane survive; NewStringUTF would read their four bytes as modified UTF-8), or
// null when it is empty. Bytes that are not well-formed UTF-8 each become U+FFFD.
inline jstring toJavaString(JNIEnv* env, const std::string& value) {
    if (value.empty()) return nullptr;
    const unsigned char* bytes = reinterpret_cast<const unsigned char*>(value.data());
    const size_t size = value.size();
    std::u16string units;
    units.reserve(size);
    auto continuation = [&](size_t at) { return at < size && (bytes[at] & 0xC0) == 0x80; };
    for (size_t i = 0; i < size;) {
        const unsigned char first = bytes[i];
        uint32_t code = 0xFFFD;
        size_t used = 1;
        if (first < 0x80) {
            code = first;
        } else if ((first & 0xE0) == 0xC0 && continuation(i + 1)) {
            code = ((first & 0x1F) << 6) | (bytes[i + 1] & 0x3F);
            used = 2;
            if (code < 0x80) code = 0xFFFD;  // overlong
        } else if ((first & 0xF0) == 0xE0 && continuation(i + 1) && continuation(i + 2)) {
            code = ((first & 0x0F) << 12) | ((bytes[i + 1] & 0x3F) << 6) | (bytes[i + 2] & 0x3F);
            used = 3;
            if (code < 0x800 || (code >= 0xD800 && code <= 0xDFFF)) code = 0xFFFD;
        } else if ((first & 0xF8) == 0xF0 && continuation(i + 1) && continuation(i + 2) && continuation(i + 3)) {
            code = ((first & 0x07) << 18) | ((bytes[i + 1] & 0x3F) << 12) | ((bytes[i + 2] & 0x3F) << 6) | (bytes[i + 3] & 0x3F);
            used = 4;
            if (code < 0x10000 || code > 0x10FFFF) code = 0xFFFD;
        }
        jchar pair[2];
        const size_t written = appendUtf16(pair, code);
        units.append(reinterpret_cast<const char16_t*>(pair), written);
        i += used;
    }
    return env->NewString(reinterpret_cast<const jchar*>(units.data()), static_cast<jsize>(units.size()));
}

// A copy of the bytes of `array` (empty for null).
inline std::vector<uint8_t> bytesFromJava(JNIEnv* env, jbyteArray array) {
    std::vector<uint8_t> bytes;
    if (array == nullptr) return bytes;
    const jsize length = env->GetArrayLength(array);
    if (length <= 0) return bytes;
    bytes.resize(static_cast<size_t>(length));
    env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
    return bytes;
}

// A Java byte array holding `bytes`, or null when it is empty (or when a JNI call failed, with
// the exception pending).
inline jbyteArray bytesToJava(JNIEnv* env, const std::vector<uint8_t>& bytes) {
    if (bytes.empty() || bytes.size() > static_cast<size_t>(INT32_MAX)) return nullptr;
    jbyteArray array = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (array == nullptr) return nullptr;
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return nullptr;
    return array;
}

// Stores `value` in `array[index]` and releases its local reference. Every string created for an
// array element would otherwise stay in the thread's local reference table until the native
// method returns; long metadata lists (or the decoder listings) exceed its capacity on older
// Android releases, which aborts the process.
inline void setArrayElement(JNIEnv* env, jobjectArray array, jsize index, jobject value) {
    if (env->ExceptionCheck()) return;
    env->SetObjectArrayElement(array, index, value);
    env->DeleteLocalRef(value);  // no-op for null; allowed while an exception is pending
}

inline jobjectArray stringArray(JNIEnv* env, const std::vector<std::string>& values) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (array == nullptr) return nullptr;
    for (size_t i = 0; i < values.size(); i++) {
        setArrayElement(env, array, static_cast<jsize>(i), toJavaString(env, values[i]));
        if (env->ExceptionCheck()) return nullptr;
    }
    return array;
}

// Returns true when no exception is pending. Otherwise describes and clears it and returns false.
inline bool clearExceptions(JNIEnv* env) {
    if (!env->ExceptionCheck()) return true;
    env->ExceptionDescribe();
    env->ExceptionClear();
    return false;
}

// ---------------------------------------------------------------------------------------------
// Byte buffers

// java.nio.ByteBuffer.position()I, looked up once per library. Null (with an exception pending)
// if the lookup fails; the class reference is a local reference and is released again.
inline jmethodID byteBufferPositionMethod(JNIEnv* env) {
    // Two decode threads may get here at once; the initialisation of a function-local static
    // is executed once (C++11). A failed lookup is not kept, so that it is retried.
    static const jmethodID lookedUp = [] (JNIEnv* env) -> jmethodID {
        jclass clazz = env->FindClass("java/nio/ByteBuffer");
        if (clazz == nullptr) return static_cast<jmethodID>(nullptr);
        jmethodID method = env->GetMethodID(clazz, "position", "()I");
        env->DeleteLocalRef(clazz);
        return method;
    }(env);
    if (lookedUp != nullptr) return lookedUp;
    jclass clazz = env->FindClass("java/nio/ByteBuffer");
    if (clazz == nullptr) return nullptr;
    jmethodID method = env->GetMethodID(clazz, "position", "()I");
    env->DeleteLocalRef(clazz);
    return method;
}

// Base address of a direct buffer honouring its current position, or nullptr unless the buffer
// is direct (heap buffers have no address) and holds `size` bytes behind its position.
inline const uint8_t* directBufferBytes(JNIEnv* env, jobject buffer, jint size, jmethodID positionMethod) {
    const uint8_t* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (base == nullptr || positionMethod == nullptr || size < 0) return nullptr;
    const jint position = env->CallIntMethod(buffer, positionMethod);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (capacity < 0 || position < 0 || static_cast<jlong>(position) + size > capacity) return nullptr;
    return base + position;
}

// Packet bytes for the *SendPacket entry points. Returns false unless `data` is a direct buffer
// holding `size` bytes behind its position; an empty packet needs no buffer.
inline bool packetBytes(JNIEnv* env, jobject data, jint size, const uint8_t** outBytes) {
    *outBytes = nullptr;
    if (size < 0) return false;
    if (size == 0) return true;
    if (data == nullptr) return false;
    *outBytes = directBufferBytes(env, data, size, byteBufferPositionMethod(env));
    return *outBytes != nullptr;
}

}  // namespace ffmedia3::jni
