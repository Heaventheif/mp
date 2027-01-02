// Character coverage of a font, parsed from its cmap table (OpenType / TrueType).
//
// libass asks for every glyph it cannot find whether another font has it, so coverage is kept
// as a sorted list of inclusive code point ranges instead of asking FreeType per glyph. The
// parser reads the raw cmap table of a font file; fonts are untrusted input (they come from the
// device or from the media file), so every read is bounds-checked against the table length.
//
// This module has no dependencies and is verified with CBMC (verify/cmap_harness.c): for any
// byte sequence of any length, all table reads stay inside the table, and the resulting ranges
// are sorted, non-overlapping and within Unicode.
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ff_range {
    uint32_t start;
    uint32_t end;  // inclusive
} ff_range;

// Grows a sorted list of ranges; `failed` is set when memory ran out (the list stays valid).
typedef struct ff_cmap_builder {
    ff_range* ranges;
    size_t count;
    size_t capacity;
    int failed;
} ff_cmap_builder;

// Adds an inclusive range, merging it with the previous one when adjacent or overlapping.
void ff_cmap_builder_add(ff_cmap_builder* b, uint32_t start, uint32_t end);

// Parses the cmap table `t` (`.notdef` glyph id 0 means "not covered") into `b`. Silently
// ignores malformed data: the result is then a subset of the font's real coverage.
void ff_cmap_parse(const unsigned char* t, size_t len, ff_cmap_builder* b);

// Binary search in a list built with ff_cmap_builder_add().
int ff_cmap_ranges_contain(const ff_range* ranges, size_t count, uint32_t code);

#ifdef __cplusplus
}
#endif
