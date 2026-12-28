cmake_minimum_required(VERSION 3.22.1)

project("alal-sd" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# 16 KB page alignment, as for the llama module.
if(DEFINED ANDROID_ABI)
    add_link_options("-Wl,-z,max-page-size=16384")
endif()

# Everything is static and hidden: stable-diffusion.cpp carries its own patched ggml, which
# must never share symbols with the libggml*.so that llama.cpp ships in the same app.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_PCH OFF CACHE BOOL "" FORCE)
set(SD_OPENSSL OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
# ggml's own thread pool: no second OpenMP runtime next to llama's.
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
if(DEFINED ANDROID_ABI AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "" FORCE)
endif()

set(SD_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../stable-diffusion.cpp-vendor)
add_subdirectory(${SD_SRC} build-sd EXCLUDE_FROM_ALL)

add_library(${CMAKE_PROJECT_NAME} SHARED sd_jni.cpp)
target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE ${SD_SRC}/include
    # Only for jni_text.h and text_codec.h, which are header-only.
    ${CMAKE_CURRENT_LIST_DIR}/../../../../llama/src/main/cpp)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE stable-diffusion android log)
# Only the JNI entry points leave this library.
target_link_options(${CMAKE_PROJECT_NAME} PRIVATE "-Wl,--exclude-libs,ALL")
