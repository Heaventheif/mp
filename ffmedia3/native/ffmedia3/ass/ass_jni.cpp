// JNI bindings for io.ffmedia3.ass.internal.LibassNative.
#include <jni.h>

#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string>
#include <unordered_map>

#include <ass/ass.h>

#include "ass/ass_font_provider.h"
#include "ass/ass_renderer.h"
#include "common/jni_support.h"

#if defined(__ANDROID__)
#include <android/bitmap.h>
#endif

namespace {

constexpr const char* kNativeClass = "io/ffmedia3/ass/internal/LibassNative";
// How often animated effects are re-rendered when the caller asks for the default, and the
// bounds a caller's step (LibassConfig.animationStepMs * 1000) is accepted within: a step
// under 10 ms costs more re-renders than any effect needs, one over a second makes animations
// visibly jerky, and an unchecked value could overflow the event-time arithmetic.
constexpr int64_t kDefaultAnimationStepUs = 100000;
constexpr int64_t kMinAnimationStepUs = 10000;
constexpr int64_t kMaxAnimationStepUs = 1000000;
// Largest canvas handed to libass; the Java side asks for 1920 wide.
constexpr jint kMaxFrameSize = 8192;
// Names this library in the messages of exceptions translated from C++ ones.
constexpr const char* kLayer = "libass";

// The helpers every JNI shell needs (handles, exceptions, entry-point guards); see jni_support.h.
using ffmedia3::jni::bytesFromJava;
using ffmedia3::jni::guarded;
using ffmedia3::jni::handleToPointer;
using ffmedia3::jni::pointerToHandle;
using ffmedia3::jni::throwIllegalArgument;
using ffmedia3::jni::throwIllegalState;
using ffmedia3::jni::utf8FromJava;

// Resolves a track handle; throws IllegalStateException for 0 (released) and returns nullptr.
ffmedia3::AssTrack* checkedTrack(JNIEnv* env, jlong handle) {
    auto* track = handleToPointer<ffmedia3::AssTrack>(handle);
    if (track == nullptr) throwIllegalState(env, "Subtitle track handle is 0 (already released?)");
    return track;
}

jstring version(JNIEnv* env, jobject) {
    // ass_library_version() packs the version as 0xMMmmmmmmPP (major, minor, patch).
    const uint32_t version = static_cast<uint32_t>(ass_library_version());
    const std::string text = "libass " + std::to_string((version >> 24) & 0xff) + "." +
                             std::to_string((version >> 16) & 0xff) + "." + std::to_string(version & 0xffff);
    return env->NewStringUTF(text.c_str());
}

ffmedia3::AssFontConfig fontConfigFromJava(JNIEnv* env, jobjectArray directories, jstring languageTag) {
    ffmedia3::AssFontConfig config;
    if (directories != nullptr) {
        jsize count = env->GetArrayLength(directories);
        for (jsize i = 0; i < count; i++) {
            auto directory = static_cast<jstring>(env->GetObjectArrayElement(directories, i));
            std::string path = utf8FromJava(env, directory);
            env->DeleteLocalRef(directory);
            if (!path.empty()) config.directories.push_back(path);
        }
    }
    config.languageTag = utf8FromJava(env, languageTag);
    return config;
}

void prepare(JNIEnv* env, jobject, jobjectArray directories, jstring languageTag) {
    guarded<bool>(env, false, kLayer, [&] {
        ffmedia3::AssFontConfig fonts = fontConfigFromJava(env, directories, languageTag);
        std::vector<const char*> paths;
        for (const std::string& directory : fonts.directories) paths.push_back(directory.c_str());
        ff_font_provider_config config;
        config.directories = paths.empty() ? nullptr : paths.data();
        config.directory_count = static_cast<int>(paths.size());
        config.language_tag = fonts.languageTag.c_str();
        ff_font_index_warm_up(&config);
        return false;
    });
}

// A library handle points to a heap-allocated shared pointer; every track created from it holds
// a copy, so releasing the handle never frees a library a track still uses.
using LibraryRef = std::shared_ptr<ffmedia3::AssLibrary>;

jlong libraryCreate(JNIEnv* env, jobject) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        return pointerToHandle(new LibraryRef(ffmedia3::AssLibrary::create()));
    });
}

void libraryRelease(JNIEnv*, jobject, jlong handle) {
    auto* library = handleToPointer<LibraryRef>(handle);
    delete library;
}

// A second handle on the same library, for a decoder that must outlive the factory's handle
// (see LibassSubtitleDecoderFactory.release): every track is created from a handle that is
// alive, so a released factory handle can never be dereferenced.
jlong libraryRetain(JNIEnv* env, jobject, jlong handle) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        auto* library = handleToPointer<LibraryRef>(handle);
        if (library == nullptr || *library == nullptr) {
            throwIllegalState(env, "Subtitle library handle is 0 (already released?)");
            return 0LL;
        }
        return pointerToHandle(new LibraryRef(*library));
    });
}

jlong trackCreate(JNIEnv* env, jobject, jlong library, jstring script, jobjectArray directories, jstring languageTag) {
    return guarded<jlong>(env, 0, kLayer, [&]() -> jlong {
        auto* libraryHandle = handleToPointer<LibraryRef>(library);
        if (libraryHandle == nullptr || *libraryHandle == nullptr) {
            throwIllegalState(env, "Subtitle library handle is 0 (already released?)");
            return 0LL;
        }
        return pointerToHandle(new ffmedia3::AssTrack(utf8FromJava(env, script),
                                                     fontConfigFromJava(env, directories, languageTag),
                                                     *libraryHandle));
    });
}

jint trackAppendEvent(JNIEnv* env, jobject, jlong handle, jstring text, jlong timeUs, jlong durationUs) {
    return guarded<jint>(env, -1, kLayer, [&] {
        ffmedia3::AssTrack* track = checkedTrack(env, handle);
        return track != nullptr ? track->appendEvent(utf8FromJava(env, text), timeUs, durationUs) : -1;
    });
}

jboolean trackAddFont(JNIEnv* env, jobject, jlong handle, jstring name, jbyteArray data) {
    return guarded<jboolean>(env, JNI_FALSE, kLayer, [&]() -> jboolean {
        ffmedia3::AssTrack* track = checkedTrack(env, handle);
        if (track == nullptr) return JNI_FALSE;
        if (data == nullptr || env->GetArrayLength(data) == 0) {
            throwIllegalArgument(env, "Font data is empty");
            return JNI_FALSE;
        }
        std::vector<uint8_t> bytes = bytesFromJava(env, data);
        if (env->ExceptionCheck()) return JNI_FALSE;
        return track->addFont(utf8FromJava(env, name), bytes.data(), bytes.size()) ? JNI_TRUE : JNI_FALSE;
    });
}

#if defined(__ANDROID__)
// The bitmap of the last render of each track, by track handle. libass tells when a frame is
// identical to the previous one; the subtitle is asked for at every player iteration, so its
// bitmap is reused then instead of being composited and allocated again. Global references
// need a JNIEnv to be released, which is why the entries are dropped in trackRelease() rather
// than by a destructor that could run on a thread the JVM does not know.
struct LastRender {
    jobject bitmap = nullptr;  // a global reference
    jint bounds[4] = {0, 0, 0, 0};
    jint width = 0;
    jint height = 0;
};
std::mutex& renderCacheMutex() {
    static std::mutex* mutex = new std::mutex();
    return *mutex;
}
std::unordered_map<jlong, LastRender>& renderCache() {
    static std::unordered_map<jlong, LastRender>* cache = new std::unordered_map<jlong, LastRender>();
    return *cache;
}
void forgetRender(JNIEnv* env, jlong track) {
    std::lock_guard<std::mutex> guard(renderCacheMutex());
    auto& cache = renderCache();
    auto it = cache.find(track);
    if (it == cache.end()) return;
    if (it->second.bitmap != nullptr) env->DeleteGlobalRef(it->second.bitmap);
    cache.erase(it);
}
#endif

void trackRelease(JNIEnv* env, jobject, jlong handle) {
#if defined(__ANDROID__)
    forgetRender(env, handle);
#endif
    delete handleToPointer<ffmedia3::AssTrack>(handle);
}

jlongArray eventTimes(JNIEnv* env, jobject, jlong handle, jlong animationStepUs) {
    return guarded<jlongArray>(env, nullptr, kLayer, [&]() -> jlongArray {
        ffmedia3::AssTrack* track = checkedTrack(env, handle);
        if (track == nullptr) return nullptr;
        // How often animated effects (\t, \move, karaoke) are re-rendered, from
        // LibassConfig.animationStepMs. Values outside a sane range fall back to the default.
        const int64_t stepUs = animationStepUs >= kMinAnimationStepUs && animationStepUs <= kMaxAnimationStepUs
                                   ? animationStepUs
                                   : kDefaultAnimationStepUs;
        std::vector<int64_t> times = track->eventTimes(stepUs);
        if (times.size() > static_cast<size_t>(INT32_MAX) / static_cast<size_t>(sizeof(int64_t))) return nullptr;
        jlongArray array = env->NewLongArray(static_cast<jsize>(times.size()));
        if (array == nullptr) return nullptr;
        if (!times.empty()) {
            env->SetLongArrayRegion(array, 0, static_cast<jsize>(times.size()),
                                    reinterpret_cast<const jlong*>(times.data()));
            if (env->ExceptionCheck()) return nullptr;
        }
        return array;
    });
}

jobject render(JNIEnv* env, jobject, jlong handle, jlong timeUs, jint frameWidth, jint frameHeight, jintArray out) {
    return guarded<jobject>(env, nullptr, kLayer, [&]() -> jobject {
        ffmedia3::AssTrack* track = checkedTrack(env, handle);
        if (track == nullptr) return nullptr;
        if (out == nullptr || env->GetArrayLength(out) < 4) {
            throwIllegalState(env, "Bounds array is too small (4 values required)");
            return nullptr;
        }
        if (frameWidth <= 0 || frameHeight <= 0 || frameWidth > kMaxFrameSize || frameHeight > kMaxFrameSize) {
            throwIllegalArgument(env, "Subtitle canvas size " + std::to_string(frameWidth) + "x" +
                                          std::to_string(frameHeight) + " is out of range");
            return nullptr;
        }
        int64_t bounds[4] = {0, 0, 0, 0};
        ffmedia3::RgbaImage image;
        bool unchanged = false;
        if (!track->render(timeUs, frameWidth, frameHeight, bounds, &image, &unchanged)) {
#if defined(__ANDROID__)
            // Nothing is visible now. The bitmap of the previous picture must not be served for
            // this one, and it is of no use until a picture is shown again.
            forgetRender(env, handle);
#endif
            return nullptr;
        }
#if defined(__ANDROID__)
        jobject bitmap = nullptr;
        if (unchanged) {
            std::lock_guard<std::mutex> guard(renderCacheMutex());
            auto it = renderCache().find(handle);
            if (it != renderCache().end() && it->second.bitmap != nullptr && it->second.width == frameWidth &&
                it->second.height == frameHeight) {
                bitmap = env->NewLocalRef(it->second.bitmap);
                for (int i = 0; i < 4; i++) bounds[i] = it->second.bounds[i];
            }
            if (env->ExceptionCheck()) return nullptr;  // NewLocalRef failed (out of memory)
        }
        if (bitmap == nullptr) {
            if (unchanged) {
                // Identical to an earlier render whose bitmap is not at hand any more (none was
                // kept for this canvas size): render it for real this time.
                if (!track->render(timeUs, frameWidth, frameHeight, bounds, &image)) {
                    forgetRender(env, handle);
                    return nullptr;
                }
            }
            bitmap = ffmedia3::jni::bitmapFromImage(env, image);
            if (bitmap == nullptr) {
                // The bitmap could not be made (out of memory, typically; an exception is
                // pending then). The entry of an earlier picture must not stand in for this one.
                forgetRender(env, handle);
                return nullptr;
            }
            jobject shared = env->NewGlobalRef(bitmap);
            if (env->ExceptionCheck() || shared == nullptr) {
                // With a pending exception no further JNI function may be called (CheckJNI
                // aborts on it); DeleteGlobalRef is the one that is allowed.
                forgetRender(env, handle);
                return nullptr;
            }
            std::lock_guard<std::mutex> guard(renderCacheMutex());
            LastRender& last = renderCache()[handle];
            if (last.bitmap != nullptr) env->DeleteGlobalRef(last.bitmap);
            last.bitmap = shared;
            for (int i = 0; i < 4; i++) last.bounds[i] = static_cast<jint>(bounds[i]);
            last.width = frameWidth;
            last.height = frameHeight;
        }
#else
        // Host builds have no android.graphics.Bitmap; the host tests exercise AssTrack directly.
        (void) unchanged;
#endif
        // The bounds go with the bitmap: a caller that gets null must not see stale values.
        jint outValues[4] = {static_cast<jint>(bounds[0]), static_cast<jint>(bounds[1]),
                             static_cast<jint>(bounds[2]), static_cast<jint>(bounds[3])};
        env->SetIntArrayRegion(out, 0, 4, outValues);
        if (env->ExceptionCheck()) return nullptr;
#if defined(__ANDROID__)
        return bitmap;
#else
        return nullptr;
#endif
    });
}

const JNINativeMethod kMethods[] = {
    {"version", "()Ljava/lang/String;", reinterpret_cast<void*>(version)},
    {"prepare", "([Ljava/lang/String;Ljava/lang/String;)V", reinterpret_cast<void*>(prepare)},
    {"libraryCreate", "()J", reinterpret_cast<void*>(libraryCreate)},
    {"libraryRelease", "(J)V", reinterpret_cast<void*>(libraryRelease)},
    {"libraryRetain", "(J)J", reinterpret_cast<void*>(libraryRetain)},
    {"trackCreate", "(JLjava/lang/String;[Ljava/lang/String;Ljava/lang/String;)J", reinterpret_cast<void*>(trackCreate)},
    {"trackAppendEvent", "(JLjava/lang/String;JJ)I", reinterpret_cast<void*>(trackAppendEvent)},
    {"trackAddFont", "(JLjava/lang/String;[B)Z", reinterpret_cast<void*>(trackAddFont)},
    {"trackRelease", "(J)V", reinterpret_cast<void*>(trackRelease)},
    {"eventTimes", "(JJ)[J", reinterpret_cast<void*>(eventTimes)},
    {"render", "(JJII[I)Landroid/graphics/Bitmap;", reinterpret_cast<void*>(render)},
};

}  // namespace

// The only exported symbol (jni_exports.map): like every JNI library, this one is found by the
// loader through this entry point, so it must keep C linkage and default visibility however
// jni.h declares it.
extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass clazz = env->FindClass(kNativeClass);
    if (clazz == nullptr) return JNI_ERR;
    if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != 0) return JNI_ERR;
    env->DeleteLocalRef(clazz);
    return JNI_VERSION_1_6;
}
