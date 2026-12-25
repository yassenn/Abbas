# Alal's llama.cpp engine for the desktop: the vendored llama.cpp plus the Android app's
# JNI wrapper, compiled from where they live. CPU only.
#
# Pass -DJAVA_HOME=<jdk> so the JNI headers are found.
cmake_minimum_required(VERSION 3.22.1)

project("alal-llama" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

# Every library sits in one folder inside the app and finds the others next to itself.
set(CMAKE_BUILD_WITH_INSTALL_RPATH ON)
set(CMAKE_INSTALL_RPATH "$ORIGIN")
set(CMAKE_PLATFORM_NO_VERSIONED_SONAME ON)
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)

set(ALAL_ROOT ${CMAKE_CURRENT_LIST_DIR}/../..)
set(LLAMA_SRC ${ALAL_ROOT}/llama.cpp-vendor)
set(JNI_SRC   ${ALAL_ROOT}/llama/src/main/cpp)

if(NOT JAVA_HOME)
    set(JAVA_HOME $ENV{JAVA_HOME})
endif()
if(NOT EXISTS ${JAVA_HOME}/include/jni.h)
    message(FATAL_ERROR "Pass -DJAVA_HOME=<jdk folder with include/jni.h>")
endif()

# The same choices as the Android build: one CPU library per instruction set, picked when
# the app starts, so the package runs on any x86-64 computer and still uses AVX2/AVX-512.
set(BUILD_SHARED_LIBS       ON  CACHE BOOL "" FORCE)
set(GGML_NATIVE             OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL         ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS   ON  CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE          OFF CACHE BOOL "" FORCE)
# No dependency on a system OpenMP runtime; ggml uses its own thread pool.
set(GGML_OPENMP             OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON      ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD        ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS       OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS       OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP         OFF CACHE BOOL "" FORCE)
# No network code in the engine.
set(LLAMA_CURL              OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL           OFF CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_SRC} build-llama)

# The vendored tree keeps a second copy of the ggml headers next to llama.h; the multimodal
# library must use that copy too (same note as in the Android CMake file).
target_include_directories(mtmd BEFORE PRIVATE ${LLAMA_SRC}/include)

add_library(${CMAKE_PROJECT_NAME} SHARED
        ${JNI_SRC}/llama_jni.cpp
        ${JNI_SRC}/asr_jni.cpp
        ${JNI_SRC}/asr_core.cpp
        ${JNI_SRC}/chat_core.cpp
        quiet.cpp)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/shim
        ${JAVA_HOME}/include
        ${JAVA_HOME}/include/linux
        ${JNI_SRC}
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/tools/mtmd
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src)

# Nothing from the JNI sources is printed (see quiet_log.h).
target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE -include ${CMAKE_CURRENT_LIST_DIR}/quiet_log.h)

target_link_libraries(${CMAKE_PROJECT_NAME} llama llama-common mtmd)
