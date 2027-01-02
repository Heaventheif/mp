#include "nal_stream.h"

// The shortest prefix the conversion ever writes (a 4-byte start code).
#define FF_NAL_START_CODE_SIZE 4

static const uint8_t kStartCode4[FF_NAL_START_CODE_SIZE] = {0, 0, 0, 1};

// A NAL unit is at least two bytes: a one-byte header (whose top bit, the forbidden_zero_bit,
// must be clear for both H.264 and HEVC) plus at least one payload byte (the RBSP stop bit).
#define FF_NAL_MIN_UNIT 2

bool ff_nal_starts_with_start_code(const uint8_t* data, size_t size) {
    if (size >= 4 && data[0] == 0 && data[1] == 0 && data[2] == 0 && data[3] == 1) return true;
    if (size >= 3 && data[0] == 0 && data[1] == 0 && data[2] == 1) return true;
    return false;
}

// Parses the whole buffer as length-prefixed NAL units with `lengthSize`-byte prefixes.
// Returns 1 when every byte belongs to a NAL unit, 0 otherwise.
static bool parses_with_length_size(const uint8_t* data, size_t size, int lengthSize) {
    if (data == NULL || size == 0 || lengthSize < 1 || lengthSize > 4) return false;
    size_t offset = 0;
    size_t units = 0;
    while (offset < size) {
        if (size - offset < (size_t) lengthSize) return false;
        uint32_t length = 0;
        for (int i = 0; i < lengthSize; i++) {
            length = (length << 8) | (uint32_t) data[offset + i];
        }
        if (length < FF_NAL_MIN_UNIT) return false;
        const size_t headerEnd = offset + (size_t) lengthSize;
        if (length > size - headerEnd) return false;  // unit would run past the buffer
        if ((data[headerEnd] & 0x80u) != 0) return false;  // forbidden_zero_bit set
        offset = headerEnd + length;
        units++;
    }
    return units > 0;
}

int ff_nal_detect_length_size(const uint8_t* data, size_t size) {
    if (data == NULL || size == 0) return -1;
    // The strict parse comes first: a 4-byte length prefix whose first NAL unit is 256..511
    // bytes long begins with the bytes 00 00 01 XX, which is also a 3-byte Annex B start code,
    // so checking start codes first would misread common length-prefixed packets (any IDR frame
    // of that size). An accidental exact length-prefixed parse of genuine Annex B data, on the
    // other hand, needs every subsequent length prefix to line up as well, which does not happen
    // in practice.
    for (int lengthSize = 4; lengthSize >= 1; lengthSize--) {
        if (parses_with_length_size(data, size, lengthSize)) return lengthSize;
    }
    if (ff_nal_starts_with_start_code(data, size)) return 0;
    return -1;
}

size_t ff_nal_annexb_bound(size_t inSize, int lengthSize) {
    if (lengthSize < 1 || lengthSize > 4) return inSize + FF_NAL_START_CODE_SIZE;
    // Every NAL unit takes at least lengthSize + 2 input bytes and adds at most
    // 4 - lengthSize output bytes (the start code replacing the length prefix).
    const size_t maxUnits = inSize / ((size_t) lengthSize + FF_NAL_MIN_UNIT);
    return inSize + maxUnits * FF_NAL_START_CODE_SIZE + FF_NAL_START_CODE_SIZE;
}

bool ff_nal_to_annexb(const uint8_t* in, size_t inSize, int lengthSize, uint8_t* out, size_t outCapacity,
                      size_t* outSize) {
    if (in == NULL || out == NULL || outSize == NULL) return false;
    if (lengthSize < 1 || lengthSize > 4) return false;
    if (inSize == 0) return false;
    if (outCapacity < ff_nal_annexb_bound(inSize, lengthSize)) return false;
    if (!parses_with_length_size(in, inSize, lengthSize)) return false;
    size_t offset = 0;
    size_t written = 0;
    while (offset < inSize) {
        uint32_t length = 0;
        for (int i = 0; i < lengthSize; i++) {
            length = (length << 8) | (uint32_t) in[offset + i];
        }
        offset += (size_t) lengthSize;
        for (int i = 0; i < FF_NAL_START_CODE_SIZE; i++) {
            out[written++] = kStartCode4[i];
        }
        for (uint32_t i = 0; i < length; i++) {
            out[written++] = in[offset + i];
        }
        offset += length;
    }
    *outSize = written;
    return true;
}
