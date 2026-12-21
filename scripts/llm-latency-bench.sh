#!/usr/bin/env bash
# Build and run the multi-turn LLM latency benchmark on this machine.
#
# Usage: scripts/llm-latency-bench.sh --model <file.gguf> [benchmark options]
#
# Environment (all optional):
#   LLAMA_SRC   llama.cpp source tree          (default: <repo>/llama.cpp-vendor)
#   CORE_SRC    folder with chat_core.cpp/.h   (default: <repo>/llama/src/main/cpp)
#   BENCH_SRC   folder with bench.cpp          (default: <repo>/tools/llm-latency-bench)
#   BUILD_DIR   build output                   (default: <repo>/build/llm-latency-bench)
#   BENCH_JOBS  parallel compile jobs          (default: all cores)
#
# Benchmark options are passed through: --turns N --user-words N --system-words N
# --gen-tokens N --ctx N --threads N --threads-batch N --batch N --thinking --warm
#
# The conversation is synthetic filler text; nothing is sent anywhere. Host numbers are
# not phone numbers: use the ratios (reuse on/off, thread counts), not the absolute times.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LLAMA_SRC="${LLAMA_SRC:-$ROOT/llama.cpp-vendor}"
CORE_SRC="${CORE_SRC:-$ROOT/llama/src/main/cpp}"
BENCH_SRC="${BENCH_SRC:-$ROOT/tools/llm-latency-bench}"
BUILD_DIR="${BUILD_DIR:-$ROOT/build/llm-latency-bench}"

if [[ $# -eq 0 || "$1" == "-h" || "$1" == "--help" ]]; then
  sed -n '2,17p' "$0"; exit 0
fi

# cmake/ninja from the Android SDK when they are not on PATH.
if ! command -v cmake >/dev/null 2>&1; then
  for d in "${ANDROID_HOME:-$HOME/Android/Sdk}"/cmake/*/bin; do [[ -x "$d/cmake" ]] && PATH="$d:$PATH"; done
  export PATH
fi
GENERATOR=(); command -v ninja >/dev/null 2>&1 && GENERATOR=(-G Ninja)
mkdir -p "$(dirname "$BUILD_DIR")"

cmake "${GENERATOR[@]}" -S "$BENCH_SRC" -B "$BUILD_DIR" -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_SRC="$LLAMA_SRC" -DCORE_SRC="$CORE_SRC" >"$BUILD_DIR.configure.log" 2>&1 \
  || { echo "configure failed, see $BUILD_DIR.configure.log" >&2; exit 10; }
cmake --build "$BUILD_DIR" --target llm-latency-bench -j"${BENCH_JOBS:-$(nproc 2>/dev/null || echo 4)}" >"$BUILD_DIR.build.log" 2>&1 \
  || { echo "build failed, see $BUILD_DIR.build.log" >&2; tail -20 "$BUILD_DIR.build.log" >&2; exit 20; }

exec "$BUILD_DIR/llm-latency-bench" "$@"
