#!/usr/bin/env bash
# Shared definition of the minimal Lean runtime that the verified parser
# archive is built from. Sourced by build_android_verified.sh and run_bridge.sh.
#
# The runtime is compiled without mimalloc (LEAN_MIMALLOC undefined) so it uses
# the platform C library allocator and needs no extra native dependency.

# Runtime sources compiled into the archive. Everything the generated parser
# code calls must be in this list; io.cpp (libuv, OpenSSL) and cadical.cpp are
# deliberately not part of it.
MINIMAL_RUNTIME_SOURCES=(
    alloc.cpp debug.cpp thread.cpp mpz.cpp mpn.cpp utf8.cpp object.cpp apply.cpp
    exception.cpp interrupt.cpp memory.cpp stackinfo.cpp compact.cpp hash.cpp
    byteslice.cpp allocprof.cpp sharecommon.cpp stack_overflow.cpp object_ref.cpp
    mutex.cpp
)

# Writes a config.h without mimalloc to $1/include/lean/config.h.
# Usage: write_minimal_runtime_config <work-dir> <lean-home>
write_minimal_runtime_config() {
    local work_dir="$1"
    local lean_home="$2"
    mkdir -p "$work_dir/include/lean"
    sed 's/^#define LEAN_MIMALLOC$//' "$lean_home/include/lean/config.h" > "$work_dir/include/lean/config.h"
}

# Fails when the generated parser C defines module-level constants or uses
# core-library functions. The bridge does not run the generated module
# initializers (see bridge/lean_runtime_init.cpp), which is only correct while
# the parser code is self-contained like this.
# Usage: check_generated_parsers <ir-dir>
check_generated_parsers() {
    local ir_dir="$1"
    local module
    for module in BitReader H264 AAC Export; do
        if grep -qE "_init_l_|lean_mark_persistent" "$ir_dir/$module.c"; then
            echo "generated $module.c defines module-level constants;" >&2
            echo "bridge/lean_runtime_init.cpp must run its module initializer before parsing" >&2
            return 1
        fi
    done
}
