cmake_minimum_required(VERSION 3.22.1)
project(nextffmpeg_pack_full CXX)

set(NEXTFFMPEG_PROFILE full)
set(NEXTFFMPEG_LIBRARY_NAME nextffmpeg)
set(NEXTFFMPEG_WITH_ASS ON)
set(NEXTFFMPEG_ASS_ONLY OFF)
include("${CMAKE_CURRENT_SOURCE_DIR}/../core/src/main/cpp/pack.cmake")
