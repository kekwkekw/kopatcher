cmake_minimum_required(VERSION 3.22.1)
project(kopatcher LANGUAGES C)

add_library(kopatcher_host SHARED kopatcher_host.c)
target_include_directories(kopatcher_host PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../out/engine/android/include")
target_compile_options(kopatcher_host PRIVATE -std=c11)
target_link_options(kopatcher_host PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(kopatcher_host log dl)
