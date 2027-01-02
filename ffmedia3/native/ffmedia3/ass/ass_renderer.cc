#include "ass_renderer.h"

#include <algorithm>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <climits>
#include <limits>
#include <mutex>
#include <stdexcept>

#include <ass/ass.h>

#include "ass_font_provider.h"

#if defined(__ANDROID__)
#include <android/log.h>
#endif

namespace ffmedia3 {
namespace {

bool containsAnimationTag(const char* text) {
    static const char* tags[] = {"\\t(", "\\move(", "\\k", "\\K", "\\kf", "\\ko", "\\fad(", "\\fade(", "\\clip(", "\\iclip("};
    for (const char* tag : tags) {
        if (strstr(text, tag) != nullptr) return true;
    }
    return false;
}

// Event times are reported in microseconds; libass stores them in milliseconds. Both bounds
// keep a corrupt script (hours of "9999:99:99.99", a 1 ms animation step over an endless event)
// from overflowing the multiplication or allocating unbounded memory.
constexpr int64_t kMaxEventTimeMs = (std::numeric_limits<int64_t>::max)() / 1000;
constexpr size_t kMaxAnimationSamplesPerEvent = 2000;
constexpr size_t kMaxEventTimes = 100000;
// Largest canvas edge, and largest canvas in pixels. The pixel cap is what bounds the peak
// memory of a render — the compositing buffer, the output image and (on Android) the Bitmap
// each hold width * height * 4 bytes, ~768 MB in total for an 8192 x 8192 request. The cap
// keeps every sane canvas (1920-wide as the Java default asks, any 4K shape) and refuses the
// extremes a misconfigured or hostile caller could ask for.
constexpr int kMaxFrameSize = 8192;
constexpr int64_t kMaxFramePixels = int64_t{4096} * 4096;

// libass levels: 0 fatal, 1 error, 2 warning, 4 info, >= 5 verbose/debug.
void onLibassMessage(int level, const char* format, va_list args, void*) {
    // Font selection chatter is only interesting while debugging.
    if (level >= 4 && getenv("FFMEDIA3_ASS_VERBOSE") == nullptr) return;
    char text[1024];
    vsnprintf(text, sizeof(text), format, args);
#if defined(__ANDROID__)
    __android_log_print(level <= 1 ? ANDROID_LOG_ERROR : ANDROID_LOG_DEBUG, "FFMedia3Ass", "%s", text);
#else
    fprintf(stderr, "[libass] %s\n", text);
#endif
}

}  // namespace

AssLibrary::AssLibrary() {
    library_ = ass_library_init();
    if (library_ == nullptr) throw std::runtime_error("ass_library_init failed");
    ass_set_message_cb(library_, onLibassMessage, nullptr);
}

std::shared_ptr<AssLibrary> AssLibrary::create() { return std::shared_ptr<AssLibrary>(new AssLibrary()); }

std::mutex& AssLibrary::mutex() {
    // Never destroyed: tracks are released by their Java owners, and one released during static
    // destruction (after this mutex would be gone) must still find it alive.
    static std::mutex* mutex = new std::mutex();
    return *mutex;
}

AssLibrary::~AssLibrary() {
    if (library_ != nullptr) ass_library_done(library_);
}

AssTrack::AssTrack(const std::string& script, const AssFontConfig& fonts) : AssTrack(script, fonts, AssLibrary::create()) {}

AssTrack::AssTrack(const std::string& script, const AssFontConfig& fonts, std::shared_ptr<AssLibrary> library)
    : library_(std::move(library)), fontConfig_(fonts) {
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());

    // ass_read_memory takes ownership of a modifiable copy of the script.
    std::vector<char> buffer(script.begin(), script.end());
    buffer.push_back('\0');
    track_ = ass_read_memory(library_->handle(), buffer.data(), buffer.size(), nullptr);
    if (track_ == nullptr) throw std::runtime_error("libass could not parse the script");

    if (!createRenderer(fonts)) {
        ass_free_track(track_);
        track_ = nullptr;
        throw std::runtime_error("ass_renderer_init failed");
    }
}

bool AssTrack::createRenderer(const AssFontConfig& fonts) {
    // Called with AssLibrary::mutex() held.
    if (renderer_ != nullptr) {
        if (fontProvider_ != nullptr) ff_release_system_fonts(fontProvider_);
        fontProvider_ = nullptr;
        ass_renderer_done(renderer_);
        renderer_ = nullptr;
    }
    frameWidth_ = 0;
    frameHeight_ = 0;
    renderer_ = ass_renderer_init(library_->handle());
    if (renderer_ == nullptr) return false;
    // Register the device fonts. Without them only fonts embedded in the media file work.
    // (The embedded fonts of the library are read by libass at this point.)
    std::vector<const char*> directories;
    for (const std::string& directory : fonts.directories) directories.push_back(directory.c_str());
    ff_font_provider_config config;
    config.directories = directories.empty() ? nullptr : directories.data();
    config.directory_count = static_cast<int>(directories.size());
    config.language_tag = fonts.languageTag.c_str();
    fontProvider_ = ff_configure_system_fonts(renderer_, &config);
    if (fontProvider_ == nullptr) {
        ass_set_fonts(renderer_, nullptr, "sans-serif", ASS_FONTPROVIDER_NONE, nullptr, /*update=*/0);
    }
    return true;
}

bool AssTrack::addFont(const std::string& name, const uint8_t* data, size_t size) {
    if (data == nullptr || size == 0 || size > static_cast<size_t>(INT32_MAX)) return false;
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    // libass 0.17 copies the font bytes into the library (ass_library_done releases them), so
    // the caller's buffer is only needed for the call. A font registered under a name that
    // already exists replaces the earlier one.
    ass_add_font(library_->handle(), name.c_str(), reinterpret_cast<const char*>(data), static_cast<int>(size));
    // The font selector reads the library's fonts when it is created; a renderer that already
    // exists does not see the new font until it is created again. That happens before the next
    // rendering, once for every font added in between.
    rendererDirty_ = true;
    return true;
}

AssTrack::~AssTrack() {
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    if (renderer_ != nullptr && fontProvider_ != nullptr) ff_release_system_fonts(fontProvider_);
    fontProvider_ = nullptr;
    if (renderer_ != nullptr) ass_renderer_done(renderer_);
    if (track_ != nullptr) ass_free_track(track_);
}

int AssTrack::appendEvent(const std::string& chunk, int64_t timeUs, int64_t durationUs) {
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    if (track_ == nullptr || chunk.empty() || timeUs < 0 || durationUs < 0) return -1;
    std::vector<char> buffer(chunk.begin(), chunk.end());
    buffer.push_back('\0');
    // libass reads the event format for the fields after `ReadOrder,Layer` and takes the times
    // from the arguments; it drops the event when a packet with the same ReadOrder is already in.
    ass_process_chunk(track_, buffer.data(), static_cast<int>(chunk.size()), timeUs / 1000,
                      durationUs / 1000);
    return 0;
}

int AssTrack::eventCount() const {
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    return track_ != nullptr ? track_->n_events : 0;
}

std::vector<int64_t> AssTrack::eventTimes(int64_t animationStepUs) const {
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    std::vector<int64_t> times;
    if (track_ == nullptr) return times;
    for (int i = 0; i < track_->n_events; i++) {
        const ASS_Event& event = track_->events[i];
        // Reject what cannot be represented, before multiplying by 1000.
        if (event.Start < 0 || event.Start > kMaxEventTimeMs || event.Duration < 0 ||
            event.Duration > kMaxEventTimeMs - event.Start) {
            continue;
        }
        const int64_t startUs = event.Start * 1000LL;
        const int64_t endUs = (event.Start + event.Duration) * 1000LL;
        if (endUs <= startUs) continue;
        times.push_back(startUs);
        times.push_back(endUs);
        if (event.Text != nullptr && animationStepUs > 0 && containsAnimationTag(event.Text)) {
            // At most kMaxAnimationSamplesPerEvent intermediate steps per event: a longer event
            // is sampled more coarsely instead of allocating one entry per step.
            const int64_t durationUs = endUs - startUs;
            const int64_t maxSamples = static_cast<int64_t>(kMaxAnimationSamplesPerEvent);
            int64_t stepUs = std::max(animationStepUs, (durationUs + maxSamples - 1) / maxSamples);
            for (int64_t t = startUs + stepUs; t < endUs && times.size() < kMaxEventTimes; t += stepUs) {
                times.push_back(t);
            }
        }
        if (times.size() >= kMaxEventTimes) break;
    }
    std::sort(times.begin(), times.end());
    times.erase(std::unique(times.begin(), times.end()), times.end());
    return times;
}

bool AssTrack::render(int64_t timeUs, int frameWidth, int frameHeight, int64_t* bounds, RgbaImage* out,
                      bool* unchanged) {
    if (unchanged != nullptr) *unchanged = false;
    if (track_ == nullptr || out == nullptr || bounds == nullptr) return false;
    // Before anything else: createRenderer() must run with the library lock held (see its
    // contract), and rendererDirty_ is written by addFont() under the same lock — checking it
    // before taking the lock would race with a font registered on the loading thread.
    std::lock_guard<std::mutex> guard(AssLibrary::mutex());
    if (rendererDirty_ || renderer_ == nullptr) {
        // (A renderer that could not be made is tried again at every rendering.)
        rendererDirty_ = false;
        if (!createRenderer(fontConfig_)) return false;
    }
    if (frameWidth <= 0 || frameHeight <= 0 || frameWidth > kMaxFrameSize || frameHeight > kMaxFrameSize) return false;
    if (static_cast<int64_t>(frameWidth) * frameHeight > kMaxFramePixels) return false;
    if (frameWidth_ != frameWidth || frameHeight_ != frameHeight) {
        ass_set_frame_size(renderer_, frameWidth, frameHeight);
        ass_set_storage_size(renderer_, frameWidth, frameHeight);
        frameWidth_ = frameWidth;
        frameHeight_ = frameHeight;
    }
    // change: 0 identical to the previous frame, 1 other positions, 2 other content.
    int change = 0;
    ASS_Image* images = ass_render_frame(renderer_, track_, timeUs / 1000, &change);
    if (images == nullptr) return false;

    // Bounding box of all parts.
    int minX = frameWidth;
    int minY = frameHeight;
    int maxX = 0;
    int maxY = 0;
    for (ASS_Image* image = images; image != nullptr; image = image->next) {
        if (image->w <= 0 || image->h <= 0 || image->bitmap == nullptr) continue;
        minX = std::min(minX, image->dst_x);
        minY = std::min(minY, image->dst_y);
        maxX = std::max(maxX, image->dst_x + image->w);
        maxY = std::max(maxY, image->dst_y + image->h);
    }
    if (maxX <= minX || maxY <= minY) return false;
    minX = std::max(minX, 0);
    minY = std::max(minY, 0);
    maxX = std::min(maxX, frameWidth);
    maxY = std::min(maxY, frameHeight);
    const int width = maxX - minX;
    const int height = maxY - minY;
    if (width <= 0 || height <= 0) return false;

    // "Unchanged" is only reported for a picture that is visible: libass also calls a frame
    // identical to the previous one when both hold parts that cover no pixel, and a caller that
    // keeps the bitmap of the previous picture would show it although nothing is on screen.
    if (unchanged != nullptr && change == 0) {
        *unchanged = true;
        bounds[0] = minX;
        bounds[1] = minY;
        bounds[2] = width;
        bounds[3] = height;
        return true;
    }

    // Composite with straight alpha; libass guarantees the images do not overlap.
    std::vector<uint32_t> straight(static_cast<size_t>(width) * height, 0);
    for (ASS_Image* image = images; image != nullptr; image = image->next) {
        if (image->w <= 0 || image->h <= 0 || image->bitmap == nullptr) continue;
        // Colours are 0xRRGGBBAA with an inverted alpha byte (0 = opaque), as consumed by mpv.
        const uint32_t color = image->color;
        const float r = ((color >> 24) & 0xff) / 255.0f;
        const float g = ((color >> 16) & 0xff) / 255.0f;
        const float b = ((color >> 8) & 0xff) / 255.0f;
        const float colorAlpha = (0xff - (color & 0xff)) / 255.0f;
        for (int y = 0; y < image->h; y++) {
            const int dstY = image->dst_y + y - minY;
            if (dstY < 0 || dstY >= height) continue;
            const uint8_t* srcRow = image->bitmap + static_cast<ptrdiff_t>(y) * image->stride;
            uint32_t* dstRow = straight.data() + static_cast<size_t>(dstY) * width;
            for (int x = 0; x < image->w; x++) {
                const int dstX = image->dst_x + x - minX;
                if (dstX < 0 || dstX >= width) continue;
                const float srcAlpha = (srcRow[x] / 255.0f) * colorAlpha;
                if (srcAlpha <= 0.0f) continue;
                const uint32_t dst = dstRow[dstX];
                const float dstAlpha = (dst >> 24) / 255.0f;
                const float dstR = ((dst >> 16) & 0xff) / 255.0f;
                const float dstG = ((dst >> 8) & 0xff) / 255.0f;
                const float dstB = (dst & 0xff) / 255.0f;
                const float outAlpha = srcAlpha + dstAlpha * (1.0f - srcAlpha);
                if (outAlpha <= 0.0f) continue;
                const float outR = (r * srcAlpha + dstR * dstAlpha * (1.0f - srcAlpha)) / outAlpha;
                const float outG = (g * srcAlpha + dstG * dstAlpha * (1.0f - srcAlpha)) / outAlpha;
                const float outB = (b * srcAlpha + dstB * dstAlpha * (1.0f - srcAlpha)) / outAlpha;
                const uint32_t a8 = std::min(255, static_cast<int>(std::lround(outAlpha * 255.0f)));
                dstRow[dstX] = (a8 << 24) | (std::min(255, static_cast<int>(std::lround(outR * 255.0f))) << 16) |
                              (std::min(255, static_cast<int>(std::lround(outG * 255.0f))) << 8) |
                              std::min(255, static_cast<int>(std::lround(outB * 255.0f)));
            }
        }
    }

    // Android bitmaps store premultiplied RGBA.
    out->width = width;
    out->height = height;
    out->pixels.resize(static_cast<size_t>(width) * height * 4);
    for (size_t i = 0; i < straight.size(); i++) {
        const uint32_t c = straight[i];
        const uint32_t a = (c >> 24) & 0xff;
        out->pixels[i * 4 + 0] = static_cast<uint8_t>(((c >> 16) & 0xff) * a / 255);
        out->pixels[i * 4 + 1] = static_cast<uint8_t>(((c >> 8) & 0xff) * a / 255);
        out->pixels[i * 4 + 2] = static_cast<uint8_t>((c & 0xff) * a / 255);
        out->pixels[i * 4 + 3] = static_cast<uint8_t>(a);
    }
    bounds[0] = minX;
    bounds[1] = minY;
    bounds[2] = width;
    bounds[3] = height;
    return true;
}

}  // namespace ffmedia3
