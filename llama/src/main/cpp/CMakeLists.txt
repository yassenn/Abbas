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
        chat_core.cpp
        tts_jni.cpp
        tts_core.cpp
        tts_phonemes.cpp)

# --------------------------------------------------------------------------
# espeak-ng (GPL-3.0-or-later), only for the phonemes of the NeuTTS Darija voice.
# The source is not in this repository: scripts/vendor-espeak.sh fetches it into
# third_party/espeak-ng. Without it everything builds, and that voice reports that
# it is not available.
# --------------------------------------------------------------------------
set(ESPEAK_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/espeak-ng)
if(EXISTS ${ESPEAK_SRC}/src/libespeak-ng/espeak_api.c)
    message(STATUS "espeak-ng found: the NeuTTS Darija voice is built in")
    set(ESPEAK_LIB ${ESPEAK_SRC}/src/libespeak-ng)
    set(ESPEAK_UCD ${ESPEAK_SRC}/src/ucd-tools/src)
    file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/espeak-config/config.h
"#define HAVE_MKSTEMP 1
#define USE_ASYNC 0
#define USE_KLATT 0
#define USE_LIBPCAUDIO 0
#define USE_LIBSONIC 0
#define USE_MBROLA 0
#define USE_SPEECHPLAYER 0
#define PACKAGE_VERSION \"1.52.0\"
")
    add_library(alal-espeak STATIC
            ${ESPEAK_LIB}/common.c ${ESPEAK_LIB}/mnemonics.c ${ESPEAK_LIB}/error.c ${ESPEAK_LIB}/ieee80.c
            ${ESPEAK_LIB}/compiledata.c ${ESPEAK_LIB}/compiledict.c
            ${ESPEAK_LIB}/dictionary.c ${ESPEAK_LIB}/encoding.c ${ESPEAK_LIB}/intonation.c ${ESPEAK_LIB}/langopts.c
            ${ESPEAK_LIB}/numbers.c ${ESPEAK_LIB}/phoneme.c ${ESPEAK_LIB}/phonemelist.c ${ESPEAK_LIB}/readclause.c
            ${ESPEAK_LIB}/setlengths.c ${ESPEAK_LIB}/soundicon.c ${ESPEAK_LIB}/spect.c ${ESPEAK_LIB}/ssml.c
            ${ESPEAK_LIB}/synthdata.c ${ESPEAK_LIB}/synthesize.c ${ESPEAK_LIB}/tr_languages.c ${ESPEAK_LIB}/translate.c
            ${ESPEAK_LIB}/translateword.c ${ESPEAK_LIB}/voices.c ${ESPEAK_LIB}/wavegen.c ${ESPEAK_LIB}/speech.c
            ${ESPEAK_LIB}/espeak_api.c
            ${ESPEAK_UCD}/case.c ${ESPEAK_UCD}/categories.c ${ESPEAK_UCD}/ctype.c ${ESPEAK_UCD}/proplist.c
            ${ESPEAK_UCD}/scripts.c ${ESPEAK_UCD}/tostring.c)
    target_include_directories(alal-espeak PRIVATE
            ${CMAKE_CURRENT_BINARY_DIR}/espeak-config ${ESPEAK_SRC}/src/include ${ESPEAK_SRC}/src/include/compat
            ${ESPEAK_UCD}/include ${ESPEAK_LIB})
    target_compile_definitions(alal-espeak PRIVATE LIBESPEAK_NG_EXPORT=1 "PATH_ESPEAK_DATA=\"/nonexistent\"")
    target_compile_options(alal-espeak PRIVATE -fPIC -fvisibility=hidden -fwrapv -w)
    target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE ALAL_TTS_ESPEAK)
    target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE ${ESPEAK_SRC}/src/include)
    target_link_libraries(${CMAKE_PROJECT_NAME} alal-espeak)
else()
    message(STATUS "espeak-ng not found (run scripts/vendor-espeak.sh): building without the NeuTTS Darija voice")
endif()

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