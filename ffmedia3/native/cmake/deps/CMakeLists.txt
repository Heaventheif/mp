# Builds the native dependencies of the ASS subtitle renderer as static libraries
# for one Android ABI, and installs them (plus hand-written pkg-config files) into
# ${FFMEDIA3_DEPS_PREFIX}.
#
# HarfBuzz is compiled from its amalgamated source file (src/harfbuzz.cc), which
# upstream ships and documents as a supported way to consume the library without
# a build system. Its built-in Unicode character database (hb-ucd.cc) is included,
# so no GLib/ICU/UCDN is needed.
#
# FreeType and libunibreak are built from their upstream sources.
cmake_minimum_required(VERSION 3.22.1)
project(ffmedia3_native_deps C CXX)

set(FFMEDIA3_DEPS_PREFIX "" CACHE PATH "Install prefix for the static dependencies")
set(FFMEDIA3_FREETYPE_SOURCE "" CACHE PATH "FreeType source directory")
set(FFMEDIA3_HARFBUZZ_SOURCE "" CACHE PATH "HarfBuzz source directory")
set(FFMEDIA3_LIBUNIBREAK_SOURCE "" CACHE PATH "libunibreak source directory")
set(FFMEDIA3_BUILD_SUBTITLE_DEPS ON CACHE BOOL "Build libass dependencies (FreeType/HarfBuzz/libunibreak)")

if(NOT FFMEDIA3_DEPS_PREFIX)
  message(FATAL_ERROR "FFMEDIA3_DEPS_PREFIX must be set")
endif()

if(FFMEDIA3_BUILD_SUBTITLE_DEPS)
  # ---------------------------------------------------------------- FreeType
  set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
  set(FT_DISABLE_ZLIB ON CACHE BOOL "" FORCE)
  set(FT_DISABLE_BZIP2 ON CACHE BOOL "" FORCE)
  set(FT_DISABLE_PNG ON CACHE BOOL "" FORCE)
  set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
  set(FT_DISABLE_BROTLI ON CACHE BOOL "" FORCE)
  set(FT_BUILD_ZLIB OFF CACHE BOOL "" FORCE)
  set(FT_DISABLE_HVF OFF CACHE BOOL "" FORCE)
  set(SKIP_INSTALL_ALL OFF CACHE BOOL "" FORCE)
  set(FT_DISABLE_STREAM_SUPPORT OFF CACHE BOOL "" FORCE)
  # FreeType's own install rules put the library in lib/ and the headers in include/freetype2.
  add_subdirectory(${FFMEDIA3_FREETYPE_SOURCE} freetype-build)

  # ---------------------------------------------------------------- HarfBuzz
  file(GLOB HARFBUZZ_PUBLIC_HEADERS ${FFMEDIA3_HARFBUZZ_SOURCE}/src/hb.h
       ${FFMEDIA3_HARFBUZZ_SOURCE}/src/hb-*.h)
  add_library(harfbuzz STATIC ${FFMEDIA3_HARFBUZZ_SOURCE}/src/harfbuzz.cc)
  target_include_directories(harfbuzz PUBLIC ${FFMEDIA3_HARFBUZZ_SOURCE}/src)
  target_compile_features(harfbuzz PRIVATE cxx_std_17)
  target_compile_options(harfbuzz PRIVATE -fvisibility=hidden -fno-exceptions -fno-rtti)
  # The amalgamation is a single large translation unit; keep it from being
  # built in parallel with itself (irrelevant) but allow other targets to proceed.
  set_target_properties(harfbuzz PROPERTIES CXX_EXTENSIONS OFF)
  install(TARGETS harfbuzz ARCHIVE DESTINATION lib)
  install(FILES ${HARFBUZZ_PUBLIC_HEADERS} DESTINATION include/harfbuzz)

  # -------------------------------------------------------------- libunibreak
  # The upstream Makefile.am builds exactly these files; the other src/*data.c files are
  # alternative implementations of the same symbols and must not be linked together.
  set(LIBUNIBREAK_SOURCES
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/unibreakbase.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/unibreakdef.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/linebreak.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/linebreakdata.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/linebreakdef.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/eastasianwidthdef.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/emojidef.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/graphemebreak.c
      ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/wordbreak.c)
  file(GLOB LIBUNIBREAK_PUBLIC_HEADERS ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/*.h
       ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src/*.h.in)
  list(FILTER LIBUNIBREAK_PUBLIC_HEADERS EXCLUDE REGEX "\\.h\\.in$")
  add_library(unibreak STATIC ${LIBUNIBREAK_SOURCES})
  target_include_directories(unibreak PUBLIC ${FFMEDIA3_LIBUNIBREAK_SOURCE}/src)
  install(TARGETS unibreak ARCHIVE DESTINATION lib)
  install(FILES ${LIBUNIBREAK_PUBLIC_HEADERS} DESTINATION include)

  # ------------------------------------------------------- pkg-config shims
  # Absolute paths keep meson (used by FriBidi and libass) from picking up host libraries.
  set(FF_PC_DIR ${FFMEDIA3_DEPS_PREFIX}/lib/pkgconfig)
  set(FF_INC ${FFMEDIA3_DEPS_PREFIX}/include)
  set(FF_LIB ${FFMEDIA3_DEPS_PREFIX}/lib)
  file(MAKE_DIRECTORY ${FF_PC_DIR})
  file(WRITE ${FF_PC_DIR}/freetype2.pc
    "Name: FreeType 2\n"
    "Description: A free, high-quality, and portable font engine.\n"
    "Version: 2.15.0\n"  # the release fetched by scripts/fetch-native-sources.sh (not its libtool version)
    "Libs: -L${FF_LIB} -lfreetype\n"
    "Libs.private: -lm\n"
    "Cflags: -I${FF_INC}/freetype2\n")
  file(WRITE ${FF_PC_DIR}/harfbuzz.pc
    "Name: harfbuzz\n"
    "Description: HarfBuzz text shaping library\n"
    "Version: 15.2.0\n"
    "Libs: -L${FF_LIB} -lharfbuzz\n"
    "Libs.private: -lm\n"
    "Cflags: -I${FF_INC}/harfbuzz\n")
  file(WRITE ${FF_PC_DIR}/libunibreak.pc
    "Name: libunibreak\n"
    "Description: Unicode line breaking library\n"
    "Version: 8.0.1\n"
    "Libs: -L${FF_LIB} -lunibreak\n"
    "Cflags: -I${FF_INC}\n")
endif()
