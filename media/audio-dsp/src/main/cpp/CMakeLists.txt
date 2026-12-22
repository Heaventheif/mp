cmake_minimum_required(VERSION 3.22.1)
project(pitchshift LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(pitchshift SHARED pitch_jni.cpp)

target_include_directories(pitchshift PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/signalsmith-stretch
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/signalsmith-linear)

target_compile_options(pitchshift PRIVATE -O3 -fno-exceptions -fno-rtti -fvisibility=hidden)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(pitchshift PRIVATE -mno-outline-atomics)
endif()

target_link_options(pitchshift PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)


# NATIVE-1: a toolchain that misses the API-level library directory silently links
# the NDK's static libc.a into this .so, which then crashes in getauxval on dlopen.
set(NDK_API_LIB_DIR
    "${CMAKE_SYSROOT}/usr/lib/${CMAKE_LIBRARY_ARCHITECTURE}/${ANDROID_PLATFORM_LEVEL}")
if(NOT EXISTS "${NDK_API_LIB_DIR}/libc.so")
    message(FATAL_ERROR "NDK libc.so stub not found in ${NDK_API_LIB_DIR}")
endif()
target_link_directories(pitchshift BEFORE PRIVATE "${NDK_API_LIB_DIR}")

# Fail the build if the result does not depend on the system libc.
add_custom_command(TARGET pitchshift POST_BUILD
    COMMAND ${CMAKE_COMMAND}
        "-DREADELF=${CMAKE_READELF}"
        "-DLIB=$<TARGET_FILE:pitchshift>"
        -P "${CMAKE_CURRENT_SOURCE_DIR}/check_needed.cmake"
    VERBATIM)
