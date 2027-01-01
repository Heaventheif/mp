// Converts raw byte buffers to Lean ByteArray and calls the exported Lean
// functions generated from the proven Lean parsers.

#include "nextffmpeg_verified.h"

#include <lean/lean.h>

#include <cstring>

extern "C" {
uint64_t nextffmpeg_h264_nal_header(lean_object *data);
uint64_t nextffmpeg_h264_sps_header(lean_object *data);
uint64_t nextffmpeg_aac_adts_header(lean_object *data);
lean_object *nextffmpeg_h264_unescape_rbsp(lean_object *data);
}

namespace {

// Creates a Lean ByteArray that owns a copy of the input bytes. The exported
// Lean functions take ownership of this argument.
lean_object *makeByteArray(const uint8_t *data, size_t size) {
    lean_object *array = lean_alloc_sarray(1, size, size);
    if (size > 0) {
        std::memcpy(lean_sarray_cptr(array), data, size);
    }
    return array;
}

}  // namespace

extern "C" uint64_t nextffmpeg_verified_h264_nal_header(const uint8_t *data, size_t size) {
    if (data == nullptr && size != 0) return 0;
    return nextffmpeg_h264_nal_header(makeByteArray(data, size));
}

extern "C" uint64_t nextffmpeg_verified_h264_sps_header(const uint8_t *data, size_t size) {
    if (data == nullptr && size != 0) return 0;
    return nextffmpeg_h264_sps_header(makeByteArray(data, size));
}

extern "C" uint64_t nextffmpeg_verified_aac_adts_header(const uint8_t *data, size_t size) {
    if (data == nullptr && size != 0) return 0;
    return nextffmpeg_aac_adts_header(makeByteArray(data, size));
}

extern "C" int64_t nextffmpeg_verified_h264_unescape_rbsp(
    const uint8_t *data, size_t size, uint8_t *out, size_t out_capacity) {
    if (data == nullptr && size != 0) return -1;
    if (out == nullptr && out_capacity != 0) return -1;
    lean_object *result = nextffmpeg_h264_unescape_rbsp(makeByteArray(data, size));
    const size_t resultSize = lean_sarray_size(result);
    int64_t written = -1;
    if (resultSize <= out_capacity) {
        if (resultSize > 0) {
            std::memcpy(out, lean_sarray_cptr(result), resultSize);
        }
        written = static_cast<int64_t>(resultSize);
    }
    lean_dec_ref(result);
    return written;
}
