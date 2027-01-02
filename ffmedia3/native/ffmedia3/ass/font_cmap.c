#include "font_cmap.h"

#include <stdlib.h>

/* Initial number of ranges; the list doubles when full. The proof harnesses use a smaller value
   to exercise the growth path cheaply. */
#ifndef FF_CMAP_INITIAL_CAPACITY
#define FF_CMAP_INITIAL_CAPACITY 256
#endif

/* Makes room for one more range. Returns 0 when memory ran out. */
static int ff_cmap_builder_reserve(ff_cmap_builder* b) {
    if (b->count < b->capacity) return 1;
#ifdef FFMEDIA3_CMAP_NO_GROWTH
    /* Verification builds (verify/): the harness preallocates the list, and the growth path is
       proved separately with concrete counts; CBMC's model of a pointer that may designate one
       of several heap objects makes symbolic growth decisions intractable. */
    return 0;
#else
    size_t capacity = b->capacity == 0 ? FF_CMAP_INITIAL_CAPACITY : b->capacity * 2;
    ff_range* grown = realloc(b->ranges, capacity * sizeof(ff_range));
    if (grown == NULL) return 0;
    b->ranges = grown;
    b->capacity = capacity;
    return 1;
#endif
}

void ff_cmap_builder_add(ff_cmap_builder* b, uint32_t start, uint32_t end) {
    if (start > end) return;
    if (b->count > 0 && start < b->ranges[b->count - 1].start) {
        // Ranges must be added in increasing order (well-formed cmap tables are); otherwise the
        // sorted list that ff_cmap_ranges_contain() expects could not be kept. Reject the table.
        b->failed = 1;
        return;
    }
    // 64-bit arithmetic: end + 1 must not wrap for end == UINT32_MAX.
    if (b->count > 0 && (uint64_t) b->ranges[b->count - 1].end + 1 >= start) {
        if (end > b->ranges[b->count - 1].end) b->ranges[b->count - 1].end = end;
        return;
    }
    if (!ff_cmap_builder_reserve(b)) {
        b->failed = 1;
        return;
    }
    b->ranges[b->count].start = start;
    b->ranges[b->count].end = end;
    b->count++;
}

static int ff_cmap_u16(const unsigned char* t, size_t len, size_t offset) {
    if (offset + 2 > len) return -1;
    return (int) (((unsigned) t[offset] << 8) | t[offset + 1]);
}

static int32_t ff_cmap_u32(const unsigned char* t, size_t len, size_t offset) {
    if (offset + 4 > len) return -1;
    return (int32_t) (((uint32_t) t[offset] << 24) | ((uint32_t) t[offset + 1] << 16) |
                      ((uint32_t) t[offset + 2] << 8) | (uint32_t) t[offset + 3]);
}

// Preference of a cmap sub-table: higher is better, negative means unusable.
static int ff_cmap_subtable_score(int platform, int encoding, int format) {
    int unicode_format_bonus = (format == 12 || format == 13) ? 2 : 0;
    if (format != 0 && format != 4 && format != 6 && format != 10 && format != 12 && format != 13)
        return -1;
    if (platform == 3 && encoding == 10) return 100 + unicode_format_bonus;
    if (platform == 0 && encoding >= 4 && encoding <= 6) return 90 + unicode_format_bonus;
    if (platform == 3 && encoding == 1) return 80 + unicode_format_bonus;
    if (platform == 0 && encoding == 3) return 75;
    if (platform == 0 && encoding == 2) return 74;
    if (platform == 0 && (encoding == 1 || encoding == 0)) return 70;
    if (platform == 1 && encoding == 0) return 30;  // Mac Roman: Latin-1-ish, last resort
    return -1;  // includes (3, 0) symbol maps, whose codes are offset by 0xF000
}

#ifdef FFMEDIA3_CMAP_PROOF_COUNT_ONLY
/* Verification build (verify/README.md): for the bounds proof of the parser on longer tables,
   ranges are only counted instead of built, which keeps the SAT instance small. The builder is
   proved separately (cmap_builder_harness.c, cmap_growth_harness.c), and the complete parser
   with the real builder is proved for shorter tables (cmap_harness.c without this macro). */
static void ff_cmap_proof_count(ff_cmap_builder* b, uint32_t start, uint32_t end) {
    (void) start;
    (void) end;
    b->count++;
}
#define ff_cmap_builder_add ff_cmap_proof_count
#endif

void ff_cmap_parse(const unsigned char* t, size_t len, ff_cmap_builder* b) {
    if (len < 4 || ff_cmap_u16(t, len, 0) != 0) return;
    int table_count = ff_cmap_u16(t, len, 2);
    if (table_count <= 0 || table_count > 1024) return;
    int best_score = -1;
    size_t best_offset = 0;
    int best_format = 0;
    for (int i = 0; i < table_count; i++) {
        size_t record = 4 + (size_t) i * 8;
        if (record + 8 > len) break;
        int platform = ff_cmap_u16(t, len, record);
        int encoding = ff_cmap_u16(t, len, record + 2);
        int32_t offset = ff_cmap_u32(t, len, record + 4);
        if (platform < 0 || offset < 0 || (size_t) offset + 2 > len) continue;
        int format = ff_cmap_u16(t, len, (size_t) offset);
        int score = ff_cmap_subtable_score(platform, encoding, format);
        if (score > best_score) {
            best_score = score;
            best_offset = (size_t) offset;
            best_format = format;
        }
    }
    if (best_score < 0) return;
    const unsigned char* s = t + best_offset;
    size_t s_len = len - best_offset;
    switch (best_format) {
        case 0: {  // byte encoding: 256 glyph ids
            if (s_len < 262) break;
            for (int c = 0; c < 256; c++)
                if (s[6 + c] != 0) ff_cmap_builder_add(b, (uint32_t) c, (uint32_t) c);
            break;
        }
        case 4: {  // segment mapping to delta values
            int seg_count_x2 = ff_cmap_u16(s, s_len, 6);
            if (seg_count_x2 < 0 || (seg_count_x2 & 1) != 0) break;
            size_t seg_count = (size_t) seg_count_x2 / 2;
            if (seg_count == 0 || seg_count > 8192) break;
            size_t end_code = 14;
            size_t start_code = end_code + seg_count * 2 + 2;
            size_t id_delta = start_code + seg_count * 2;
            size_t id_range_offset = id_delta + seg_count * 2;
            if (id_range_offset + seg_count * 2 > s_len) break;
            for (size_t seg = 0; seg < seg_count; seg++) {
                int end = ff_cmap_u16(s, s_len, end_code + seg * 2);
                int start = ff_cmap_u16(s, s_len, start_code + seg * 2);
                int delta = ff_cmap_u16(s, s_len, id_delta + seg * 2);
                int range_offset = ff_cmap_u16(s, s_len, id_range_offset + seg * 2);
                if (start < 0 || end < 0 || delta < 0 || range_offset < 0) break;
                if (end == 0xFFFF) end = 0xFFFE;  // the final segment maps U+FFFF to the null glyph
                if (start > end) continue;
                if (range_offset == 0) {
                    // Every code maps to (c + delta) mod 65536, which is the null glyph for
                    // exactly one code per segment (if it lies in the segment).
                    uint32_t null_code = (0x10000u - (uint32_t) delta) & 0xFFFFu;
                    if (null_code < start || null_code > end) {
                        ff_cmap_builder_add(b, (uint32_t) start, (uint32_t) end);
                    } else {
                        if (null_code > start) ff_cmap_builder_add(b, (uint32_t) start, null_code - 1);
                        if (null_code < end) ff_cmap_builder_add(b, null_code + 1, (uint32_t) end);
                    }
                    continue;
                }
                for (int c = start; c <= end; c++) {
                    size_t address = id_range_offset + seg * 2 + (size_t) range_offset +
                                     (size_t) (c - start) * 2;
                    int glyph = ff_cmap_u16(s, s_len, address);
                    if (glyph < 0) break;  // the glyph id array ends here; later codes are unreadable too
                    if (glyph != 0) glyph = (glyph + delta) & 0xFFFF;
                    if (glyph != 0) ff_cmap_builder_add(b, (uint32_t) c, (uint32_t) c);
                }
            }
            break;
        }
        case 6: {  // trimmed table mapping
            int first = ff_cmap_u16(s, s_len, 6);
            int count = ff_cmap_u16(s, s_len, 8);
            if (first < 0 || count < 0 || 10 + (size_t) count * 2 > s_len) break;
            for (int i = 0; i < count; i++) {
                uint32_t code = (uint32_t) (first + i);
                if (code > 0x10FFFFu) break;  // beyond Unicode
                int glyph = ff_cmap_u16(s, s_len, 10 + (size_t) i * 2);
                if (glyph != 0) ff_cmap_builder_add(b, code, code);
            }
            break;
        }
        case 10: {  // trimmed array (32-bit)
            int32_t first = ff_cmap_u32(s, s_len, 12);
            int32_t count = ff_cmap_u32(s, s_len, 16);
            if (first < 0 || count < 0 || count > 0x110000 || 20 + (size_t) count * 2 > s_len) break;
            for (int32_t i = 0; i < count; i++) {
                uint32_t code = (uint32_t) (first + i);
                if (code > 0x10FFFFu) break;  // beyond Unicode
                int glyph = ff_cmap_u16(s, s_len, 20 + (size_t) i * 2);
                if (glyph != 0) ff_cmap_builder_add(b, code, code);
            }
            break;
        }
        case 12:
        case 13: {  // segmented coverage / many-to-one range mappings
            int32_t groups = ff_cmap_u32(s, s_len, 12);
            if (groups < 0 || groups > 0x100000 || 16 + (size_t) groups * 12 > s_len) break;
            for (int32_t g = 0; g < groups; g++) {
                size_t record = 16 + (size_t) g * 12;
                int32_t start = ff_cmap_u32(s, s_len, record);
                int32_t end = ff_cmap_u32(s, s_len, record + 4);
                int32_t glyph = ff_cmap_u32(s, s_len, record + 8);
                if (start < 0 || end < 0 || glyph < 0 || end < start) break;
                // Only Unicode matters; clamping first also keeps the arithmetic below small.
                if (start > 0x10FFFF) continue;
                if (end > 0x10FFFF) end = 0x10FFFF;
                if (best_format == 12) {
                    // Code c of the group maps to glyph id `glyph + (c - groupStart)`; id 0 is
                    // the null glyph. `groupStart` is kept for that arithmetic: `start` itself
                    // is moved past the null glyph below.
                    const int32_t groupStart = start;
                    if (glyph == 0) {
                        // The first code point of the group is unmapped. A group of exactly one
                        // code point then maps nothing at all: skipping it and computing
                        // end - start below would underflow and, through the clamp, turn the
                        // group into a bogus 65536-code-point range (possibly out of order and
                        // beyond Unicode).
                        if (start == end) continue;
                        start++;
                    }
                    // Glyph ids are 16 bits in TrueType/OpenType: a group whose ids start past
                    // 0xFFFF maps nothing; one that runs past it is truncated to the last code
                    // point with a 16-bit id.
                    if (glyph > 0xFFFF) continue;
                    if ((uint64_t) glyph + ((uint64_t) end - (uint64_t) groupStart) > 0xFFFF) {
                        end = groupStart + (0xFFFF - glyph);
                    }
                } else if (glyph == 0) {
                    continue;
                }
                ff_cmap_builder_add(b, (uint32_t) start, (uint32_t) end);
            }
            break;
        }
        default:
            break;
    }
}

int ff_cmap_ranges_contain(const ff_range* ranges, size_t count, uint32_t code) {
    size_t low = 0;
    size_t high = count;
    // Find the last range whose start is <= code.
    while (low < high) {
        size_t mid = low + (high - low) / 2;
        if (ranges[mid].start <= code)
            low = mid + 1;
        else
            high = mid;
    }
    return low > 0 && code <= ranges[low - 1].end;
}
