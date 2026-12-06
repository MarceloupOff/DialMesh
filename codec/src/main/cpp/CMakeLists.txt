cmake_minimum_required(VERSION 3.22.1)
project(dialmesh_opus LANGUAGES C CXX)

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)

add_subdirectory(
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party/opus-1.5.2
    ${CMAKE_CURRENT_BINARY_DIR}/opus-build
    EXCLUDE_FROM_ALL
)

# Ensure real-time VoIP performance even in Debug APK builds
target_compile_options(opus PRIVATE -O2)

add_library(dialmesh_opus SHARED opus_jni.cpp)

target_link_libraries(dialmesh_opus PRIVATE Opus::opus log)

# Guarantee 16 KB ELF LOAD segment alignment for Android 15/16 (Samsung Galaxy S25)
target_link_options(dialmesh_opus PRIVATE "-Wl,-z,max-page-size=16384")
