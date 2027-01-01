// Host test for the plain C bridge and the minimal Lean runtime that Android
// links. Uses the same bridge source as libnextffmpeg.so.

#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "nextffmpeg_verified.h"

static int failures = 0;
static int checks = 0;

static void check(const char *name, uint64_t actual, uint64_t expected) {
    checks++;
    if (actual != expected) {
        failures++;
        printf("FAIL %s: got 0x%llx expected 0x%llx\n", name,
               (unsigned long long)actual, (unsigned long long)expected);
    } else {
        printf("ok   %s\n", name);
    }
}

// Runs the first initialization together with other threads, then parses from
// that thread. Every thread must see a fully initialized runtime.
static void *init_and_parse(void *arg) {
    int *ok = (int *)arg;
    *ok = 0;
    if (nextffmpeg_verified_init() != 0) return NULL;
    uint8_t nal[1] = {0x67};
    if (nextffmpeg_verified_h264_nal_header(nal, 1) != (1ULL | (7ULL << 1) | (3ULL << 6))) return NULL;
    uint8_t sps[4] = {0x42, 0xC0, 0x1F, 0xDA};
    if (nextffmpeg_verified_h264_sps_header(sps, sizeof(sps)) !=
        (1ULL | (0x42ULL << 1) | (0xC0ULL << 9) | (0x1FULL << 17) | (25ULL << 57))) {
        return NULL;
    }
    uint8_t in[8] = {0x00, 0x00, 0x03, 0x01, 0x00, 0x00, 0x03, 0x02};
    uint8_t expect[6] = {0x00, 0x00, 0x01, 0x00, 0x00, 0x02};
    uint8_t out[8] = {0};
    int64_t n = nextffmpeg_verified_h264_unescape_rbsp(in, sizeof(in), out, sizeof(out));
    if (n != (int64_t)sizeof(expect) || memcmp(out, expect, sizeof(expect)) != 0) return NULL;
    *ok = 1;
    return NULL;
}

int main(void) {
    // The bridge is entered from several threads at once in an app, for
    // example the playback thread and a thumbnail thread. Initialization must
    // finish before any of them parses.
    {
        enum { kThreads = 8 };
        pthread_t threads[kThreads];
        int ok[kThreads] = {0};
        int started = 0;
        for (int i = 0; i < kThreads; i++) {
            if (pthread_create(&threads[i], NULL, init_and_parse, &ok[i]) == 0) started++;
        }
        for (int i = 0; i < started; i++) {
            pthread_join(threads[i], NULL);
        }
        int passed = 0;
        for (int i = 0; i < started; i++) passed += ok[i];
        check("concurrent init and parse", (uint64_t)(passed == started && started > 0), 1);
    }

    check("init", (uint64_t)nextffmpeg_verified_init(), 0);

    {
        uint8_t nal[1] = {0x67};
        check("nal 0x67", nextffmpeg_verified_h264_nal_header(nal, 1),
              1ULL | (7ULL << 1) | (3ULL << 6));
        uint8_t bad[1] = {0xE7};
        check("nal forbidden", nextffmpeg_verified_h264_nal_header(bad, 1), 0);
        check("nal empty", nextffmpeg_verified_h264_nal_header(NULL, 0), 0);
    }
    {
        uint8_t sps[4] = {0x42, 0xC0, 0x1F, 0xDA};
        check("sps", nextffmpeg_verified_h264_sps_header(sps, sizeof(sps)),
              1ULL | (0x42ULL << 1) | (0xC0ULL << 9) | (0x1FULL << 17) | (25ULL << 57));
    }
    {
        uint8_t frame[100] = {0};
        frame[0] = 0xFF; frame[1] = 0xF1; frame[2] = 0x50; frame[3] = 0x80;
        frame[4] = 0x0C; frame[5] = 0x9F; frame[6] = 0xFC;
        check("adts", nextffmpeg_verified_aac_adts_header(frame, sizeof(frame)),
              1ULL | (100ULL << 1) | (4ULL << 14) | (2ULL << 18) | (1ULL << 21) |
              (1ULL << 23) | (7ULL << 27));
        check("adts short", nextffmpeg_verified_aac_adts_header(frame, 6), 0);
    }
    {
        uint8_t in[8] = {0x00, 0x00, 0x03, 0x01, 0x00, 0x00, 0x03, 0x02};
        uint8_t expect[6] = {0x00, 0x00, 0x01, 0x00, 0x00, 0x02};
        uint8_t out[8] = {0};
        int64_t n = nextffmpeg_verified_h264_unescape_rbsp(in, sizeof(in), out, sizeof(out));
        check("unescape length", (uint64_t)n, sizeof(expect));
        checks++;
        if (n != (int64_t)sizeof(expect) || memcmp(out, expect, sizeof(expect)) != 0) {
            failures++;
            printf("FAIL unescape bytes\n");
        } else {
            printf("ok   unescape bytes\n");
        }
        check("unescape small output rejected",
              (uint64_t)nextffmpeg_verified_h264_unescape_rbsp(in, sizeof(in), out, 2),
              (uint64_t)-1);
    }

    printf("%d checks, %d failures\n", checks, failures);
    return failures == 0 ? 0 : 1;
}
