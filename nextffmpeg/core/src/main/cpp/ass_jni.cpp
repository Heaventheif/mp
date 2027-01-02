#include "jni_util.h"

#include <android/bitmap.h>
#include <ass/ass.h>

#include <algorithm>
#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

namespace {

using namespace nextffmpeg;

constexpr int kCanvasWidth = 1280;
constexpr int kCanvasHeight = 720;
constexpr size_t kMaxFontBytes = 32 * 1024 * 1024;
constexpr size_t kMaxTotalFontBytes = 64 * 1024 * 1024;
constexpr int kMaxFontFiles = 128;
constexpr jsize kMaxDialogueBytes = 16 * 1024 * 1024;

struct AssContext {
    ASS_Library* library = nullptr;
    ASS_Renderer* renderer = nullptr;
    ASS_Track* track = nullptr;

    // Frame size the renderer was last configured with.
    int frameWidth = 0;
    int frameHeight = 0;
    // The last bitmap handed to Kotlin. libass reports whether the image
    // changed; for an unchanged frame the same object is returned again so the
    // renderer keeps the cues that are already on screen instead of
    // allocating a new bitmap for every render call.
    jobject cachedBitmap = nullptr;
    int cachedLeft = 0;
    int cachedTop = 0;
    int cachedRight = 0;
    int cachedBottom = 0;

    // Needs a JNIEnv, so it is called from nativeAssRelease and when a new
    // bitmap replaces this one.
    void ReleaseBitmap(JNIEnv* env) {
        if (cachedBitmap != nullptr) {
            env->DeleteGlobalRef(cachedBitmap);
            cachedBitmap = nullptr;
        }
    }

    ~AssContext() {
        if (track != nullptr) ass_free_track(track);
        if (renderer != nullptr) ass_renderer_done(renderer);
        if (library != nullptr) ass_library_done(library);
    }
};

void AssLog(int level, const char* format, va_list args, void*) {
    if (level <= 2) __android_log_vprint(ANDROID_LOG_WARN, "NextFFmpeg/libass", format, args);
}

bool AddMemoryFont(ASS_Library* library, const void* data, size_t size, const char* name) {
    if (library == nullptr || data == nullptr || size == 0 || size > kMaxFontBytes) return false;
    ass_add_font(library, name, static_cast<const char*>(data), static_cast<int>(size));
    return true;
}

// Loads a font file into libass memory fonts. Fontconfig is not part of the
// build, so system fonts and script fonts are both supplied this way.
bool AddFontFile(ASS_Library* library, const std::string& path, size_t* totalBytes, int* fontCount) {
    if (*fontCount >= kMaxFontFiles) return false;
    const size_t slash = path.find_last_of('/');
    const std::string name = slash == std::string::npos ? path : path.substr(slash + 1);
    const size_t lowerDot = name.find_last_of('.');
    if (lowerDot == std::string::npos) return false;
    std::string extension = name.substr(lowerDot);
    std::transform(extension.begin(), extension.end(), extension.begin(), [](unsigned char c) { return std::tolower(c); });
    if (extension != ".ttf" && extension != ".otf" && extension != ".ttc") return false;

    std::ifstream file(path, std::ios::binary | std::ios::ate);
    if (!file) return false;
    const std::streamoff length = file.tellg();
    if (length <= 0 || static_cast<size_t>(length) > kMaxFontBytes ||
        *totalBytes + static_cast<size_t>(length) > kMaxTotalFontBytes) {
        return false;
    }
    file.seekg(0, std::ios::beg);
    std::vector<char> bytes(static_cast<size_t>(length));
    if (!file.read(bytes.data(), length)) return false;
    ass_add_font(library, name.c_str(), bytes.data(), static_cast<int>(bytes.size()));
    *totalBytes += bytes.size();
    (*fontCount)++;
    return true;
}

// Android ARGB_8888 pixels are RGBA with premultiplied alpha. libass gives an
// 8-bit coverage mask and a 0xRRGGBBAA colour where the low byte is opacity.
void BlendPixel(uint8_t* pixel, int red, int green, int blue, int alpha) {
    const int inverse = 255 - alpha;
    pixel[0] = static_cast<uint8_t>((red * alpha + pixel[0] * inverse + 127) / 255);
    pixel[1] = static_cast<uint8_t>((green * alpha + pixel[1] * inverse + 127) / 255);
    pixel[2] = static_cast<uint8_t>((blue * alpha + pixel[2] * inverse + 127) / 255);
    pixel[3] = static_cast<uint8_t>(alpha + (pixel[3] * inverse + 127) / 255);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssCreate(
    JNIEnv* env,
    jobject,
    jbyteArray header,
    jobjectArray fonts,
    jobjectArray fontPaths) {
    auto context = std::make_unique<AssContext>();
    context->library = ass_library_init();
    if (context->library == nullptr) return 0;
    ass_set_message_cb(context->library, AssLog, nullptr);
    ass_set_extract_fonts(context->library, 1);

    const std::vector<uint8_t> headerBytes = JByteArrayToVector(env, header);
    if (headerBytes.size() > kMaxFontBytes) return 0;

    size_t totalFontBytes = 0;
    int fontCount = 0;
    if (fonts != nullptr) {
        const jsize count = env->GetArrayLength(fonts);
        if (count > 64) return 0;
        for (jsize i = 0; i < count; ++i) {
            auto font = static_cast<jbyteArray>(env->GetObjectArrayElement(fonts, i));
            if (font == nullptr || env->ExceptionCheck()) {
                if (env->ExceptionCheck()) env->ExceptionClear();
                if (font != nullptr) env->DeleteLocalRef(font);
                continue;
            }
            const jsize size = env->GetArrayLength(font);
            if (size > 0 && static_cast<size_t>(size) <= kMaxFontBytes &&
                totalFontBytes + static_cast<size_t>(size) <= kMaxTotalFontBytes) {
                std::vector<uint8_t> bytes(static_cast<size_t>(size));
                env->GetByteArrayRegion(font, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
                if (!env->ExceptionCheck()) {
                    // Pick the extension from the font signature so libass can
                    // read OpenType collections as well as TrueType files.
                    const char* extension = ".ttf";
                    if (bytes.size() >= 4) {
                        if (memcmp(bytes.data(), "OTTO", 4) == 0) extension = ".otf";
                        else if (memcmp(bytes.data(), "ttcf", 4) == 0) extension = ".ttc";
                    }
                    const std::string name = "embedded-" + std::to_string(fontCount) + extension;
                    if (AddMemoryFont(context->library, bytes.data(), bytes.size(), name.c_str())) {
                        totalFontBytes += bytes.size();
                        fontCount++;
                    }
                }
            }
            env->DeleteLocalRef(font);
        }
    }

    if (fontPaths != nullptr) {
        const jsize count = env->GetArrayLength(fontPaths);
        for (jsize i = 0; i < count && fontCount < kMaxFontFiles; ++i) {
            auto pathString = static_cast<jstring>(env->GetObjectArrayElement(fontPaths, i));
            if (pathString == nullptr) continue;
            const std::string path = JStringToString(env, pathString);
            env->DeleteLocalRef(pathString);
            AddFontFile(context->library, path, &totalFontBytes, &fontCount);
        }
    }

    context->renderer = ass_renderer_init(context->library);
    if (context->renderer == nullptr) return 0;
    context->track = ass_new_track(context->library);
    if (context->track == nullptr) return 0;

    ass_set_cache_limits(context->renderer, 1000, 32);
    ass_set_frame_size(context->renderer, kCanvasWidth, kCanvasHeight);
    ass_set_storage_size(context->renderer, kCanvasWidth, kCanvasHeight);
    context->frameWidth = kCanvasWidth;
    context->frameHeight = kCanvasHeight;
    ass_set_pixel_aspect(context->renderer, 1.0);
    // Fonts are provided through ass_add_font above. The "none" provider uses
    // those memory fonts; it does not scan the filesystem.
    ass_set_fonts(context->renderer, nullptr, "sans-serif", ASS_FONTPROVIDER_NONE, nullptr, 1);

    if (!headerBytes.empty()) {
        ass_process_codec_private(
            context->track,
            reinterpret_cast<char*>(const_cast<uint8_t*>(headerBytes.data())),
            static_cast<int>(headerBytes.size()));
    }
    return reinterpret_cast<jlong>(context.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssLoadScript(
    JNIEnv* env,
    jobject,
    jlong handle,
    jbyteArray script) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr || context->library == nullptr || script == nullptr) return JNI_FALSE;
    const jsize scriptSize = env->GetArrayLength(script);
    if (scriptSize <= 0 || static_cast<size_t>(scriptSize) > kMaxFontBytes * 2) return JNI_FALSE;
    std::vector<uint8_t> bytes = JByteArrayToVector(env, script);
    if (bytes.empty() || bytes.size() > kMaxFontBytes * 2) return JNI_FALSE;
    bytes.push_back(0);
    ASS_Track* replacement = ass_read_memory(
        context->library,
        reinterpret_cast<char*>(bytes.data()),
        static_cast<int>(bytes.size() - 1),
        nullptr);
    if (replacement == nullptr) {
        LOGE("libass could not parse the ASS/SSA script.");
        return JNI_FALSE;
    }
    if (context->track != nullptr) ass_free_track(context->track);
    context->track = replacement;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssGetEventTimes(JNIEnv* env, jobject, jlong handle) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr || context->track == nullptr) {
        return env->NewLongArray(0);
    }
    ASS_Track* track = context->track;
    const int count = track->n_events;
    std::vector<jlong> times;
    times.reserve(static_cast<size_t>(std::max(0, count)) * 2);
    for (int i = 0; i < count; ++i) {
        const ASS_Event& event = track->events[i];
        times.push_back(static_cast<jlong>(event.Start));
        times.push_back(static_cast<jlong>(event.Duration));
    }
    jlongArray result = env->NewLongArray(static_cast<jsize>(times.size()));
    if (result != nullptr && !times.empty()) {
        env->SetLongArrayRegion(result, 0, static_cast<jsize>(times.size()), times.data());
    }
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssProcessChunk(
    JNIEnv* env,
    jobject,
    jlong handle,
    jbyteArray dialogue,
    jlong timeMs,
    jlong durationMs) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr || context->track == nullptr || dialogue == nullptr) return JNI_FALSE;
    const jsize inputSize = env->GetArrayLength(dialogue);
    if (inputSize <= 0 || inputSize > kMaxDialogueBytes) return JNI_FALSE;
    std::vector<uint8_t> bytes = JByteArrayToVector(env, dialogue);
    if (bytes.empty() || bytes.size() > static_cast<size_t>(kMaxDialogueBytes)) return JNI_FALSE;
    bytes.push_back(0);
    // libass 0.17 returns void. Malformed lines are ignored by the parser and
    // simply produce no image on the following render call.
    ass_process_chunk(
        context->track,
        reinterpret_cast<char*>(bytes.data()),
        static_cast<int>(bytes.size() - 1),
        static_cast<long long>(timeMs),
        static_cast<long long>(durationMs));
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssRender(
    JNIEnv* env,
    jobject,
    jlong handle,
    jlong timeMs,
    jint width,
    jint height,
    jintArray bounds) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr || context->renderer == nullptr || context->track == nullptr ||
        bounds == nullptr || env->GetArrayLength(bounds) < 6) {
        return nullptr;
    }
    if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return nullptr;

    if (context->frameWidth != width || context->frameHeight != height) {
        ass_set_frame_size(context->renderer, width, height);
        ass_set_storage_size(context->renderer, width, height);
        context->frameWidth = width;
        context->frameHeight = height;
    }
    int changed = 0;
    ASS_Image* images = ass_render_frame(context->renderer, context->track, static_cast<long long>(timeMs), &changed);

    // Images that cross the canvas edge are clipped, not dropped. A line or
    // shadow that starts off screen must still show its visible part.
    auto clippedRect = [width, height](const ASS_Image* image, int* x0, int* y0, int* x1, int* y1) {
        if (image->w <= 0 || image->h <= 0 || image->bitmap == nullptr || image->stride < image->w) return false;
        const int64_t dstX = image->dst_x;
        const int64_t dstY = image->dst_y;
        const int64_t right = std::min<int64_t>(width, dstX + image->w);
        const int64_t bottom = std::min<int64_t>(height, dstY + image->h);
        *x0 = static_cast<int>(std::max<int64_t>(0, dstX));
        *y0 = static_cast<int>(std::max<int64_t>(0, dstY));
        *x1 = static_cast<int>(right);
        *y1 = static_cast<int>(bottom);
        return *x1 > *x0 && *y1 > *y0;
    };

    int left = width;
    int top = height;
    int right = 0;
    int bottom = 0;
    for (ASS_Image* image = images; image != nullptr; image = image->next) {
        int x0, y0, x1, y1;
        if (!clippedRect(image, &x0, &y0, &x1, &y1)) continue;
        left = std::min(left, x0);
        top = std::min(top, y0);
        right = std::max(right, x1);
        bottom = std::max(bottom, y1);
    }

    const jint info[6] = {left, top, right - left, bottom - top, width, height};
    env->SetIntArrayRegion(bounds, 0, 6, info);
    if (images == nullptr || right <= left || bottom <= top) {
        // The subtitle disappeared; the previous image must not come back.
        context->ReleaseBitmap(env);
        return nullptr;
    }
    if (changed == 0 && context->cachedBitmap != nullptr &&
        context->cachedLeft == left && context->cachedTop == top &&
        context->cachedRight == right && context->cachedBottom == bottom) {
        return env->NewLocalRef(context->cachedBitmap);
    }

    jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
    if (configClass == nullptr) {
        return nullptr;
    }
    jfieldID argbField = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    jobject config = argbField != nullptr ? env->GetStaticObjectField(configClass, argbField) : nullptr;
    env->DeleteLocalRef(configClass);
    if (config == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
    if (bitmapClass == nullptr) {
        env->DeleteLocalRef(config);
        return nullptr;
    }
    jmethodID createBitmap = env->GetStaticMethodID(
        bitmapClass, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    jobject bitmap = createBitmap != nullptr
        ? env->CallStaticObjectMethod(bitmapClass, createBitmap, right - left, bottom - top, config)
        : nullptr;
    env->DeleteLocalRef(config);
    env->DeleteLocalRef(bitmapClass);
    if (bitmap == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    AndroidBitmapInfo bitmapInfo{};
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &bitmapInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        bitmapInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        bitmapInfo.width != static_cast<uint32_t>(right - left) ||
        bitmapInfo.height != static_cast<uint32_t>(bottom - top) ||
        bitmapInfo.stride < static_cast<uint32_t>(right - left) * 4) {
        return nullptr;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr) {
        return nullptr;
    }
    memset(pixels, 0, static_cast<size_t>(bitmapInfo.stride) * bitmapInfo.height);

    for (ASS_Image* image = images; image != nullptr; image = image->next) {
        int x0, y0, x1, y1;
        if (!clippedRect(image, &x0, &y0, &x1, &y1)) continue;
        const int red = (image->color >> 24) & 0xFF;
        const int green = (image->color >> 16) & 0xFF;
        const int blue = (image->color >> 8) & 0xFF;
        const int opacity = image->color & 0xFF;
        for (int y = y0; y < y1; ++y) {
            auto* destinationRow = static_cast<uint8_t*>(pixels) +
                static_cast<size_t>(y - top) * bitmapInfo.stride +
                static_cast<size_t>(x0 - left) * 4;
            const uint8_t* maskRow = image->bitmap +
                static_cast<size_t>(y - image->dst_y) * image->stride;
            for (int x = x0; x < x1; ++x) {
                const int alpha = (maskRow[x - image->dst_x] * (255 - opacity) + 127) / 255;
                if (alpha > 0) {
                    BlendPixel(destinationRow + static_cast<size_t>(x - x0) * 4, red, green, blue, alpha);
                }
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);

    context->ReleaseBitmap(env);
    context->cachedBitmap = env->NewGlobalRef(bitmap);
    if (context->cachedBitmap == nullptr) {
        // Only the reuse of unchanged frames is lost; this frame is still valid.
        env->ExceptionClear();
    }
    context->cachedLeft = left;
    context->cachedTop = top;
    context->cachedRight = right;
    context->cachedBottom = bottom;
    return bitmap;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssFlushEvents(JNIEnv*, jobject, jlong handle) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr || context->track == nullptr) return;
    ass_flush_events(context->track);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeAssRelease(JNIEnv* env, jobject, jlong handle) {
    auto* context = reinterpret_cast<AssContext*>(handle);
    if (context == nullptr) return;
    context->ReleaseBitmap(env);
    delete context;
}

// Lets Kotlin check whether the loaded ASS library exports the renderer.
extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nextplayer_ffmpeg_FfmpegAssNative_nativeHasAss(JNIEnv*, jobject) {
    return JNI_TRUE;
}
