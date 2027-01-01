// Plain C facade over the Lean 4 verified parsers.
//
// This header has no Lean types. libnextffmpeg.so (JNI) and the host test use
// it, so the Lean runtime headers are only needed while building the bridge.

#ifndef NEXTFFMPEG_VERIFIED_H
#define NEXTFFMPEG_VERIFIED_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Initializes the Lean runtime. Safe to call more than once. Returns 0.
int nextffmpeg_verified_init(void);

// Packed results. Zero means the input was rejected. Layouts are documented in
// verification/lean/NextFfmpegVerified/Export.lean.
uint64_t nextffmpeg_verified_h264_nal_header(const uint8_t *data, size_t size);
uint64_t nextffmpeg_verified_h264_sps_header(const uint8_t *data, size_t size);
uint64_t nextffmpeg_verified_aac_adts_header(const uint8_t *data, size_t size);

// Removes H.264 emulation-prevention bytes. Returns the number of bytes written
// to out, or -1 when out is too small.
int64_t nextffmpeg_verified_h264_unescape_rbsp(
    const uint8_t *data, size_t size, uint8_t *out, size_t out_capacity);

#ifdef __cplusplus
}
#endif

#endif
