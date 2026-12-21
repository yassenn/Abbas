cmake_minimum_required(VERSION 3.22.1)

project("alal-llama" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)

set(CMAKE_C_FLAGS   "${CMAKE_C_FLAGS}"   CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS}" CACHE STRING "" FORCE)

# Android 15+ devices can use 16 KB memory pages, and Play refuses APKs whose
# native libraries declare smaller PT_LOAD alignment ("app is not 16 KB
# compatible"). Link every shared object here — llama, ggml, the JNI shim and
# the OpenMP runtime pulled in by the NDK — with 16 KB segment alignment.
if(DEFINED ANDROID_ABI)
    add_link_options("-Wl,-z,max-page-size=16384")
endif()

# --------------------------------------------------------------------------
# Platform-specific settings
# --------------------------------------------------------------------------

if(DEFINED ANDROID_ABI)
    message(STATUS "Detected Android ABI: ${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM")
        set(GGML_CPU_KLEIDIAI ON)
        set(GGML_OPENMP ON)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    else()
        message(FATAL_ERROR "Unsupported ABI: ${ANDROID_ABI}")
    endif()
endif()

# --------------------------------------------------------------------------
# Build llama.cpp from vendored source
# --------------------------------------------------------------------------

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../llama.cpp-vendor)
# The multimodal library (audio input for on-device speech recognition).
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
add_subdirectory(${LLAMA_SRC} build-llama)

# The vendored tree keeps a second, identical copy of the ggml headers next to llama.h.
# llama.h picks up that copy, so the multimodal library must use it too, or every ggml type
# is defined twice.
target_include_directories(mtmd BEFORE PRIVATE ${LLAMA_SRC}/include)

# --------------------------------------------------------------------------
# Alal LLM JNI library
# --------------------------------------------------------------------------

add_library(${CMAKE_PROJECT_NAME} SHARED
        llama_jni.cpp
        asr_jni.cpp
        asr_core.cpp
        chat_core.cpp)

target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE
        GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
        GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
        GGML_OPENMP=$<BOOL:${GGML_OPENMP}>
)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/tools/mtmd
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src)

target_link_libraries(${CMAKE_PROJECT_NAME}
        llama
        llama-common
        mtmd
        android
        log)