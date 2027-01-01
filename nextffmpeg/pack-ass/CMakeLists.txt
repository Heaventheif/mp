cmake_minimum_required(VERSION 3.22.1)
project(nextffmpeg_pack_ass CXX)

set(NEXTFFMPEG_PROFILE ass)
set(NEXTFFMPEG_LIBRARY_NAME nextffmpeg_ass)
set(NEXTFFMPEG_WITH_ASS ON)
set(NEXTFFMPEG_ASS_ONLY ON)
include("${CMAKE_CURRENT_SOURCE_DIR}/../core/src/main/cpp/pack.cmake")
