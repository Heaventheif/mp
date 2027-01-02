# Shared native build for the JNI bridge. Every pack module sets the inputs
# below and includes this file from its own CMakeLists.txt.
#
# Inputs:
#   NEXTFFMPEG_PROFILE       profile name under native/ffmpeg/output
#   NEXTFFMPEG_LIBRARY_NAME  output .so name (nextffmpeg or nextffmpeg_ass)
#   NEXTFFMPEG_WITH_ASS      ON when ass_jni.cpp is compiled into the library
#   NEXTFFMPEG_ASS_ONLY      ON for the standalone ASS library (no FFmpeg)

if(NOT DEFINED NEXTFFMPEG_PROFILE OR NOT DEFINED NEXTFFMPEG_LIBRARY_NAME)
    message(FATAL_ERROR "Set NEXTFFMPEG_PROFILE and NEXTFFMPEG_LIBRARY_NAME before including pack.cmake")
endif()
option(NEXTFFMPEG_WITH_ASS "Compile the libass JNI renderer into this library" OFF)
option(NEXTFFMPEG_ASS_ONLY "Build the standalone libass JNI library" OFF)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NEXTFFMPEG_CPP_DIR "${CMAKE_CURRENT_LIST_DIR}")
set(NEXTFFMPEG_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../..")
set(NEXTFFMPEG_DEPS "${NEXTFFMPEG_ROOT}/native/ffmpeg/output/${NEXTFFMPEG_PROFILE}/${ANDROID_ABI}")

if(NEXTFFMPEG_ASS_ONLY)
    set(NEXTFFMPEG_SOURCES "${NEXTFFMPEG_CPP_DIR}/ass_jni.cpp")
    add_library(${NEXTFFMPEG_LIBRARY_NAME} SHARED ${NEXTFFMPEG_SOURCES})
    target_include_directories(${NEXTFFMPEG_LIBRARY_NAME} PRIVATE "${NEXTFFMPEG_DEPS}/include")
    add_library(ass SHARED IMPORTED)
    set_target_properties(ass PROPERTIES IMPORTED_LOCATION "${NEXTFFMPEG_DEPS}/libass.so")
    target_link_libraries(${NEXTFFMPEG_LIBRARY_NAME} log android jnigraphics ass)
else()
    set(NEXTFFMPEG_LIBS avutil avcodec avformat swresample swscale)
    if(NEXTFFMPEG_WITH_ASS)
        list(APPEND NEXTFFMPEG_LIBS ass)
    endif()
    foreach(lib ${NEXTFFMPEG_LIBS})
        add_library(${lib} SHARED IMPORTED)
        set_target_properties(${lib} PROPERTIES
            IMPORTED_LOCATION "${NEXTFFMPEG_DEPS}/lib${lib}.so")
    endforeach()

    # Verified Lean 4 parsers, built by verification/build_android_verified.sh.
    set(NEXTFFMPEG_VERIFIED "${NEXTFFMPEG_DEPS}/libnextffmpeg_verified.a")
    set(NEXTFFMPEG_VERIFIED_READY FALSE)
    if(EXISTS "${NEXTFFMPEG_VERIFIED}")
        set(NEXTFFMPEG_VERIFIED_READY TRUE)
    endif()

    set(NEXTFFMPEG_SOURCES
        "${NEXTFFMPEG_CPP_DIR}/ffmpeg_jni.cpp"
        "${NEXTFFMPEG_CPP_DIR}/egl_surface_renderer.cpp"
        "${NEXTFFMPEG_CPP_DIR}/media_jni.cpp"
        "${NEXTFFMPEG_CPP_DIR}/extractor_core.cpp"
        "${NEXTFFMPEG_CPP_DIR}/extractor_jni.cpp")
    if(NEXTFFMPEG_WITH_ASS)
        list(APPEND NEXTFFMPEG_SOURCES "${NEXTFFMPEG_CPP_DIR}/ass_jni.cpp")
    endif()
    if(NEXTFFMPEG_VERIFIED_READY)
        list(APPEND NEXTFFMPEG_SOURCES "${NEXTFFMPEG_CPP_DIR}/verified_jni.cpp")
    endif()
    add_library(${NEXTFFMPEG_LIBRARY_NAME} SHARED ${NEXTFFMPEG_SOURCES})

    target_include_directories(${NEXTFFMPEG_LIBRARY_NAME} PRIVATE
        "${NEXTFFMPEG_DEPS}/include"
        "${NEXTFFMPEG_CPP_DIR}"
        "${NEXTFFMPEG_ROOT}/verification/bridge")
    set(NEXTFFMPEG_LINK_LIBS
        log
        android
        jnigraphics
        # OpenGL ES surface output for video frames (see egl_surface_renderer.h).
        EGL
        GLESv2
        m
        z
        ${NEXTFFMPEG_LIBS})
    if(NEXTFFMPEG_VERIFIED_READY)
        list(APPEND NEXTFFMPEG_LINK_LIBS "${NEXTFFMPEG_VERIFIED}")
    endif()
    target_link_libraries(${NEXTFFMPEG_LIBRARY_NAME} ${NEXTFFMPEG_LINK_LIBS})
    if(NEXTFFMPEG_VERIFIED_READY)
        # Drop unused Lean runtime sections and keep the verified symbols internal.
        target_link_options(${NEXTFFMPEG_LIBRARY_NAME} PRIVATE
            "-Wl,--gc-sections"
            "-Wl,--exclude-libs,libnextffmpeg_verified.a")
    endif()
endif()

# The JVM resolves only the JNIEXPORT entry points, which keep default
# visibility. Hiding everything else keeps the C++ symbols of this library out
# of the application's symbol namespace and shrinks the .so.
target_compile_options(${NEXTFFMPEG_LIBRARY_NAME} PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_options(${NEXTFFMPEG_LIBRARY_NAME} PRIVATE "-Wl,-z,max-page-size=16384")
