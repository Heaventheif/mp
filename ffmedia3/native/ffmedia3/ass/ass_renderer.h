// libass track management and rasterisation.
//
// libass renders a frame as a list of 8-bit alpha masks with a colour each (ASS_Image). This
// module composites them into one straight-alpha RGBA image covering their bounding box, which
// the Java side turns into a Media3 bitmap Cue positioned relative to the video frame.
#pragma once

#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "common/rgba_image.h"

#include <ass/ass.h>

namespace ffmedia3 {

// Where system fonts come from. libass has no font provider on Android, so the fonts
// installed on the device are fed to it by the native side (see ass_font_provider.c).
struct AssFontConfig {
    // Directories scanned for fonts (typically /system/fonts and friends, plus an
    // application-specific directory).
    std::vector<std::string> directories;
    // BCP-47 tag of the device language; decides which script variants (mainly the CJK
    // faces of Noto Sans CJK) are preferred when falling back to other fonts.
    std::string languageTag;
};

// A libass library: the font store every renderer created from it reads. One is made per
// playback session (the Java subtitle factory owns it) so that the fonts embedded in the files
// of a session are released with it instead of piling up for the life of the process.
class AssLibrary {
public:
    // Throws std::runtime_error when libass cannot initialise.
    static std::shared_ptr<AssLibrary> create();
    ~AssLibrary();

    AssLibrary(const AssLibrary&) = delete;
    AssLibrary& operator=(const AssLibrary&) = delete;

    ::ASS_Library* handle() const { return library_; }

    // Serialises every libass call made through this module. libass is not thread-safe: tracks
    // are driven from the playback thread while fonts arrive on a loading thread, and a
    // renderer reads the library's fonts while it renders.
    static std::mutex& mutex();

private:
    AssLibrary();

    ::ASS_Library* library_ = nullptr;
};

// A set of ASS/SSA events with their styles, plus a renderer for them.
class AssTrack {
public:
    // `script` is the "[Script Info]" / "[V4+ Styles]" header (it may also contain events).
    // Throws std::runtime_error when libass cannot parse the script. The track keeps `library`
    // alive; without one, the track owns a library of its own (host tests).
    explicit AssTrack(const std::string& script, const AssFontConfig& fonts);
    AssTrack(const std::string& script, const AssFontConfig& fonts, std::shared_ptr<AssLibrary> library);
    ~AssTrack();

    AssTrack(const AssTrack&) = delete;
    AssTrack& operator=(const AssTrack&) = delete;

    // Adds one event as containers carry it (FFmpeg's packet layout, which libass parses with the
    // track's event format from the third field on): `ReadOrder,Layer,` followed by the values of
    // the remaining fields (Style, Name, margins, Effect, Text). The times are those of the packet,
    // not of a `Dialogue:` line, so samples whose start is relative to the sample time arrive with
    // the right times. `durationUs` must not be negative. Returns 0 on success.
    int appendEvent(const std::string& chunk, int64_t timeUs, int64_t durationUs);

    // Registers a font embedded in the media file (Matroska attachments) with libass. libass
    // reads the embedded fonts when a renderer's font selector is created, so the renderer is
    // re-created when a font arrives after that; the font is matched by its internal names.
    // Returns false when the font could not be registered.
    bool addFont(const std::string& name, const uint8_t* data, size_t size);

    // Sorted, unique times (in microseconds) at which the rendered picture may change: event
    // starts/ends plus intermediate steps for animated effects.
    std::vector<int64_t> eventTimes(int64_t animationStepUs) const;

    int eventCount() const;

    // Renders the overlay shown at `timeUs` into a `frameWidth` x `frameHeight` canvas. Fills
    // `out` with the composited bitmap (premultiplied RGBA) and returns false when nothing is
    // visible. `bounds` receives {x, y, width, height} of the bitmap within the canvas.
    //
    // When `unchanged` is given and libass reports the picture identical to the one of the
    // previous render at the same canvas size, it is set to true, `out` and `bounds` are left
    // alone and true is returned: the caller can reuse the previous result instead of
    // compositing and allocating again (the subtitle is asked for at every player iteration).
    bool render(int64_t timeUs, int frameWidth, int frameHeight, int64_t* bounds, RgbaImage* out,
                bool* unchanged = nullptr);

private:
    ::ASS_Renderer* renderer_ = nullptr;
    // Set by addFont: libass's font selector reads the library's fonts when a renderer is
    // created, so the renderer is made again before the next rendering, once for all the fonts
    // that arrived (not once per font, which would index the system fonts again for each).
    bool rendererDirty_ = false;
    ::ASS_Track* track_ = nullptr;
    std::shared_ptr<AssLibrary> library_;
    void* fontProvider_ = nullptr;  // opaque handle from ass_font_provider.h
    int frameWidth_ = 0;
    int frameHeight_ = 0;
    // Font configuration the renderer was created with; a renderer is created again whenever a
    // font is added, because libass reads embedded fonts only at that point.
    AssFontConfig fontConfig_;

    // Creates the renderer and attaches the system fonts; frameWidth_/frameHeight_ are reset.
    // Returns false when libass could not create it (the previous renderer is gone then).
    bool createRenderer(const AssFontConfig& fonts);
};

}  // namespace ffmedia3
