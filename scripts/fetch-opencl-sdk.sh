#!/usr/bin/env bash
# Fetches the Khronos OpenCL headers and builds the Khronos ICD loader for Android arm64, so a
# native build can compile and link against OpenCL. The loader is only linked against: the
# phone's own libOpenCL.so is used at run time and nothing from here is packaged.
#
#   scripts/fetch-opencl-sdk.sh [out-dir]      default: build/opencl-sdk
# Env: ANDROID_NDK (default: newest under $ANDROID_HOME/ndk), OPENCL_TAG (default v2024.10.24),
#      ANDROID_ABI (default arm64-v8a), ANDROID_PLATFORM (default android-26).
set -euo pipefail
out="$(mkdir -p "${1:-build/opencl-sdk}" && cd "${1:-build/opencl-sdk}" && pwd)"
tag="${OPENCL_TAG:-v2024.10.24}"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
ndk="${ANDROID_NDK:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}"
abi="${ANDROID_ABI:-arm64-v8a}"
cmake_bin="$(ls -d "$sdk"/cmake/*/bin 2>/dev/null | sort -V | tail -1)"
[ -n "$cmake_bin" ] && PATH="$cmake_bin:$PATH"
if [ -f "$out/lib/libOpenCL.so" ] && [ -f "$out/include/CL/cl.h" ]; then echo "$out"; exit 0; fi
src="$out/src"; mkdir -p "$src"
for repo in OpenCL-Headers OpenCL-ICD-Loader; do
  [ -d "$src/$repo" ] || git clone -q --depth 1 --branch "$tag" "https://github.com/KhronosGroup/$repo.git" "$src/$repo"
done
mkdir -p "$out/include" "$out/lib"
cp -r "$src/OpenCL-Headers/CL" "$out/include/"
cmake -S "$src/OpenCL-ICD-Loader" -B "$src/build-$abi" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$abi" -DANDROID_PLATFORM="${ANDROID_PLATFORM:-android-26}" -DANDROID_STL=c++_shared \
  -DOPENCL_ICD_LOADER_HEADERS_DIR="$out/include" -DBUILD_TESTING=OFF >/dev/null
cmake --build "$src/build-$abi" >/dev/null
cp "$src/build-$abi/libOpenCL.so" "$out/lib/"
echo "$out"
