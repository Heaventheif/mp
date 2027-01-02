# Builds the FFMedia3 native libraries against prebuilt static FFmpeg builds (and libass, for
# the subtitle renderer) produced by scripts/build-native.sh.
#
# One library per feature, and each feature is built against an FFmpeg that contains only what
# the feature needs: that is what lets a project that uses, say, only FFmpeg's audio decoding
# ship no video decoder. A project builds and packages only the libraries whose Gradle modules
# it depends on.
#
#   libffmedia3_extractor.so  : containers, track information and bitmap subtitles
#                          (JNI for io.ffmedia3.extractor.internal.ExtractorNative); libavformat + libavcodec
#   libffmedia3_audio.so  : audio decoding (JNI for io.ffmedia3.audio.internal.AudioNative)
#   libffmedia3_video.so  : video decoding and rendering (JNI for io.ffmedia3.video.internal.VideoNative)
#   libffmedia3_ass.so    : libass subtitle rendering (JNI for io.ffmedia3.ass.internal.LibassNative)
#
# The libraries share no source files, and only the header-only helpers in common/ (compiled
# into each). None may call the code of another: each is linked with --no-undefined and exports
# nothing but JNI_OnLoad (jni_exports.map).
cmake_minimum_required(VERSION 3.22.1)
project(ffmedia3 C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
# FFmpeg's headers require this for C++ (INT64_C and friends).
add_compile_definitions(__STDC_CONSTANT_MACROS __STDC_LIMIT_MACROS)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(FFMEDIA3_DEPS_PREFIX "" CACHE PATH "Prefix holding ffmpeg-<feature>/ and the subtitle dependencies")
set(FFMEDIA3_ENABLE_EXTRACTOR ON CACHE BOOL "Build libffmedia3_extractor.so")
set(FFMEDIA3_ENABLE_AUDIO ON CACHE BOOL "Build libffmedia3_audio.so")
set(FFMEDIA3_ENABLE_VIDEO ON CACHE BOOL "Build libffmedia3_video.so")
set(FFMEDIA3_ENABLE_SUBTITLES ON CACHE BOOL "Build libffmedia3_ass.so")
# The FFmpeg build of a feature lives in <deps prefix>/ffmpeg-<feature>, a different build for
# each (see scripts/build-native.sh); FFMEDIA3_<FEATURE>_FFMPEG_PREFIX points elsewhere if
# needed. FFMEDIA3_HOST_FFMPEG_PREFIX, when set, is used for every feature (the host tests run
# against one FFmpeg build).
set(FFMEDIA3_HOST_FFMPEG_PREFIX "" CACHE PATH "One FFmpeg prefix for every feature (host tests)")
# Debian and Ubuntu install libraries of the host architecture under lib/<arch>-<os> (x86_64-linux-gnu,
# aarch64-linux-gnu); CMake names that directory for the host, and leaves this empty elsewhere.
# (The Android build names the target here instead; the directories added below do not exist
# under an Android prefix, which makes no difference to it.)
set(FFMEDIA3_HOST_MULTIARCH "${CMAKE_LIBRARY_ARCHITECTURE}")
# Source directory of the libass being linked (the system font provider uses libass' internal
# font-provider API, which is not installed with the library).
set(FFMEDIA3_LIBASS_SOURCE "" CACHE PATH "libass source directory (contains ass_fontselect.h)")
set(FFMEDIA3_BUILD_HOST_TESTS OFF CACHE BOOL "Build the host-side test executables")

# ---------------------------------------------------------------------------------------------
# Feature cores: the code of a feature without JNI, as a static library.
#   ffmedia3_feature_core(<feature> <ffmpeg library>... SOURCES <source>...)
# The FFmpeg libraries are looked up in the feature's own FFmpeg prefix.
function(ffmedia3_feature_core feature)
    string(TOUPPER "${feature}" FEATURE)
    set(arguments ${ARGN})
    list(FIND arguments SOURCES sources_at)
    if(sources_at LESS 1)
        message(FATAL_ERROR "ffmedia3_feature_core(${feature}): expected FFmpeg libraries, then SOURCES and the sources")
    endif()
    list(SUBLIST arguments 0 ${sources_at} ffmpeg_libraries)
    math(EXPR sources_from "${sources_at} + 1")
    set(sources)
    list(SUBLIST arguments ${sources_from} -1 sources)
    set(prefix "${FFMEDIA3_DEPS_PREFIX}/ffmpeg-${feature}")
    if(FFMEDIA3_HOST_FFMPEG_PREFIX)
        set(prefix "${FFMEDIA3_HOST_FFMPEG_PREFIX}")
    endif()
    set(FFMEDIA3_${FEATURE}_FFMPEG_PREFIX "${prefix}" CACHE PATH "Prefix of the static FFmpeg build for ${feature}")
    # lib/ as the Android build installs it, or lib/<triplet>/ as a desktop distribution does.
    set(libdirs "${FFMEDIA3_${FEATURE}_FFMPEG_PREFIX}/lib")
    if(FFMEDIA3_HOST_MULTIARCH)
      list(APPEND libdirs "${FFMEDIA3_${FEATURE}_FFMPEG_PREFIX}/lib/${FFMEDIA3_HOST_MULTIARCH}")
    endif()
    set(libraries)
    foreach(name IN LISTS ffmpeg_libraries)
        # the NDK toolchain re-roots searches into its sysroot; disable that for our prefix
        find_library(FFMEDIA3_${FEATURE}_LIB_${name} ${name} PATHS ${libdirs} NO_DEFAULT_PATH NO_CMAKE_FIND_ROOT_PATH)
        if(NOT FFMEDIA3_${FEATURE}_LIB_${name})
            message(FATAL_ERROR "Missing static FFmpeg library lib${name}.a under ${FFMEDIA3_${FEATURE}_FFMPEG_PREFIX}; run scripts/build-native.sh")
        endif()
        list(APPEND libraries ${FFMEDIA3_${FEATURE}_LIB_${name}})
    endforeach()
    set(FFMEDIA3_${FEATURE}_FFMPEG_LIBRARIES ${libraries} PARENT_SCOPE)
    add_library(ffmedia3_${feature}_core STATIC ${sources})
    set(includes ${FFMEDIA3_${FEATURE}_FFMPEG_PREFIX}/include)
    if(FFMEDIA3_HOST_MULTIARCH)
      list(APPEND includes ${FFMEDIA3_${FEATURE}_FFMPEG_PREFIX}/include/${FFMEDIA3_HOST_MULTIARCH})
    endif()
    target_include_directories(ffmedia3_${feature}_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR} ${includes})
    target_compile_options(ffmedia3_${feature}_core PRIVATE -Wall -Wextra -Wno-unused-parameter -fvisibility=hidden
        -ffunction-sections -fdata-sections $<$<COMPILE_LANGUAGE:CXX>:-fvisibility-inlines-hidden>)
    if(ANDROID)
        target_link_libraries(ffmedia3_${feature}_core INTERFACE android log)
    endif()
endfunction()

ffmedia3_feature_core(extractor avformat avcodec avutil SOURCES
    extractor/demuxer.cc extractor/stream_mime.cc extractor/subtitle_decoder.cc)
ffmedia3_feature_core(audio avcodec swresample avutil SOURCES
    audio/audio_decoder.cc audio/audio_mime.cc)
ffmedia3_feature_core(video avcodec swscale avutil SOURCES
    video/video_decoder.cc video/video_mime.cc video/frame_scaler.cc video/picture_size.c
    video/frame_table.c video/nal_stream.c video/gl_renderer.cc)

# ---------------------------------------------------------------------------------------------
# The JNI libraries (Android only: the JNI shells need the Android/JDK headers)
if(ANDROID)
  # -Wl,--no-undefined: a library that needed a symbol of another feature fails to link here
  #   instead of failing to load on a device.
  # -Wl,-z,max-page-size=16384: devices with 16 KiB pages (Android 15+) load shared objects that
  #   are aligned to 4 KiB only in a compatibility mode.
  # The version script leaves JNI_OnLoad as the only exported symbol.
  # -Wno-write-strings: the NDK's JNINativeMethod takes char* names, so the table's literals warn.
  set(FFMEDIA3_LINK_FLAGS
      "-Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined -Wl,-z,max-page-size=16384 -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/jni_exports.map")

  # The JNI shared library `ffmedia3_<name>` from `source`, on the static core `ffmedia3_<name>_core`.
  function(ffmedia3_jni_library name source)
    string(TOUPPER "${name}" NAME)
    add_library(ffmedia3_${name} SHARED ${source})
    set_target_properties(ffmedia3_${name} PROPERTIES OUTPUT_NAME ffmedia3_${name})
    target_compile_options(ffmedia3_${name} PRIVATE -Wall -Wno-unused-parameter -Wno-write-strings -fvisibility=hidden)
    target_link_libraries(ffmedia3_${name} PRIVATE ffmedia3_${name}_core ${ARGN}
        -Wl,--start-group ${FFMEDIA3_${NAME}_FFMPEG_LIBRARIES} -Wl,--end-group m)
    set_target_properties(ffmedia3_${name} PROPERTIES LINK_FLAGS "${FFMEDIA3_LINK_FLAGS}")
    install(TARGETS ffmedia3_${name} LIBRARY DESTINATION .)
  endfunction()

  if(FFMEDIA3_ENABLE_EXTRACTOR)
    ffmedia3_jni_library(extractor extractor/extractor_jni.cpp)
  endif()
  if(FFMEDIA3_ENABLE_AUDIO)
    ffmedia3_jni_library(audio audio/audio_jni.cpp)
  endif()
  if(FFMEDIA3_ENABLE_VIDEO)
    ffmedia3_jni_library(video video/video_jni.cpp EGL GLESv3 jnigraphics)
    # FFmpeg's libavcodec references libdav1d, so link it after the FFmpeg libraries
    if(FFMEDIA3_ENABLE_DAV1D)
      target_link_libraries(ffmedia3_video PRIVATE ${FFMEDIA3_DEPS_PREFIX}/lib/libdav1d.a)
    endif()
  endif()

  # ---------------------------------------------------------------------------------------------
  # libffmedia3_ass.so
  if(FFMEDIA3_ENABLE_SUBTITLES)
    set(ASS_LIBRARIES
        ${FFMEDIA3_DEPS_PREFIX}/lib/libass.a
        ${FFMEDIA3_DEPS_PREFIX}/lib/libharfbuzz.a
        ${FFMEDIA3_DEPS_PREFIX}/lib/libfribidi.a
        ${FFMEDIA3_DEPS_PREFIX}/lib/libfreetype.a
        ${FFMEDIA3_DEPS_PREFIX}/lib/libunibreak.a)
    foreach(lib IN LISTS ASS_LIBRARIES)
      if(NOT EXISTS ${lib})
        message(FATAL_ERROR "Missing static library ${lib}; run scripts/build-native.sh (subtitles)")
      endif()
    endforeach()
    if(NOT FFMEDIA3_LIBASS_SOURCE)
      message(FATAL_ERROR "Set FFMEDIA3_LIBASS_SOURCE to libass' source directory (native/sources/libass/libass)")
    endif()
    add_library(ffmedia3_ass SHARED ass/ass_jni.cpp ass/ass_renderer.cc ass/ass_font_provider.c
        ass/font_cmap.c)
    set_target_properties(ffmedia3_ass PROPERTIES OUTPUT_NAME ffmedia3_ass)
    target_include_directories(ffmedia3_ass PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${FFMEDIA3_DEPS_PREFIX}/include
        ${FFMEDIA3_DEPS_PREFIX}/include/freetype2 ${FFMEDIA3_LIBASS_SOURCE})
    target_compile_options(ffmedia3_ass PRIVATE -Wall -Wno-unused-parameter -Wno-write-strings -fvisibility=hidden
        -ffunction-sections -fdata-sections)
    target_link_libraries(ffmedia3_ass PRIVATE
        -Wl,--start-group ${ASS_LIBRARIES} -Wl,--end-group
        android log jnigraphics)
    set_target_properties(ffmedia3_ass PROPERTIES LINK_FLAGS "${FFMEDIA3_LINK_FLAGS}")
    install(TARGETS ffmedia3_ass LIBRARY DESTINATION .)
  endif()
endif()

# ---------------------------------------------------------------------------------------------
# Host test harness (no JNI; exercises the cores directly on a desktop OS)
set(FFMEDIA3_HOST_GL_TESTS OFF CACHE BOOL "Build the GL renderer host test (needs EGL/GLESv2, e.g. Mesa)")
set(FFMEDIA3_HOST_GL_PREFIX "" CACHE PATH "Prefix of the host EGL/GLESv2 headers and libraries")

if(FFMEDIA3_BUILD_HOST_TESTS AND FFMEDIA3_HOST_GL_TESTS)
  # The renderer is compiled once more, into the test, with FFMEDIA3_GL_HOST: the copy in
  # ffmedia3_video_core is the one without EGL/GLES (or the Android one), which has no
  # renderOffscreen. The test's own objects come first, so the core's copy is not linked in.
  add_executable(ffmedia3_gl_host_test host/gl_host_test.cc video/gl_renderer.cc)
  target_compile_definitions(ffmedia3_gl_host_test PRIVATE FFMEDIA3_GL_HOST=1)
  # Debian and Ubuntu install the EGL/GLESv2 headers under include/<multiarch>.
  set(_gl_includes ${FFMEDIA3_HOST_GL_PREFIX}/include)
  if(FFMEDIA3_HOST_MULTIARCH)
    list(APPEND _gl_includes ${FFMEDIA3_HOST_GL_PREFIX}/include/${FFMEDIA3_HOST_MULTIARCH})
  endif()
  target_include_directories(ffmedia3_gl_host_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}
      ${FFMEDIA3_VIDEO_FFMPEG_PREFIX}/include ${_gl_includes})
  # The GL libraries are looked up by name in the prefix's lib/ and lib/<multiarch>.
  set(_gl_lib_dirs ${FFMEDIA3_HOST_GL_PREFIX}/lib)
  if(FFMEDIA3_HOST_MULTIARCH)
    list(APPEND _gl_lib_dirs ${FFMEDIA3_HOST_GL_PREFIX}/lib/${FFMEDIA3_HOST_MULTIARCH})
  endif()
  # (NAMES with the versioned file as well: a system without the -dev package has only libEGL.so.1.)
  find_library(HOST_LIB_EGL NAMES EGL libEGL.so.1 PATHS ${_gl_lib_dirs} NO_DEFAULT_PATH)
  find_library(HOST_LIB_GLESV2 NAMES GLESv2 libGLESv2.so.2 PATHS ${_gl_lib_dirs} NO_DEFAULT_PATH)
  # Compiled and linked with AddressSanitizer, like the host harness below.
  target_compile_options(ffmedia3_gl_host_test PRIVATE -g -fsanitize=address -fno-omit-frame-pointer)
  target_link_options(ffmedia3_gl_host_test PRIVATE -fsanitize=address)
  target_link_libraries(ffmedia3_gl_host_test PRIVATE ffmedia3_extractor_core ffmedia3_video_core
      -Wl,--start-group ${FFMEDIA3_EXTRACTOR_FFMPEG_LIBRARIES} ${FFMEDIA3_VIDEO_FFMPEG_LIBRARIES} -Wl,--end-group
      ${HOST_LIB_EGL} ${HOST_LIB_GLESV2}
      pthread m)
endif()

if(FFMEDIA3_BUILD_HOST_TESTS)
  add_executable(ffmedia3_host_test host/host_test.cc)
  # The host FFmpeg prefix is built with AddressSanitizer, so the harness matches it.
  target_compile_options(ffmedia3_host_test PRIVATE -g -fsanitize=address -fno-omit-frame-pointer)
  target_link_options(ffmedia3_host_test PRIVATE -fsanitize=address)
  target_link_libraries(ffmedia3_host_test PRIVATE ffmedia3_extractor_core ffmedia3_audio_core ffmedia3_video_core
      -Wl,--start-group ${FFMEDIA3_EXTRACTOR_FFMPEG_LIBRARIES} ${FFMEDIA3_AUDIO_FFMPEG_LIBRARIES}
      ${FFMEDIA3_VIDEO_FFMPEG_LIBRARIES} -Wl,--end-group pthread m)
  # Optional: a host libass build (scripts/build-native.sh --host) enables the "ass" command.
  if(FFMEDIA3_HOST_ASS_PREFIX)
    if(NOT FFMEDIA3_LIBASS_SOURCE)
      message(FATAL_ERROR "Set FFMEDIA3_LIBASS_SOURCE to libass' source directory for the host tests")
    endif()
    # Debian-style hosts install into lib/<triplet>; search both locations.
    set(_host_lib_dirs ${FFMEDIA3_HOST_ASS_PREFIX}/lib)
    if(FFMEDIA3_HOST_MULTIARCH)
      list(APPEND _host_lib_dirs ${FFMEDIA3_HOST_ASS_PREFIX}/lib/${FFMEDIA3_HOST_MULTIARCH})
    endif()
    # The system font provider uses libass-internal symbols, which the shared library does not
    # export: the static library is required.
    set(_saved_suffixes ${CMAKE_FIND_LIBRARY_SUFFIXES})
    set(CMAKE_FIND_LIBRARY_SUFFIXES .a)
    find_library(HOST_LIB_ASS ass PATHS ${_host_lib_dirs} NO_DEFAULT_PATH)
    set(CMAKE_FIND_LIBRARY_SUFFIXES ${_saved_suffixes})
    # (NAMES with the versioned file as well: without the -dev package of a library a system has
    # only lib<name>.so.<major> of it.) A library the prefix does not have at all is taken from
    # the desktop itself.
    function(ffmedia3_host_lib variable name versioned)
        find_library(${variable} NAMES ${name} ${versioned} PATHS ${_host_lib_dirs} NO_DEFAULT_PATH)
        if(NOT ${variable})
            find_library(${variable} NAMES ${name} ${versioned})
        endif()
    endfunction()
    ffmedia3_host_lib(HOST_LIB_HARFBUZZ harfbuzz libharfbuzz.so.0)
    ffmedia3_host_lib(HOST_LIB_FRIBIDI fribidi libfribidi.so.0)
    ffmedia3_host_lib(HOST_LIB_FREETYPE freetype libfreetype.so.6)
    # libunibreak may also be the desktop's own shared library.
    ffmedia3_host_lib(HOST_LIB_UNIBREAK unibreak libunibreak.so.6)
    # A host libass may have been built with fontconfig (the Android one is not).
    find_library(HOST_LIB_FONTCONFIG fontconfig)
    # FreeType's headers: under the prefix (include/freetype2, or include/<multiarch>/freetype2
    # as Debian and Ubuntu install them), and, when the library was taken from the desktop
    # itself, where the desktop keeps them.
    set(_host_ass_includes ${FFMEDIA3_HOST_ASS_PREFIX}/include)
    if(FFMEDIA3_HOST_MULTIARCH)
      list(APPEND _host_ass_includes ${FFMEDIA3_HOST_ASS_PREFIX}/include/${FFMEDIA3_HOST_MULTIARCH})
    endif()
    find_path(HOST_FREETYPE_INCLUDE_DIR ft2build.h PATH_SUFFIXES freetype2
        PATHS ${_host_ass_includes} NO_DEFAULT_PATH)
    if(NOT HOST_FREETYPE_INCLUDE_DIR)
      find_path(HOST_FREETYPE_INCLUDE_DIR ft2build.h PATH_SUFFIXES freetype2)
    endif()
    if(NOT HOST_FREETYPE_INCLUDE_DIR)
      message(FATAL_ERROR "FreeType's headers (ft2build.h) were not found; install the FreeType development package")
    endif()
    target_include_directories(ffmedia3_host_test PRIVATE ${_host_ass_includes}
        ${HOST_FREETYPE_INCLUDE_DIR} ${FFMEDIA3_LIBASS_SOURCE})
    target_sources(ffmedia3_host_test PRIVATE ass/ass_renderer.cc ass/ass_font_provider.c ass/font_cmap.c)
    target_link_libraries(ffmedia3_host_test PRIVATE
        ${HOST_LIB_ASS} ${HOST_LIB_HARFBUZZ} ${HOST_LIB_FRIBIDI} ${HOST_LIB_FREETYPE} ${HOST_LIB_UNIBREAK}
        ${HOST_LIB_FONTCONFIG})
    target_compile_definitions(ffmedia3_host_test PRIVATE FFMEDIA3_HOST_HAS_LIBASS=1)
  endif()
endif()
