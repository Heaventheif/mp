// Frame handle tables, one per video decoder (see frame_table.h for the handle scheme).
#pragma once

#include <array>
#include <mutex>

extern "C" {
#include "video/frame_table.h"
}

namespace ffmedia3 {

class FrameRegistry {
public:
    // One table per decoder. 255 concurrent decoders is far beyond any player; a process-wide
    // table of 256 slots, as before, could run out with a handful of players that each hold
    // dozens of frames (preview grids, picture-in-picture).
    static constexpr int kMaxTables = 255;

    static FrameRegistry& instance() {
        // Never destroyed: frames may be released after the decoder that produced them is gone,
        // and static destruction order cannot guarantee that the registry outlives them.
        static FrameRegistry* registry = new FrameRegistry();
        return *registry;
    }

    // Reserves a table for a decoder. Returns its id (1..kMaxTables), or 0 when all are in use.
    // The slot generations of the table are kept: a table is handed out again only after
    // releaseTable() emptied it, and a handle of the previous owner must stay stale for the new
    // one even when it names the same slot and the same number of acquisitions (see pack()).
    int acquireTable() {
        std::lock_guard<std::mutex> guard(lock_);
        for (int id = 1; id <= kMaxTables; id++) {
            if (!tables_[id].used) {
                for (ff_frame_slot& slot : tables_[id].table.slots) slot.pointer = nullptr;
                tables_[id].used = true;
                return id;
            }
        }
        return 0;
    }

    // Frees table `id`: every pointer it still holds is destroyed with `destroy`.
    void releaseTable(int id, ff_frame_destroy destroy) {
        if (id < 1 || id > kMaxTables) return;
        std::lock_guard<std::mutex> guard(lock_);
        if (tables_[id].used) ff_frame_table_clear(&tables_[id].table, destroy);
        tables_[id].used = false;
    }

    // Returns a handle for `pointer` in table `tableId`, or 0 when that table is full.
    int64_t acquire(int tableId, void* pointer) {
        std::lock_guard<std::mutex> guard(lock_);
        if (!inUse(tableId)) return 0;
        return pack(tableId, ff_frame_table_acquire(&tables_[tableId].table, pointer));
    }

    // Returns the pointer for a live handle, or nullptr for a stale, released, forged handle or
    // one of another table that happens to share the slot and generation. Handles of a decoder
    // whose table was released never resolve again, also not after the table was handed out to a
    // new decoder (acquireTable keeps the slot generations). The pointer is borrowed: it must not
    // be released while it is in use.
    void* resolve(int64_t handle) {
        std::lock_guard<std::mutex> guard(lock_);
        int tableId = 0;
        int64_t tableHandle = 0;
        if (!unpack(handle, &tableId, &tableHandle) || !inUse(tableId)) return nullptr;
        return ff_frame_table_resolve(&tables_[tableId].table, tableHandle);
    }

    // Destroys the pointer of a live handle. Returns false when the handle was stale: nothing
    // is destroyed then, so repeated or racing releases are harmless.
    bool release(int64_t handle, ff_frame_destroy destroy) {
        std::lock_guard<std::mutex> guard(lock_);
        int tableId = 0;
        int64_t tableHandle = 0;
        if (!unpack(handle, &tableId, &tableHandle) || !inUse(tableId)) return false;
        return ff_frame_table_release(&tables_[tableId].table, tableHandle, destroy) != 0;
    }

private:
    FrameRegistry() = default;

    bool inUse(int tableId) const { return tableId >= 1 && tableId <= kMaxTables && tables_[tableId].used; }

    // A table handle is (generation << 32) | (slot + 1). The registry handle moves it into
    // bits 0..47 and puts the table id in bits 48..55, so the result stays a positive 64-bit
    // integer and every table's handles are disjoint:
    //   registry handle = (tableId << 48) | (generation << 16) | (slot + 1)
    static_assert(FFMEDIA3_FRAME_TABLE_CAPACITY < 65536, "slot + 1 must fit in 16 bits");

    static int64_t pack(int tableId, int64_t tableHandle) {
        if (tableHandle == 0) return 0;
        const uint64_t generation = static_cast<uint64_t>(tableHandle) >> 32;
        const uint64_t slot = static_cast<uint64_t>(tableHandle) & 0xFFFFFFFFu;
        return static_cast<int64_t>((static_cast<uint64_t>(tableId) << 48) | (generation << 16) | slot);
    }

    static bool unpack(int64_t handle, int* tableId, int64_t* tableHandle) {
        if (handle <= 0) return false;
        const uint64_t value = static_cast<uint64_t>(handle);
        const uint64_t slot = value & 0xFFFFu;
        if (slot == 0 || slot > FFMEDIA3_FRAME_TABLE_CAPACITY) return false;
        *tableId = static_cast<int>(value >> 48);
        *tableHandle = static_cast<int64_t>(((value >> 16) & 0xFFFFFFFFu) << 32) | static_cast<int64_t>(slot);
        return true;
    }

    struct Table {
        bool used = false;
        ff_frame_table table{};
    };

    std::mutex lock_;
    std::array<Table, kMaxTables + 1> tables_{};  // index 0 is never handed out
};

}  // namespace ffmedia3
