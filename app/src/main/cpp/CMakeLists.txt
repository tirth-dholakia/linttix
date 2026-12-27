cmake_minimum_required(VERSION 3.22.1)
project(pty_bridge CXX)

add_library(pty_bridge SHARED pty_bridge.cpp)

target_compile_options(pty_bridge PRIVATE
    -std=c++17
    -Wall
    -Wextra
    # Only the JNIEXPORT entry points leave the library.
    -fvisibility=hidden)

target_link_libraries(pty_bridge PRIVATE log)

# 16 KB page-size devices (Android 15+): every LOAD segment has to be 16 KB
# aligned. NDK r28+ does this by default; spelled out so an older NDK cannot
# silently regress it.
target_link_options(pty_bridge PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
    # Keep the static C++ runtime's symbols inside the library: only the JNI
    # entry points are exported, so nothing can interpose on them.
    "-Wl,--exclude-libs,ALL")
