# Desktop only: a few lines of C that let the app point the process's error output away
# for a moment, while a bundled engine that cannot be told to stay silent starts up.
cmake_minimum_required(VERSION 3.16)
project(alal-quiet C)
# Error messages name source files: without the folder this was built in.
get_filename_component(ALAL_BUILD_ROOT ${CMAKE_CURRENT_LIST_DIR}/../../.. ABSOLUTE)
add_compile_options(-ffile-prefix-map=${ALAL_BUILD_ROOT}/=)

if(NOT JAVA_HOME)
    set(JAVA_HOME $ENV{JAVA_HOME})
endif()
if(NOT EXISTS ${JAVA_HOME}/include/jni.h)
    message(FATAL_ERROR "Pass -DJAVA_HOME=<jdk folder with include/jni.h>")
endif()

set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)
add_library(alal-quiet SHARED stderr_quiet.c)
target_include_directories(alal-quiet PRIVATE ${JAVA_HOME}/include ${JAVA_HOME}/include/linux)
