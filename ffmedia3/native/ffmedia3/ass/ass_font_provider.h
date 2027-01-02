// System font provider for libass.
//
// libass has no usable system font provider on Android (fontconfig, CoreText and DirectWrite
// are unavailable), so without help it can only use fonts embedded in the media file. This
// module feeds libass the fonts installed on the device through libass' font-provider API.
//
// Design notes:
//  * Every scalable face in the configured directories is indexed once per process (file name,
//    face index, family/full names, weight, style). Files are read through a seekable FreeType
//    stream, so only the small tables that are needed are ever read; font data is never kept
//    in memory by the index.
//  * Glyph coverage is cached per face as a sorted list of Unicode ranges parsed from the
//    font's cmap. libass asks about every candidate font of a family for every glyph it does
//    not find, so these lookups must not touch the file again.
//  * libass only consults the *default* provider for name substitution and fallback families,
//    and the default provider cannot be customised. Instead, every face is registered several
//    times: once under its real family names (plus the generic sans names), and once per
//    generic category (serif, monospace, cursive) under that category's alias names, in an
//    order that puts the category's own fonts first. A request for an unknown family falls
//    back to libass' default family (the sans family), whose entries cover all fonts, which
//    gives per-glyph script fallback: Latin text resolves to the default sans font, CJK text
//    to the CJK font preferred for the device language, and so on.
#pragma once

#include <ass/ass.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ff_font_provider_config {
    // Directories scanned for fonts (non-recursively one level deep). Missing ones are skipped.
    const char* const* directories;
    int directory_count;
    // BCP-47 language tag such as "zh-Hans-CN" deciding which script variants come first in
    // the fallback order (mainly the CJK faces of Noto Sans CJK). May be NULL.
    const char* language_tag;
} ff_font_provider_config;

// Builds the font index for `config` if it does not exist yet. Optional; the index is also
// built on demand by ff_configure_system_fonts(). Safe to call from any thread.
void ff_font_index_warm_up(const ff_font_provider_config* config);

// Configures font lookup of `renderer` for the fonts found in `config`: selects the default
// family and font, then registers the provider. Must be called before the first render and
// before any other ass_set_fonts() call on the renderer (libass discards custom providers
// when its font selector is re-created).
// Returns an opaque handle when fonts were registered, or NULL when no usable font was found
// (the renderer then still works with fonts embedded in the media file).
void* ff_configure_system_fonts(ASS_Renderer* renderer, const ff_font_provider_config* config);

// Releases a handle returned by ff_configure_system_fonts(). libass does not free custom
// providers itself; call this before ass_renderer_done() and do not use the handle after.
void ff_release_system_fonts(void* handle);

#ifdef __cplusplus
}
#endif
