# The image engine for the Linux desktop app: the vendored stable-diffusion.cpp with the
# Android app's JNI wrapper (imagegen/src/main/cpp/sd_jni.cpp), compiled from where they live.
# CPU only. Built like the Android library: everything linked statically into one
# libalal-sd.so with hidden symbols, so its own copy of ggml never meets the one the chat
# engine (llama.cpp) brings, and both load in one process.
cmake_minimum_required(VERSION 3.22.1)
project("alal-sd" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()
set(CMAKE_PLATFORM_NO_VERSIONED_SONAME ON)
# Error messages name source files: without the folder this was built in.
get_filename_component(ALAL_BUILD_ROOT ${CMAKE_CURRENT_LIST_DIR}/../../.. ABSOLUTE)
add_compile_options(-ffile-prefix-map=${ALAL_BUILD_ROOT}/=)
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)

set(ALAL_ROOT ${CMAKE_CURRENT_LIST_DIR}/../../..)
set(SD_SRC  ${ALAL_ROOT}/stable-diffusion.cpp-vendor)
set(JNI_SRC ${ALAL_ROOT}/imagegen/src/main/cpp)

if(NOT JAVA_HOME)
    set(JAVA_HOME $ENV{JAVA_HOME})
endif()
if(NOT EXISTS ${JAVA_HOME}/include/jni.h)
    message(FATAL_ERROR "Pass -DJAVA_HOME=<jdk folder with include/jni.h>")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

# The same choices as the Android build (imagegen/src/main/cpp/CMakeLists.txt).
# A second copy of the image engine for the graphics card: the app loads it in place of
# the CPU one only when the person switches graphics on for images.
option(ALAL_SD_VULKAN "Build the image engine with the Vulkan backend" OFF)
if(ALAL_SD_VULKAN)
    set(SD_VULKAN ON CACHE BOOL "" FORCE)
    find_package(SPIRV-Headers CONFIG REQUIRED)
    # The backend includes <spirv/unified1/spirv.hpp> without naming the package's folder.
    get_target_property(ALAL_SPIRV_INCLUDE SPIRV-Headers::SPIRV-Headers INTERFACE_INCLUDE_DIRECTORIES)
    if(ALAL_SPIRV_INCLUDE)
        include_directories(SYSTEM ${ALAL_SPIRV_INCLUDE})
    endif()
endif()
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES    OFF CACHE BOOL "" FORCE)
set(SD_BUILD_PCH         OFF CACHE BOOL "" FORCE)
set(SD_OPENSSL           OFF CACHE BOOL "" FORCE)
set(SD_WEBP              OFF CACHE BOOL "" FORCE)
set(SD_WEBM              OFF CACHE BOOL "" FORCE)
# Not tuned to the build machine: the fixed x86-64 level with AVX2, FMA, F16C and BMI2
# (processors from about 2013 on). The app checks for these before it loads the library.
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
set(GGML_AVX              ON  CACHE BOOL "" FORCE)
set(GGML_AVX2             ON  CACHE BOOL "" FORCE)
set(GGML_FMA              ON  CACHE BOOL "" FORCE)
set(GGML_F16C             ON  CACHE BOOL "" FORCE)
set(GGML_BMI2             ON  CACHE BOOL "" FORCE)
set(GGML_AVX512           OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL       OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)

add_subdirectory(${SD_SRC} build-sd EXCLUDE_FROM_ALL)

add_library(${CMAKE_PROJECT_NAME} SHARED ${JNI_SRC}/sd_jni.cpp)
target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        ${JAVA_HOME}/include
        ${JAVA_HOME}/include/linux
        ${SD_SRC}/include)
# The wrapper is written against Android's jni.h, where AttachCurrentThread takes a JNIEnv**;
# the desktop JDK's takes a void**. The same pointer either way: let the compiler accept it.
target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE -fpermissive)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE stable-diffusion)
target_link_options(${CMAKE_PROJECT_NAME} PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,-Bsymbolic")
if(ALAL_SD_VULKAN)
    set_target_properties(${CMAKE_PROJECT_NAME} PROPERTIES OUTPUT_NAME alal-sd-vulkan)
    # Its entry points carry another class's name (ai.alal.desktop.images.SdGpuJni), so this build
    # and the CPU one can both be loaded and an image can be drawn again on the processor.
    foreach(fn nativeCreate nativeGenerate nativeCancel nativeFree nativeLastError)
        target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE
                Java_ai_alal_imagegen_SdJni_${fn}=Java_ai_alal_desktop_images_SdGpuJni_${fn})
    endforeach()
endif()
