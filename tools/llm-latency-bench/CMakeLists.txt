cmake_minimum_required(VERSION 3.22)
project(llm-latency-bench LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

# LLAMA_SRC: a llama.cpp source tree. CORE_SRC: the folder holding chat_core.cpp/.h.
if(NOT LLAMA_SRC OR NOT CORE_SRC)
    message(FATAL_ERROR "Pass -DLLAMA_SRC=<llama.cpp dir> -DCORE_SRC=<dir with chat_core.cpp>")
endif()

set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
add_subdirectory(${LLAMA_SRC} llama-build)

add_executable(llm-latency-bench bench.cpp ${CORE_SRC}/chat_core.cpp)
target_include_directories(llm-latency-bench PRIVATE
    ${CORE_SRC} ${LLAMA_SRC} ${LLAMA_SRC}/common ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_link_libraries(llm-latency-bench PRIVATE llama llama-common)
