#include "frame_table.h"

#include <stddef.h>

int64_t ff_frame_table_acquire(ff_frame_table* table, void* pointer) {
    if (pointer == NULL) return 0;
    for (int i = 0; i < FFMEDIA3_FRAME_TABLE_CAPACITY; i++) {
        ff_frame_slot* slot = &table->slots[i];
        if (slot->pointer != NULL) continue;
        slot->pointer = pointer;
        // Generations start at 1 and never wrap to 0, so a slot's generation only repeats after
        // 2^32 - 1 acquisitions of that slot.
        slot->generation = slot->generation + 1;
        if (slot->generation == 0) slot->generation = 1;
        return ((int64_t) slot->generation << 32) | (int64_t)(i + 1);
    }
    return 0;
}

void* ff_frame_table_resolve(const ff_frame_table* table, int64_t handle) {
    // Logical shifts: handles are treated as unsigned bit patterns.
    const uint64_t bits = (uint64_t) handle;
    const uint64_t index = (bits & 0xFFFFFFFFu) - 1;
    const uint32_t generation = (uint32_t)(bits >> 32);
    if (index >= FFMEDIA3_FRAME_TABLE_CAPACITY) return NULL;  // also rejects handle 0 (index -1)
    const ff_frame_slot* slot = &table->slots[index];
    if (slot->generation != generation || slot->pointer == NULL) return NULL;
    return slot->pointer;
}

int ff_frame_table_release(ff_frame_table* table, int64_t handle, ff_frame_destroy destroy) {
    const uint64_t bits = (uint64_t) handle;
    const uint64_t index = (bits & 0xFFFFFFFFu) - 1;
    const uint32_t generation = (uint32_t)(bits >> 32);
    if (index >= FFMEDIA3_FRAME_TABLE_CAPACITY) return 0;
    ff_frame_slot* slot = &table->slots[index];
    if (slot->generation != generation || slot->pointer == NULL) return 0;
    destroy(&slot->pointer);
    // The destroy function normally clears the pointer; never rely on it.
    slot->pointer = NULL;
    return 1;
}

void ff_frame_table_clear(ff_frame_table* table, ff_frame_destroy destroy) {
    for (int i = 0; i < FFMEDIA3_FRAME_TABLE_CAPACITY; i++) {
        ff_frame_slot* slot = &table->slots[i];
        if (slot->pointer == NULL) continue;
        destroy(&slot->pointer);
        slot->pointer = NULL;
    }
}
