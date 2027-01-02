// H.264/HEVC packet format detection and conversion.
//
// Elementary H.264/HEVC data comes in two flavours: Annex B (NAL units separated by start
// codes, as in MPEG-TS) and length-prefixed (each NAL unit preceded by an N-byte big-endian
// length, as stored in MP4 and Matroska). The flavour of the *extradata* decides which packet
// flavour FFmpeg's decoder expects: an avcC/hvcC record selects length-prefix mode, while
// Annex B parameter sets select Annex B packets.
//
// Containers do not keep the two in sync. Media3's Matroska extractor, for example, hands out
// Annex B initialization data (start-code delimited VPS/SPS/PPS) but samples whose NAL units
// are prefixed with 4-byte lengths. A decoder configured with Annex B extradata then cannot
// parse a single sample. These helpers detect the packet flavour of a buffer at runtime and
// convert length-prefixed data to Annex B.
//
// The module has no dependencies and is verified with CBMC (see verify/nal_stream_harness.c):
// for arbitrary input bytes, the detection stays inside the buffer, returns only the documented
// values, and a successful detection implies that the conversion parses the same buffer
// completely and writes only inside its output buffer.
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** Returns 1 when `data` begins with a 3- or 4-byte Annex B start code. */
bool ff_nal_starts_with_start_code(const uint8_t* data, size_t size);

/**
 * Classifies `data` as one H.264/HEVC packet. Returns 1..4 when the whole buffer parses as a
 * sequence of NAL units prefixed with big-endian lengths of that many bytes (the strict parse
 * wins, because length prefixes can begin with the bytes of a start code), 0 when the data
 * begins with a start code but does not parse as length-prefixed (Annex B), and -1 when neither.
 */
int ff_nal_detect_length_size(const uint8_t* data, size_t size);

/**
 * Upper bound on the number of bytes ff_nal_to_annexb() writes for an input of `inSize` bytes
 * with `lengthSize`-byte length prefixes. Every NAL unit contributes 4 prefix bytes instead of
 * its `lengthSize`-byte length, and each NAL unit occupies at least `lengthSize + 2` input
 * bytes (a length prefix plus a two-byte NAL header at least).
 */
size_t ff_nal_annexb_bound(size_t inSize, int lengthSize);

/**
 * Parses `in` as a sequence of `lengthSize`-byte big-endian length-prefixed NAL units and
 * writes them to `out` as Annex B (each NAL unit preceded by a 4-byte start code). Returns 1
 * and stores the number of bytes written in `*outSize` on success; returns 0 when the input
 * does not parse exactly as such a sequence or the output capacity is too small (use
 * ff_nal_annexb_bound() to size `out`), in which case nothing is written.
 */
bool ff_nal_to_annexb(const uint8_t* in, size_t inSize, int lengthSize, uint8_t* out, size_t outCapacity,
                      size_t* outSize);

#ifdef __cplusplus
}
#endif
