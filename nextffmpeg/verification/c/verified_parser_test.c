// Host test for the C code generated from the Lean verified parsers.
// Build and run through verification/lean/run_c_tests.sh (uses leanc).

#include <lean/lean.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

lean_object *initialize_nextffmpeg__verified_NextFfmpegVerified_Export(uint8_t builtin);
uint64_t nextffmpeg_h264_nal_header(lean_object *data);
uint64_t nextffmpeg_h264_sps_header(lean_object *data);
uint64_t nextffmpeg_aac_adts_header(lean_object *data);
lean_object *nextffmpeg_h264_unescape_rbsp(lean_object *data);

static int failures = 0;
static int checks = 0;

static void check_u64(const char *name, uint64_t actual, uint64_t expected) {
    checks++;
    if (actual != expected) {
        failures++;
        printf("FAIL %s: got 0x%llx expected 0x%llx\n", name,
               (unsigned long long)actual, (unsigned long long)expected);
    } else {
        printf("ok   %s\n", name);
    }
}

static void check_size(const char *name, size_t actual, size_t expected) {
    checks++;
    if (actual != expected) {
        failures++;
        printf("FAIL %s: got %zu expected %zu\n", name, actual, expected);
    } else {
        printf("ok   %s\n", name);
    }
}

static lean_object *byte_array(const uint8_t *bytes, size_t size) {
    lean_object *a = lean_alloc_sarray(1, size, size);
    if (size > 0) memcpy(lean_sarray_cptr(a), bytes, size);
    return a;
}

static uint8_t *copy_data(lean_object *a, size_t *size) {
    *size = lean_sarray_size(a);
    uint8_t *out = (uint8_t *)malloc(*size ? *size : 1);
    if (*size > 0) memcpy(out, lean_sarray_cptr(a), *size);
    return out;
}

int main(void) {
    lean_object *init =
        initialize_nextffmpeg__verified_NextFfmpegVerified_Export(0);
    if (lean_io_result_is_error(init)) {
        printf("FAIL Lean module initialization\n");
        return 1;
    }

    // H.264 NAL header: 0x67 = forbidden 0, nal_ref_idc 3, type 7 (SPS).
    {
        uint8_t nal[1] = {0x67};
        lean_object *a = byte_array(nal, sizeof(nal));
        uint64_t r = nextffmpeg_h264_nal_header(a);
        check_u64("nal header 0x67", r, 1ULL | (7ULL << 1) | (3ULL << 6));
    }
    // Forbidden zero bit set is rejected.
    {
        uint8_t nal[1] = {0xE7};
        check_u64("nal header forbidden rejected", nextffmpeg_h264_nal_header(byte_array(nal, 1)), 0);
    }
    // Empty input is rejected.
    check_u64("nal header empty rejected", nextffmpeg_h264_nal_header(byte_array(NULL, 0)), 0);
    // 0x65 = IDR slice, nal_ref_idc 3, type 5.
    {
        uint8_t nal[1] = {0x65};
        check_u64("nal header IDR 0x65", nextffmpeg_h264_nal_header(byte_array(nal, 1)),
                  1ULL | (5ULL << 1) | (3ULL << 6));
    }

    // SPS header: profile 0x42, constraints 0xC0, level 0x1F, then ue(v) = 0.
    {
        uint8_t sps[4] = {0x42, 0xC0, 0x1F, 0xDA};
        uint64_t r = nextffmpeg_h264_sps_header(byte_array(sps, sizeof(sps)));
        uint64_t expected = 1ULL | (0x42ULL << 1) | (0xC0ULL << 9) | (0x1FULL << 17) |
                            (0ULL << 25) | (25ULL << 57);
        check_u64("sps header 42 C0 1F DA", r, expected);
    }
    // ue(v) with one leading zero: bits 01 0 => value 1, 27 bits consumed.
    {
        uint8_t sps[4] = {0x42, 0xC0, 0x1F, 0x40};
        uint64_t r = nextffmpeg_h264_sps_header(byte_array(sps, sizeof(sps)));
        uint64_t expected = 1ULL | (0x42ULL << 1) | (0xC0ULL << 9) | (0x1FULL << 17) |
                            (1ULL << 25) | (27ULL << 57);
        check_u64("sps header ue=1", r, expected);
    }
    // Truncated SPS is rejected.
    {
        uint8_t sps[3] = {0x42, 0xC0, 0x1F};
        check_u64("sps header truncated rejected",
                  nextffmpeg_h264_sps_header(byte_array(sps, sizeof(sps))), 0);
    }
    // Overlong ue(v): 32 zero bits must be rejected (limit is 31).
    {
        uint8_t sps[8] = {0x42, 0xC0, 0x1F, 0x00, 0x00, 0x00, 0x00, 0x01};
        check_u64("sps header overlong ue rejected",
                  nextffmpeg_h264_sps_header(byte_array(sps, sizeof(sps))), 0);
    }

    // RBSP unescaping removes 0x03 after two zero bytes.
    {
        uint8_t in[8] = {0x00, 0x00, 0x03, 0x01, 0x00, 0x00, 0x03, 0x02};
        uint8_t expect[6] = {0x00, 0x00, 0x01, 0x00, 0x00, 0x02};
        lean_object *out = nextffmpeg_h264_unescape_rbsp(byte_array(in, sizeof(in)));
        size_t size = 0;
        uint8_t *got = copy_data(out, &size);
        check_size("rbsp unescape length", size, sizeof(expect));
        checks++;
        if (memcmp(got, expect, sizeof(expect)) != 0) {
            failures++;
            printf("FAIL rbsp unescape bytes\n");
        } else {
            printf("ok   rbsp unescape bytes\n");
        }
        free(got);
    }
    // No emulation-prevention bytes: output equals input.
    {
        uint8_t in[5] = {0x11, 0x22, 0x33, 0x44, 0x55};
        lean_object *out = nextffmpeg_h264_unescape_rbsp(byte_array(in, sizeof(in)));
        size_t size = 0;
        uint8_t *got = copy_data(out, &size);
        check_size("rbsp unchanged length", size, sizeof(in));
        checks++;
        if (memcmp(got, in, sizeof(in)) != 0) {
            failures++;
            printf("FAIL rbsp unchanged bytes\n");
        } else {
            printf("ok   rbsp unchanged bytes\n");
        }
        free(got);
    }

    // ADTS header: AAC-LC (profile 1), 44.1 kHz (index 4), stereo (2),
    // frame length 100, no CRC, MPEG-4, one raw data block.
    {
        uint8_t frame[100] = {0};
        frame[0] = 0xFF;
        frame[1] = 0xF1;
        frame[2] = 0x50;
        frame[3] = 0x80;
        frame[4] = 0x0C;
        frame[5] = 0x9F;
        frame[6] = 0xFC;
        uint64_t r = nextffmpeg_aac_adts_header(byte_array(frame, sizeof(frame)));
        uint64_t expected = 1ULL | (100ULL << 1) | (4ULL << 14) | (2ULL << 18) |
                            (1ULL << 21) | (1ULL << 23) | (0ULL << 24) |
                            (0ULL << 25) | (7ULL << 27);
        check_u64("adts header frame length 100", r, expected);

        // The declared frame must fit in the buffer.
        check_u64("adts truncated buffer rejected",
                  nextffmpeg_aac_adts_header(byte_array(frame, sizeof(frame) - 1)), 0);
        // Bad sync word.
        frame[0] = 0xFE;
        check_u64("adts bad sync rejected",
                  nextffmpeg_aac_adts_header(byte_array(frame, sizeof(frame))), 0);
        frame[0] = 0xFF;
        // Non-zero layer (bits 2..1).
        frame[1] = 0xF3;
        check_u64("adts non-zero layer rejected",
                  nextffmpeg_aac_adts_header(byte_array(frame, sizeof(frame))), 0);
        frame[1] = 0xF1;
        // Reserved sampling frequency index 13.
        frame[2] = 0x74;
        check_u64("adts reserved sampling index rejected",
                  nextffmpeg_aac_adts_header(byte_array(frame, sizeof(frame))), 0);
        // Short buffer.
        check_u64("adts short buffer rejected",
                  nextffmpeg_aac_adts_header(byte_array(frame, 6)), 0);
    }

    printf("%d checks, %d failures\n", checks, failures);
    return failures == 0 ? 0 : 1;
}
