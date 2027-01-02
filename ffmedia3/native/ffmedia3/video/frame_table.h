// Frame handle table: turns pointers to decoded frames into unforgeable, stale-safe handles.
//
// Java receives decoded frames as 64-bit handles. Passing raw pointers across JNI means that a
// programming error on the Java side (releasing a frame twice, rendering a released frame, or
// passing an arbitrary number) would free or read arbitrary memory. The table instead keeps the
// pointers behind small integer slots, and every handle carries the slot's generation counter:
//
//   handle = (generation << 32) | (slot index + 1)        (0 is never a valid handle)
//
// A handle only resolves while the slot is occupied *and* its generation matches, so a handle
// that was already released (or never issued) resolves to NULL and releasing it is a no-op.
// Releasing a frame frees the pointer exactly once; acquiring a slot bumps its generation, so a
// handle issued before can never match the new occupant.
//
// The table logic has no dependencies and is verified with CBMC (see verify/README.md and
// verify/frame_table_harness.c): for any sequence of calls with arbitrary handle values, slot
// indices stay in bounds, no pointer is destroyed twice, and no pointer is lost while reachable.
//
// Concurrency: the functions are not thread-safe by themselves; the C++ wrapper
// (FrameRegistry in frame_registry.h) serialises access with a mutex. Pointers resolved with
// ff_frame_table_resolve() are borrowed: the caller must not release the same handle from
// another thread while it still uses the pointer.
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#ifndef FFMEDIA3_FRAME_TABLE_CAPACITY
#define FFMEDIA3_FRAME_TABLE_CAPACITY 256
#endif

typedef struct ff_frame_slot {
    uint32_t generation;  // 0 is never used, so an all-zero table cannot match a handle
    void* pointer;
} ff_frame_slot;

typedef struct ff_frame_table {
    ff_frame_slot slots[FFMEDIA3_FRAME_TABLE_CAPACITY];
} ff_frame_table;

typedef void (*ff_frame_destroy)(void** pointer);

// Stores `pointer` in a free slot and returns its handle, or 0 when the table is full or the
// pointer is NULL.
int64_t ff_frame_table_acquire(ff_frame_table* table, void* pointer);

// Returns the pointer stored for `handle`, or NULL when `handle` is not a live handle.
void* ff_frame_table_resolve(const ff_frame_table* table, int64_t handle);

// Destroys the pointer stored for `handle` with `destroy` and frees the slot. Returns 1 when a
// pointer was destroyed and 0 when `handle` was stale or never issued (nothing happens then).
int ff_frame_table_release(ff_frame_table* table, int64_t handle, ff_frame_destroy destroy);

// Destroys every stored pointer and empties the table.
void ff_frame_table_clear(ff_frame_table* table, ff_frame_destroy destroy);

#ifdef __cplusplus
}
#endif
