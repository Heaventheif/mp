// System font provider for libass. See ass_font_provider.h for the design.
#include "ass_font_provider.h"

#include "font_cmap.h"

#include <dirent.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>

#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_SYSTEM_H
#include FT_FONT_FORMATS_H
#include FT_SFNT_NAMES_H
#include FT_TRUETYPE_TABLES_H
#include FT_TRUETYPE_IDS_H

#include "ass_fontselect.h"  // libass internal; the build adds libass' source directory

#define FF_MAX_DIR_DEPTH 2
#define FF_MAX_FACES_PER_FILE 64
#define FF_MAX_CMAP_BYTES (64u * 1024u * 1024u)
#define FF_GLYPH_CACHE_MAX 4096

// ------------------------------------------------------------------------------------------------
// Small helpers

static char* ff_strdup(const char* s) {
    if (s == NULL) return NULL;
    size_t n = strlen(s) + 1;
    char* copy = malloc(n);
    if (copy != NULL) memcpy(copy, s, n);
    return copy;
}

static char* ff_str_lower(const char* s) {
    char* copy = ff_strdup(s);
    if (copy == NULL) return NULL;
    for (char* p = copy; *p != '\0'; p++)
        if (*p >= 'A' && *p <= 'Z') *p = (char) (*p + ('a' - 'A'));
    return copy;
}

static int ff_list_contains(char** list, int count, const char* value) {
    for (int i = 0; i < count; i++)
        if (strcasecmp(list[i], value) == 0) return 1;
    return 0;
}

static int ff_list_contains_substring(char** list, int count, const char* lower_needle) {
    for (int i = 0; i < count; i++) {
        char* lower = ff_str_lower(list[i]);
        if (lower == NULL) continue;
        int found = strstr(lower, lower_needle) != NULL;
        free(lower);
        if (found) return 1;
    }
    return 0;
}

// Appends a copy of `value` unless an element equal to it (ignoring ASCII case) exists.
static int ff_list_push_unique(char*** list, int* count, const char* value) {
    if (value == NULL || *value == '\0' || ff_list_contains(*list, *count, value)) return 1;
    char** grown = realloc(*list, (size_t) (*count + 1) * sizeof(char*));
    if (grown == NULL) return 0;
    *list = grown;
    char* copy = ff_strdup(value);
    if (copy == NULL) return 0;
    (*list)[(*count)++] = copy;
    return 1;
}

static void ff_list_free(char** list, int count) {
    for (int i = 0; i < count; i++) free(list[i]);
    free(list);
}

static int ff_compare_strings(const void* a, const void* b) {
    return strcmp(*(const char* const*) a, *(const char* const*) b);
}

// UTF-16BE (as stored in sfnt name records) to UTF-8. Always null-terminates.
static void ff_utf16be_to_utf8(const unsigned char* src, size_t len, char* dst, size_t dst_size) {
    size_t out = 0;
    if (dst_size == 0) return;
    for (size_t i = 0; i + 1 < len && out + 4 < dst_size; i += 2) {
        uint32_t cp = ((uint32_t) src[i] << 8) | src[i + 1];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 3 < len) {
            uint32_t low = ((uint32_t) src[i + 2] << 8) | src[i + 3];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                i += 2;
            }
        }
        if (cp < 0x80) {
            dst[out++] = (char) cp;
        } else if (cp < 0x800) {
            dst[out++] = (char) (0xC0 | (cp >> 6));
            dst[out++] = (char) (0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            dst[out++] = (char) (0xE0 | (cp >> 12));
            dst[out++] = (char) (0x80 | ((cp >> 6) & 0x3F));
            dst[out++] = (char) (0x80 | (cp & 0x3F));
        } else {
            dst[out++] = (char) (0xF0 | (cp >> 18));
            dst[out++] = (char) (0x80 | ((cp >> 12) & 0x3F));
            dst[out++] = (char) (0x80 | ((cp >> 6) & 0x3F));
            dst[out++] = (char) (0x80 | (cp & 0x3F));
        }
    }
    dst[out] = '\0';
}

// ------------------------------------------------------------------------------------------------
// Data model


typedef struct ff_glyph_cache_entry {
    uint32_t code;
    int present;
} ff_glyph_cache_entry;

typedef struct ff_index ff_index;

typedef struct ff_face {
    ff_index* index;
    char* path;
    int index_in_file;
    char** families;
    int n_families;
    char** fullnames;
    int n_fullnames;
    char* postscript_name;
    int weight;  // 100..900 (TrueType scale)
    FT_Long style_flags;
    int is_postscript;
    char* sort_family;  // lower-cased first family name, for stable ordering
    int sans_rank;      // preferred-script rank; lower comes first
    // Glyph coverage. Guarded by index->lock.
    int coverage_state;  // 0 unknown, 1 ranges, 2 FreeType lookups, 3 no Unicode charmap
    ff_range* ranges;
    size_t n_ranges;
    ff_glyph_cache_entry* glyph_cache;
    size_t n_glyph_cache;
} ff_face;

struct ff_index {
    char* key;
    pthread_mutex_t lock;
    FT_Library ft;
    ff_face* faces;
    size_t n_faces;
    char* sans_family;
    char* serif_family;
    char* mono_family;
    char** script_patterns;  // lower-case substrings, most preferred first
    int n_script_patterns;
    char** sans_aliases;
    int n_sans_aliases;
    char** serif_aliases;
    int n_serif_aliases;
    char** mono_aliases;
    int n_mono_aliases;
    char** cursive_aliases;
    int n_cursive_aliases;
    ff_face** sans_chain;
    int n_sans_chain;
    ff_face** serif_chain;
    int n_serif_chain;
    ff_face** mono_chain;
    int n_mono_chain;
    ff_face** cursive_chain;
    int n_cursive_chain;
    const ff_face* default_sans_face;
};

static pthread_mutex_t g_registry_lock = PTHREAD_MUTEX_INITIALIZER;
static ff_index** g_indexes = NULL;
static size_t g_n_indexes = 0;

// ------------------------------------------------------------------------------------------------
// FreeType access through a seekable stream (reads only the tables that are needed)

static unsigned long ff_stream_read(FT_Stream stream, unsigned long offset, unsigned char* buffer,
                                    unsigned long count) {
    FILE* file = (FILE*) stream->descriptor.pointer;
    if (count == 0) return fseek(file, (long) offset, SEEK_SET) != 0;
    if (fseek(file, (long) offset, SEEK_SET) != 0) return 0;
    return (unsigned long) fread(buffer, 1, count, file);
}

// FreeType calls this when the face is destroyed (also when opening fails).
static void ff_stream_close(FT_Stream stream) {
    FILE* file = (FILE*) stream->descriptor.pointer;
    if (file != NULL) fclose(file);
    stream->descriptor.pointer = NULL;
    free(stream);
}

// Opens face number `face_index` (0 for the first face) of a font file. FreeType closes the
// stream (and the FILE) when the face is destroyed, also when the open fails.
static FT_Error ff_open_face(FT_Library library, const char* path, long face_index, FT_Face* out_face) {
    *out_face = NULL;
    FILE* file = fopen(path, "rb");
    if (file == NULL) return FT_Err_Cannot_Open_Resource;
    if (fseek(file, 0, SEEK_END) != 0) {
        fclose(file);
        return FT_Err_Cannot_Open_Resource;
    }
    long size = ftell(file);
    if (size <= 0 || fseek(file, 0, SEEK_SET) != 0) {
        fclose(file);
        return FT_Err_Cannot_Open_Resource;
    }
    FT_Stream stream = calloc(1, sizeof(FT_StreamRec));
    if (stream == NULL) {
        fclose(file);
        return FT_Err_Out_Of_Memory;
    }
    stream->size = (unsigned long) size;
    stream->descriptor.pointer = file;
    stream->read = ff_stream_read;
    stream->close = ff_stream_close;
    FT_Open_Args args;
    memset(&args, 0, sizeof(args));
    args.flags = FT_OPEN_STREAM;
    args.stream = stream;
    return FT_Open_Face(library, &args, face_index, out_face);
}

// ------------------------------------------------------------------------------------------------
// Glyph coverage


// Slow path for charmap formats the range parser does not understand.
static int ff_lookup_with_freetype(ff_face* face, uint32_t code) {
    for (size_t i = 0; i < face->n_glyph_cache; i++)
        if (face->glyph_cache[i].code == code) return face->glyph_cache[i].present;

    FT_Face ft_face = NULL;
    int present = 0;
    if (ff_open_face(face->index->ft, face->path, face->index_in_file, &ft_face) != 0) {
        present = 0;
    } else {
        if (FT_Select_Charmap(ft_face, FT_ENCODING_UNICODE) != 0) {
            face->coverage_state = 3;  // no Unicode charmap at all
        } else {
            present = FT_Get_Char_Index(ft_face, code) != 0;
        }
        FT_Done_Face(ft_face);
    }
    if (face->n_glyph_cache < FF_GLYPH_CACHE_MAX) {
        ff_glyph_cache_entry* grown =
            realloc(face->glyph_cache, (face->n_glyph_cache + 1) * sizeof(ff_glyph_cache_entry));
        if (grown != NULL) {
            face->glyph_cache = grown;
            face->glyph_cache[face->n_glyph_cache].code = code;
            face->glyph_cache[face->n_glyph_cache].present = present;
            face->n_glyph_cache++;
        }
    }
    return present;
}

// Must be called with index->lock held.
static void ff_build_coverage(ff_face* face) {
    FT_Face ft_face = NULL;
    face->coverage_state = 2;  // FreeType lookups unless the cmap can be parsed below
    if (ff_open_face(face->index->ft, face->path, face->index_in_file, &ft_face) != 0) {
        face->coverage_state = 3;
        return;
    }
    FT_ULong length = 0;
    FT_Error error = FT_Load_Sfnt_Table(ft_face, FT_MAKE_TAG('c', 'm', 'a', 'p'), 0, NULL, &length);
    if (error == 0 && length >= 4 && length <= FF_MAX_CMAP_BYTES) {
        unsigned char* table = malloc(length);
        if (table != NULL) {
            error = FT_Load_Sfnt_Table(ft_face, FT_MAKE_TAG('c', 'm', 'a', 'p'), 0, table, &length);
            ff_cmap_builder builder;
            memset(&builder, 0, sizeof(builder));
            if (error == 0) ff_cmap_parse(table, (size_t) length, &builder);
            free(table);
            if (!builder.failed && builder.count > 0) {
                face->ranges = builder.ranges;
                face->n_ranges = builder.count;
                face->coverage_state = 1;
            } else {
                free(builder.ranges);
            }
        }
    }
    FT_Done_Face(ft_face);
}

static int ff_face_has_glyph(ff_face* face, uint32_t code) {
    if (code == 0) return 1;  // libass asks for code 0 when it only needs the font to exist
    ff_index* index = face->index;
    pthread_mutex_lock(&index->lock);
    int present = 0;
    if (face->coverage_state == 0) ff_build_coverage(face);
    switch (face->coverage_state) {
        case 1:
            present = ff_cmap_ranges_contain(face->ranges, face->n_ranges, code);
            break;
        case 2:
            present = ff_lookup_with_freetype(face, code);
            break;
        default:
            present = 0;
            break;
    }
    pthread_mutex_unlock(&index->lock);
    return present;
}

// ------------------------------------------------------------------------------------------------
// Indexing

static int ff_has_font_extension(const char* name) {
    const char* dot = strrchr(name, '.');
    if (dot == NULL) return 0;
    return strcasecmp(dot, ".ttf") == 0 || strcasecmp(dot, ".otf") == 0 || strcasecmp(dot, ".ttc") == 0 ||
           strcasecmp(dot, ".otc") == 0;
}

static void ff_collect_files(const char* directory, int depth, char*** files, size_t* count,
                             size_t* capacity) {
    DIR* dir = opendir(directory);
    if (dir == NULL) return;
    struct dirent* entry;
    while ((entry = readdir(dir)) != NULL) {
        if (entry->d_name[0] == '.') continue;
        size_t base = strlen(directory);
        size_t name = strlen(entry->d_name);
        char* path = malloc(base + name + 2);
        if (path == NULL) continue;
        memcpy(path, directory, base);
        path[base] = '/';
        memcpy(path + base + 1, entry->d_name, name + 1);
        struct stat info;
        if (stat(path, &info) == 0) {
            if (S_ISDIR(info.st_mode)) {
                if (depth < FF_MAX_DIR_DEPTH) ff_collect_files(path, depth + 1, files, count, capacity);
            } else if (S_ISREG(info.st_mode) && ff_has_font_extension(entry->d_name)) {
                if (*count == *capacity) {
                    size_t capacity_grown = *capacity == 0 ? 64 : *capacity * 2;
                    char** grown = realloc(*files, capacity_grown * sizeof(char*));
                    if (grown == NULL) {
                        free(path);
                        continue;
                    }
                    *files = grown;
                    *capacity = capacity_grown;
                }
                (*files)[(*count)++] = path;
                continue;
            }
        }
        free(path);
    }
    closedir(dir);
}

static int ff_weight_of(FT_Face face) {
    TT_OS2* os2 = (TT_OS2*) FT_Get_Sfnt_Table(face, ft_sfnt_os2);
    int weight = os2 != NULL ? os2->usWeightClass : 0;
    // The first values use the old Macintosh scale (as libass does).
    switch (weight) {
        case 0:
            return (face->style_flags & FT_STYLE_FLAG_BOLD) ? 700 : 400;
        case 1:
            return 100;
        case 2:
            return 200;
        case 3:
            return 300;
        case 4:
            return 350;
        case 5:
            return 400;
        case 6:
            return 600;
        case 7:
            return 700;
        case 8:
            return 800;
        case 9:
            return 900;
        default:
            if (weight < 100) return 400;
            if (weight > 900) return 900;
            return weight;
    }
}

static void ff_extract_meta(FT_Face face, ff_face* info) {
    info->style_flags = face->style_flags;
    info->weight = ff_weight_of(face);
    const char* format = FT_Get_Font_Format(face);
    info->is_postscript = format != NULL && strcmp(format, "TrueType") != 0;
    info->postscript_name = ff_strdup(FT_Get_Postscript_Name(face));

    int name_count = FT_Get_Sfnt_Name_Count(face);
    for (int i = 0; i < name_count; i++) {
        FT_SfntName name;
        if (FT_Get_Sfnt_Name(face, i, &name) != 0) continue;
        // Only Microsoft-platform records are UTF-16BE; FreeType hands out other encodings raw.
        if (name.platform_id != TT_PLATFORM_MICROSOFT) continue;
        if (name.encoding_id != TT_MS_ID_UNICODE_CS && name.encoding_id != 10) continue;
        char text[1024];
        ff_utf16be_to_utf8(name.string, name.string_len, text, sizeof(text));
        int ok = 1;
        if (name.name_id == TT_NAME_ID_FONT_FAMILY || name.name_id == TT_NAME_ID_TYPOGRAPHIC_FAMILY ||
            name.name_id == TT_NAME_ID_WWS_FAMILY) {
            ok = ff_list_push_unique(&info->families, &info->n_families, text);
        } else if (name.name_id == TT_NAME_ID_FULL_NAME) {
            ok = ff_list_push_unique(&info->fullnames, &info->n_fullnames, text);
        }
        if (!ok) return;
    }
    // FreeType already prefers the typographic names and handles exotic encodings.
    ff_list_push_unique(&info->families, &info->n_families, face->family_name);
    if (face->family_name != NULL && face->style_name != NULL) {
        char full[512];
        snprintf(full, sizeof(full), "%s %s", face->family_name, face->style_name);
        ff_list_push_unique(&info->fullnames, &info->n_fullnames, full);
    }
    if (info->n_families == 0) {
        const char* base = strrchr(info->path, '/');
        ff_list_push_unique(&info->families, &info->n_families, base != NULL ? base + 1 : info->path);
    }
    if (info->n_families > 0) info->sort_family = ff_str_lower(info->families[0]);
}

// Releases everything a face owns except the face itself (which lives in the index' array).
static void ff_face_clear(ff_face* info) {
    ff_list_free(info->families, info->n_families);
    ff_list_free(info->fullnames, info->n_fullnames);
    free(info->postscript_name);
    free(info->sort_family);
    free(info->path);
    free(info->ranges);
    free(info->glyph_cache);
    memset(info, 0, sizeof *info);
}

static void ff_index_file(ff_index* index, const char* path) {
    FT_Face probe = NULL;
    if (ff_open_face(index->ft, path, 0, &probe) != 0) return;
    long face_count = probe->num_faces;
    FT_Done_Face(probe);
    if (face_count < 1) face_count = 1;
    if (face_count > FF_MAX_FACES_PER_FILE) face_count = FF_MAX_FACES_PER_FILE;
    for (long i = 0; i < face_count; i++) {
        FT_Face face = NULL;
        if (ff_open_face(index->ft, path, i, &face) != 0) break;
        if (!(face->face_flags & FT_FACE_FLAG_SCALABLE)) {
            FT_Done_Face(face);  // bitmap fonts (colour emoji) cannot be rendered by libass
            continue;
        }
        ff_face* info = calloc(1, sizeof(ff_face));
        if (info == NULL) {
            FT_Done_Face(face);
            return;
        }
        info->index = index;
        info->path = ff_strdup(path);
        info->index_in_file = (int) i;
        ff_extract_meta(face, info);
        FT_Done_Face(face);
        if (info->path == NULL || info->n_families == 0) {
            ff_face_clear(info);
            free(info);
            continue;
        }
        ff_face* grown = realloc(index->faces, (index->n_faces + 1) * sizeof(ff_face));
        if (grown == NULL) {
            // Nothing takes ownership of the face now: release its strings too, not only the
            // struct (they used to leak here).
            ff_face_clear(info);
            free(info);
            return;
        }
        index->faces = grown;
        index->faces[index->n_faces++] = *info;
        free(info);
    }
}

static int ff_index_has_family(const ff_index* index, const char* family) {
    for (size_t i = 0; i < index->n_faces; i++)
        if (ff_list_contains(index->faces[i].families, index->faces[i].n_families, family)) return 1;
    return 0;
}

static char* ff_pick_family(const ff_index* index, const char* const* candidates) {
    for (int i = 0; candidates[i] != NULL; i++)
        if (ff_index_has_family(index, candidates[i])) return ff_strdup(candidates[i]);
    return NULL;
}

static int ff_face_rank(const ff_face* face, char** patterns, int pattern_count) {
    for (int i = 0; i < pattern_count; i++)
        if (ff_list_contains_substring(face->families, face->n_families, patterns[i])) return i;
    return pattern_count;
}

static void ff_push_pattern(ff_index* index, const char* pattern) {
    char** grown = realloc(index->script_patterns, (size_t) (index->n_script_patterns + 1) * sizeof(char*));
    if (grown == NULL) return;
    index->script_patterns = grown;
    char* copy = ff_str_lower(pattern);
    if (copy == NULL) return;
    index->script_patterns[index->n_script_patterns++] = copy;
}

// Orders the CJK faces (which all cover the same characters with different glyph shapes)
// according to the device language, then adds the script of the language itself.
static void ff_compute_script_patterns(ff_index* index, const char* language_tag) {
    static const char* const kHans[] = {"CJK SC", "Sans SC", "Serif SC", "Hans", "Simplified", "WenQuanYi",
                                        "WenKai", "CJK HK", "Sans HK", "CJK TC", "Sans TC", "Serif TC",
                                        "Hant", "Traditional", "CJK JP", "Sans JP", "CJK KR", "Sans KR", NULL};
    static const char* const kHant[] = {"CJK HK", "Sans HK", "CJK TC", "Sans TC", "Serif TC", "Hant",
                                        "Traditional", "CJK SC", "Sans SC", "Serif SC", "Hans", "Simplified",
                                        "CJK JP", "Sans JP", "CJK KR", "Sans KR", NULL};
    static const char* const kJapanese[] = {"CJK JP", "Sans JP", "Serif JP", "Japanese", "Gothic", "CJK SC",
                                            "Sans SC", "CJK KR", "CJK TC", NULL};
    static const char* const kKorean[] = {"CJK KR", "Sans KR", "Serif KR", "Hangul", "CJK SC", "Sans SC",
                                          "CJK JP", "CJK TC", NULL};
    typedef struct {
        const char* language;
        const char* pattern;
    } ff_script_language;
    static const ff_script_language kLanguages[] = {
        {"th", "Thai"},       {"ar", "Arabic"},    {"he", "Hebrew"},     {"hi", "Devanagari"},
        {"mr", "Devanagari"}, {"ne", "Devanagari"}, {"bn", "Bengali"},    {"ta", "Tamil"},
        {"te", "Telugu"},     {"kn", "Kannada"},   {"ml", "Malayalam"},  {"gu", "Gujarati"},
        {"pa", "Gurmukhi"},   {"si", "Sinhala"},   {"my", "Myanmar"},    {"km", "Khmer"},
        {"lo", "Lao"},        {"bo", "Tibetan"},   {"am", "Ethiopic"},   {"ka", "Georgian"},
        {"hy", "Armenian"},   {"el", "Greek"},     {"or", "Oriya"},      {"or", "Odia"},
    };

    char* tag = ff_str_lower(language_tag != NULL ? language_tag : "");
    if (tag == NULL) return;
    size_t language_length = strcspn(tag, "-_");
    int is_chinese = language_length == 2 && strncmp(tag, "zh", 2) == 0;
    int traditional = strstr(tag, "hant") != NULL || strstr(tag, "-tw") != NULL ||
                      strstr(tag, "-hk") != NULL || strstr(tag, "-mo") != NULL ||
                      strstr(tag, "_tw") != NULL || strstr(tag, "_hk") != NULL ||
                      strstr(tag, "_mo") != NULL;
    const char* const* cjk = kHans;
    if (is_chinese && traditional) cjk = kHant;
    if (language_length == 2 && strncmp(tag, "ja", 2) == 0) cjk = kJapanese;
    if (language_length == 2 && strncmp(tag, "ko", 2) == 0) cjk = kKorean;
    for (int i = 0; cjk[i] != NULL; i++) ff_push_pattern(index, cjk[i]);
    for (size_t i = 0; i < sizeof(kLanguages) / sizeof(kLanguages[0]); i++) {
        if (strlen(kLanguages[i].language) == language_length &&
            strncmp(tag, kLanguages[i].language, language_length) == 0) {
            ff_push_pattern(index, kLanguages[i].pattern);
            break;
        }
    }
    free(tag);
}

typedef int (*ff_category_rank)(const ff_face*, const ff_index*);

// strcmp that tolerates NULL on either side (NULL sorts after every string).
static int ff_compare_nullable(const char* a, const char* b) {
    if (a == b) return 0;
    if (a == NULL) return 1;
    if (b == NULL) return -1;
    return strcmp(a, b);
}

static int ff_compare_chain(const void* a, const void* b, ff_category_rank category_rank) {
    const ff_face* left = *(ff_face* const*) a;
    const ff_face* right = *(ff_face* const*) b;
    int left_rank = category_rank(left, left->index);
    int right_rank = category_rank(right, right->index);
    if (left_rank != right_rank) return left_rank < right_rank ? -1 : 1;
    if (left->sans_rank != right->sans_rank) return left->sans_rank < right->sans_rank ? -1 : 1;
    // sort_family is NULL when its lower-cased copy could not be allocated; such faces sort last.
    int family = ff_compare_nullable(left->sort_family, right->sort_family);
    if (family != 0) return family;
    int path = ff_compare_nullable(left->path, right->path);
    if (path != 0) return path;
    return left->index_in_file - right->index_in_file;
}

static int ff_sans_category_rank(const ff_face* face, const ff_index* index) {
    if (index->sans_family != NULL && ff_list_contains(face->families, face->n_families, index->sans_family))
        return 0;
    return 1;
}

static int ff_serif_category_rank(const ff_face* face, const ff_index* index) {
    if (index->serif_family != NULL &&
        ff_list_contains(face->families, face->n_families, index->serif_family))
        return 0;
    return ff_list_contains_substring(face->families, face->n_families, "serif") ? 1 : 2;
}

static int ff_mono_category_rank(const ff_face* face, const ff_index* index) {
    if (index->mono_family != NULL && ff_list_contains(face->families, face->n_families, index->mono_family))
        return 0;
    return ff_list_contains_substring(face->families, face->n_families, "mono") ? 1 : 2;
}

static int ff_cursive_category_rank(const ff_face* face, const ff_index*) {
    static const char* const kPatterns[] = {"script", "handwrit", "cursive", "coming soon", "dancing", NULL};
    for (int i = 0; kPatterns[i] != NULL; i++)
        if (ff_list_contains_substring(face->families, face->n_families, kPatterns[i])) return 0;
    return 1;
}

// qsort() has no context parameter, so the comparators are generated per category by hand.
#define FF_DEFINE_CHAIN_COMPARATOR(name, rank_function)                          \
    static int name(const void* a, const void* b) {                              \
        return ff_compare_chain(a, b, rank_function);                            \
    }

FF_DEFINE_CHAIN_COMPARATOR(ff_compare_sans, ff_sans_category_rank)
FF_DEFINE_CHAIN_COMPARATOR(ff_compare_serif, ff_serif_category_rank)
FF_DEFINE_CHAIN_COMPARATOR(ff_compare_mono, ff_mono_category_rank)
FF_DEFINE_CHAIN_COMPARATOR(ff_compare_cursive, ff_cursive_category_rank)

static ff_face** ff_build_chain(ff_index* index, int (*comparator)(const void*, const void*)) {
    if (index->n_faces == 0) return NULL;
    ff_face** chain = malloc(index->n_faces * sizeof(ff_face*));
    if (chain == NULL) return NULL;
    for (size_t i = 0; i < index->n_faces; i++) chain[i] = &index->faces[i];
    qsort(chain, index->n_faces, sizeof(ff_face*), comparator);
    return chain;
}

// Stores a chain and its length together: a chain that could not be allocated is empty, so that
// no user of the chain ever walks a NULL pointer up to a non-zero count.
static void ff_set_chain(ff_face*** chain, int* count, ff_index* index,
                         int (*comparator)(const void*, const void*)) {
    *chain = ff_build_chain(index, comparator);
    *count = *chain != NULL ? (int) index->n_faces : 0;
}

static void ff_add_aliases(ff_index* index, char*** aliases, int* count, const char* const* names) {
    for (int i = 0; names[i] != NULL; i++) {
        // Names that are real families on this device are left to the regular matching.
        if (!ff_index_has_family(index, names[i])) ff_list_push_unique(aliases, count, names[i]);
    }
}

static void ff_finish_index(ff_index* index) {
    static const char* const kSansCandidates[] = {"Roboto",        "Noto Sans",      "Droid Sans", "DejaVu Sans",
                                                  "Noto Sans CJK SC", "Noto Sans SC", "Liberation Sans", "Arial",
                                                  "Helvetica",     "Open Sans",      "Ubuntu",     "FreeSans",
                                                  "WenQuanYi Zen Hei", "Noto Sans Devanagari", NULL};
    static const char* const kSerifCandidates[] = {"Noto Serif",     "Droid Serif",   "Noto Serif CJK SC",
                                                   "Noto Serif SC",  "DejaVu Serif",  "Roboto Slab",
                                                   "Liberation Serif", "Times New Roman", "FreeSerif",
                                                   "LXGW WenKai",    NULL};
    static const char* const kMonoCandidates[] = {"Roboto Mono",   "Droid Sans Mono", "DejaVu Sans Mono",
                                                  "Cutive Mono",   "Noto Sans Mono",  "Liberation Mono",
                                                  "FreeMono",      "Courier New",     "WenQuanYi Zen Hei Mono",
                                                  NULL};
    static const char* const kSansAliases[] = {"sans-serif", "Arial",       "Helvetica",  "Verdana",
                                               "Tahoma",     "Calibri",     "Segoe UI",   "Trebuchet MS",
                                               "Liberation Sans", "DejaVu Sans", "Open Sans", "Ubuntu",
                                               "FreeSans",   "Sans",        NULL};
    static const char* const kSerifAliases[] = {"serif",       "Times New Roman", "Times",     "Georgia",
                                                "Liberation Serif", "DejaVu Serif", "Noto Serif", "Droid Serif",
                                                "FreeSerif",   "Cambria",         "Book Antiqua", "Palatino Linotype",
                                                NULL};
    static const char* const kMonoAliases[] = {"monospace",  "Courier New",  "Courier",       "Consolas",
                                               "Liberation Mono", "DejaVu Sans Mono", "Droid Sans Mono",
                                               "Noto Sans Mono", "Menlo",      "Monaco",        "Source Code Pro",
                                               "FreeMono",   NULL};
    static const char* const kCursiveAliases[] = {"cursive", "fantasy", "Comic Sans MS", "Brush Script MT", NULL};

    // Default faces: the first face (alphabetically) of a family with regular weight.
    for (size_t i = 0; i < index->n_faces; i++) {
        ff_face* face = &index->faces[i];
        face->sans_rank = ff_face_rank(face, index->script_patterns, index->n_script_patterns);
    }
    index->sans_family = ff_pick_family(index, kSansCandidates);
    if (index->sans_family == NULL && index->n_faces > 0) index->sans_family = ff_strdup(index->faces[0].families[0]);
    index->serif_family = ff_pick_family(index, kSerifCandidates);
    index->mono_family = ff_pick_family(index, kMonoCandidates);
    ff_add_aliases(index, &index->sans_aliases, &index->n_sans_aliases, kSansAliases);
    ff_add_aliases(index, &index->serif_aliases, &index->n_serif_aliases, kSerifAliases);
    ff_add_aliases(index, &index->mono_aliases, &index->n_mono_aliases, kMonoAliases);
    ff_add_aliases(index, &index->cursive_aliases, &index->n_cursive_aliases, kCursiveAliases);

    ff_set_chain(&index->sans_chain, &index->n_sans_chain, index, ff_compare_sans);
    ff_set_chain(&index->serif_chain, &index->n_serif_chain, index, ff_compare_serif);
    ff_set_chain(&index->mono_chain, &index->n_mono_chain, index, ff_compare_mono);
    ff_set_chain(&index->cursive_chain, &index->n_cursive_chain, index, ff_compare_cursive);

    // Default font file: the regular face of the default sans family.
    for (int i = 0; i < index->n_sans_chain && index->default_sans_face == NULL; i++) {
        const ff_face* face = index->sans_chain[i];
        if (face->weight <= 500 && !(face->style_flags & FT_STYLE_FLAG_ITALIC)) index->default_sans_face = face;
    }
    if (index->default_sans_face == NULL && index->n_sans_chain > 0) index->default_sans_face = index->sans_chain[0];
}

static char* ff_make_key(const ff_font_provider_config* config);

static int ff_keys_equal(const char* key, const ff_font_provider_config* config) {
    char* other = ff_make_key(config);
    if (other == NULL) return 0;
    int equal = strcmp(key, other) == 0;
    free(other);
    return equal;
}

static char* ff_make_key(const ff_font_provider_config* config) {
    size_t size = 2;
    for (int i = 0; i < config->directory_count; i++) size += strlen(config->directories[i]) + 1;
    size += strlen(config->language_tag != NULL ? config->language_tag : "") + 1;
    char* key = calloc(size, 1);
    if (key == NULL) return NULL;
    for (int i = 0; i < config->directory_count; i++) {
        strcat(key, config->directories[i]);
        strcat(key, "\n");
    }
    strcat(key, config->language_tag != NULL ? config->language_tag : "");
    return key;
}

// Releases an index and everything it owns. Only used when a freshly built index could not be
// registered (see ff_index_get): indexes in the registry live for the whole process.
static void ff_index_free(ff_index* index) {
    if (index == NULL) return;
    for (size_t i = 0; i < index->n_faces; i++) ff_face_clear(&index->faces[i]);
    free(index->faces);
    for (int i = 0; i < index->n_script_patterns; i++) free(index->script_patterns[i]);
    free(index->script_patterns);
    ff_list_free(index->sans_aliases, index->n_sans_aliases);
    ff_list_free(index->serif_aliases, index->n_serif_aliases);
    ff_list_free(index->mono_aliases, index->n_mono_aliases);
    ff_list_free(index->cursive_aliases, index->n_cursive_aliases);
    free(index->sans_chain);
    free(index->serif_chain);
    free(index->mono_chain);
    free(index->cursive_chain);
    free(index->sans_family);
    free(index->serif_family);
    free(index->mono_family);
    free(index->key);
    if (index->ft != NULL) FT_Done_FreeType(index->ft);
    pthread_mutex_destroy(&index->lock);
    free(index);
}

// Returns the index for `config`, building it on first use. Indexes live for the whole
// process: system fonts do not change, and the glyph coverage caches are shared by all
// subtitle tracks.
//
// Threading: the registry lock is held while the fonts of a configuration are scanned and
// indexed (opening every font with FreeType), so that no thread ever sees a half-built index.
// Callers must therefore not run on the app's main thread: the library only calls this from
// the subtitle decoder thread and from the warm-up thread started by
// LibassSubtitleDecoderFactory, which build the index ahead of the first subtitle. Threads
// asking for the same configuration meanwhile wait for that one scan instead of repeating it.
static ff_index* ff_index_get(const ff_font_provider_config* config) {
    pthread_mutex_lock(&g_registry_lock);
    ff_index* index = NULL;
    for (size_t i = 0; i < g_n_indexes; i++) {
        if (ff_keys_equal(g_indexes[i]->key, config)) {
            index = g_indexes[i];
            break;
        }
    }
    if (index != NULL) {
        pthread_mutex_unlock(&g_registry_lock);
        return index;
    }

    index = calloc(1, sizeof(ff_index));
    if (index == NULL) {
        pthread_mutex_unlock(&g_registry_lock);
        return NULL;
    }
    index->key = ff_make_key(config);
    if (index->key == NULL || FT_Init_FreeType(&index->ft) != 0) {
        free(index->key);
        free(index);
        pthread_mutex_unlock(&g_registry_lock);
        return NULL;
    }
    pthread_mutex_init(&index->lock, NULL);
    char** files = NULL;
    size_t file_count = 0;
    size_t file_capacity = 0;
    for (int i = 0; i < config->directory_count; i++)
        ff_collect_files(config->directories[i], 0, &files, &file_count, &file_capacity);
    if (file_count > 1) qsort(files, file_count, sizeof(char*), ff_compare_strings);
    for (size_t i = 0; i < file_count; i++) ff_index_file(index, files[i]);
    for (size_t i = 0; i < file_count; i++) free(files[i]);
    free(files);
    ff_compute_script_patterns(index, config->language_tag);
    ff_finish_index(index);
    if (getenv("FFMEDIA3_FONT_DEBUG") != NULL) {
        fprintf(stderr, "[fonts] %zu faces, sans='%s' serif='%s' mono='%s', default=%s\n", index->n_faces,
                index->sans_family ? index->sans_family : "-", index->serif_family ? index->serif_family : "-",
                index->mono_family ? index->mono_family : "-",
                index->default_sans_face ? index->default_sans_face->path : "-");
        for (int i = 0; i < index->n_sans_chain; i++) {
            const ff_face* face = index->sans_chain[i];
            fprintf(stderr, "[fonts] sans#%d rank=%d w=%d %s#%d:", i, face->sans_rank, face->weight, face->path,
                    face->index_in_file);
            for (int f = 0; f < face->n_families; f++) fprintf(stderr, " '%s'", face->families[f]);
            fprintf(stderr, "\n");
        }
    }

    ff_index** grown = realloc(g_indexes, (g_n_indexes + 1) * sizeof(ff_index*));
    if (grown != NULL) {
        g_indexes = grown;
        g_indexes[g_n_indexes++] = index;
        pthread_mutex_unlock(&g_registry_lock);
        return index;
    }
    // Out of memory for the registry: the index cannot be kept, so it must not be handed out
    // either (every later call would build and leak another one).
    ff_index_free(index);
    pthread_mutex_unlock(&g_registry_lock);
    return NULL;
}

void ff_font_index_warm_up(const ff_font_provider_config* config) {
    if (config == NULL) return;
    ff_index_get(config);
}

// ------------------------------------------------------------------------------------------------
// libass provider

typedef struct ff_provider {
    ff_index* index;
    ASS_FontProvider* provider;
} ff_provider;

static bool ff_provider_check_glyph(void* font_priv, uint32_t code) {
    return ff_face_has_glyph((ff_face*) font_priv, code) ? true : false;
}

static bool ff_provider_check_postscript(void* font_priv) {
    return ((ff_face*) font_priv)->is_postscript != 0;
}

static void ff_provider_destroy_font(void* font_priv) {
    // Faces belong to the process-wide index and outlive the provider.
    (void) font_priv;
}

static void ff_provider_destroy_provider(void* provider_priv) {
    free(provider_priv);
}

static void ff_provider_add(ff_provider* provider, ff_face* face, char** extra_families, int extra_count) {
    char** families = malloc((size_t) (face->n_families + extra_count) * sizeof(char*));
    if (families == NULL && face->n_families + extra_count > 0) return;
    int count = 0;
    for (int i = 0; i < face->n_families; i++) families[count++] = face->families[i];
    for (int i = 0; i < extra_count; i++) families[count++] = extra_families[i];

    ASS_FontProviderMetaData meta;
    memset(&meta, 0, sizeof(meta));
    meta.families = families;
    meta.n_family = count;
    meta.fullnames = face->fullnames;
    meta.n_fullname = face->n_fullnames;
    meta.postscript_name = face->postscript_name;
    meta.weight = face->weight;
    meta.style_flags = face->style_flags;
    meta.is_postscript = face->is_postscript != 0;
    ass_font_provider_add_font(provider->provider, &meta, face->path, face->index_in_file, face);
    free(families);
}

static void ff_provider_add_aliases(ff_provider* provider, ff_face* face, char** aliases, int alias_count) {
    ASS_FontProviderMetaData meta;
    memset(&meta, 0, sizeof(meta));
    meta.families = aliases;
    meta.n_family = alias_count;
    meta.weight = face->weight;
    meta.style_flags = face->style_flags;
    meta.is_postscript = face->is_postscript != 0;
    ass_font_provider_add_font(provider->provider, &meta, face->path, face->index_in_file, face);
}

static int ff_chain_has_category(ff_face** chain, int count, ff_category_rank rank) {
    for (int i = 0; i < count; i++)
        if (rank(chain[i], chain[i]->index) == 0) return 1;
    return 0;
}

void* ff_configure_system_fonts(ASS_Renderer* renderer, const ff_font_provider_config* config) {
    if (renderer == NULL || config == NULL) return NULL;
    ff_index* index = ff_index_get(config);
    if (index == NULL || index->n_faces == 0 || index->sans_family == NULL) return NULL;

    // Selects the default family and the font of last resort. This re-creates libass' font
    // selector, so it has to happen before the provider is attached.
    ass_set_fonts(renderer, index->default_sans_face != NULL ? index->default_sans_face->path : NULL,
                  index->sans_family, ASS_FONTPROVIDER_NONE, NULL, 0);

    ff_provider* provider = calloc(1, sizeof(ff_provider));
    if (provider == NULL) return NULL;
    provider->index = index;
    ASS_FontProviderFuncs funcs;
    memset(&funcs, 0, sizeof(funcs));
    funcs.check_glyph = ff_provider_check_glyph;
    funcs.check_postscript = ff_provider_check_postscript;
    funcs.destroy_font = ff_provider_destroy_font;
    funcs.destroy_provider = ff_provider_destroy_provider;
    provider->provider = ass_create_font_provider(renderer, &funcs, provider);
    if (provider->provider == NULL) {
        free(provider);
        return NULL;
    }

    // Real names plus the generic sans names; the sans chain puts the default family first
    // and orders the remaining fonts by script preference, which realises glyph fallback.
    char** sans_names = malloc((size_t) (2 + index->n_sans_aliases) * sizeof(char*));
    if (sans_names != NULL) {
        int sans_count = 0;
        sans_names[sans_count++] = index->sans_family;
        sans_names[sans_count++] = (char*) "sans-serif";
        for (int i = 0; i < index->n_sans_aliases; i++) sans_names[sans_count++] = index->sans_aliases[i];
        for (int i = 0; i < index->n_sans_chain; i++)
            ff_provider_add(provider, index->sans_chain[i], sans_names, sans_count);
        free(sans_names);
    }
    // Generic serif/monospace/cursive names only when a font of that kind exists; otherwise
    // libass' default family (the sans chain) is used, which is the right fallback anyway.
    if (index->serif_family != NULL || ff_chain_has_category(index->serif_chain, index->n_serif_chain, ff_serif_category_rank))
        for (int i = 0; i < index->n_serif_chain; i++)
            ff_provider_add_aliases(provider, index->serif_chain[i], index->serif_aliases, index->n_serif_aliases);
    if (index->mono_family != NULL || ff_chain_has_category(index->mono_chain, index->n_mono_chain, ff_mono_category_rank))
        for (int i = 0; i < index->n_mono_chain; i++)
            ff_provider_add_aliases(provider, index->mono_chain[i], index->mono_aliases, index->n_mono_aliases);
    if (ff_chain_has_category(index->cursive_chain, index->n_cursive_chain, ff_cursive_category_rank))
        for (int i = 0; i < index->n_cursive_chain; i++)
            ff_provider_add_aliases(provider, index->cursive_chain[i], index->cursive_aliases, index->n_cursive_aliases);
    return provider;
}

void ff_release_system_fonts(void* handle) {
    ff_provider* provider = (ff_provider*) handle;
    if (provider == NULL || provider->provider == NULL) return;
    // Frees the font entries, then calls our destroy_provider callback, which frees `provider`.
    ass_font_provider_free(provider->provider);
}
