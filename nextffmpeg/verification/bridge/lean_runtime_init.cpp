// Minimal Lean runtime initialization for the verified parser library.
//
// The stock init_module.cpp also starts libuv, OpenSSL I/O and CaDiCaL. The
// verified parsers only allocate Lean objects and use Nat arithmetic, so those
// subsystems are not linked on Android.

#include <lean/lean.h>

#include <mutex>

namespace lean {
void initialize_alloc();
void initialize_debug();
void initialize_object();
void initialize_thread();
void initialize_mutex();
void initialize_stack_overflow();
}  // namespace lean

// Declared in thread.cpp of the Lean runtime. lean.h does not declare it.
extern "C" void lean_initialize_thread();

namespace {

std::once_flag g_runtime_once;

// The runtime keeps per-thread allocator state. Every thread that calls the
// parsers initializes it once.
thread_local bool g_thread_initialized = false;

void InitializeRuntime() {
    lean::initialize_alloc();
    lean::initialize_debug();
    lean::initialize_object();
    lean::initialize_thread();
    lean::initialize_mutex();
    lean::initialize_stack_overflow();

    // The generated module initializer of NextFfmpegVerified.Export does two
    // things: call this function, and call initialize_Init for the Lean core
    // library. initialize_Init is part of the core library, not of this
    // runtime, so the initializer is not called here.
    //
    // That is safe because the generated parser code defines no module-level
    // constants and uses no core-library function: every symbol it references
    // is a runtime function compiled into this archive. There is nothing a
    // module initializer would set up. build_android_verified.sh checks the
    // generated C for module-level constants and fails if that ever changes.
}

}  // namespace

// Callable from any number of threads at any time. Exactly one thread runs the
// initialization and every other caller waits until it has finished. A plain
// flag would let a second thread return while the runtime is still being set
// up, and the flag itself would be a data race.
extern "C" void lean_initialize_runtime_module(void) {
    std::call_once(g_runtime_once, InitializeRuntime);
}

extern "C" int nextffmpeg_verified_init(void) {
    lean_initialize_runtime_module();
    if (!g_thread_initialized) {
        lean_initialize_thread();
        g_thread_initialized = true;
    }
    return 0;
}

// `lean_dbg_trace` refers to this IO function. The verified parsers never call
// it; this stub keeps the minimal runtime linkable without the full IO stack.
extern "C" lean_object *lean_io_eprintln(lean_object *s) {
    lean_dec(s);
    return lean_io_result_mk_ok(lean_box(0));
}
