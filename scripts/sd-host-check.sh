#!/usr/bin/env bash
# Check that an image model works with the vendored stable-diffusion.cpp, on this computer.
#
# Usage: scripts/sd-host-check.sh <model file> <out.ppm> [steps] [cfg] [size] [runs] [prompt]
#
# Builds tools/sd-host-check once (under the shared Gradle build lock, 2 jobs) and runs it with
# the same options the app uses. Prints open and per-picture times and writes the picture(s) as PPM.
#
# Environment (all optional):
#   CMAKE        cmake binary   (default: cmake on PATH, else the newest in the Android SDK)
#   SD_BUILD_DIR build folder   (default: <repo>/tools/sd-host-check/build, git-ignored)
#   GRADLE_LOCK  shared build lock file (default: /tmp/gradle-build.lock)
#   JOBS         compile jobs   (default: 2)
set -euo pipefail
if [[ $# -lt 2 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,13p' "$0"; exit 2; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CMAKE="${CMAKE:-$(command -v cmake || ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1)}"
[[ -x "$CMAKE" ]] || { echo "cmake not found (set CMAKE)" >&2; exit 3; }
BUILD="${SD_BUILD_DIR:-$ROOT/tools/sd-host-check/build}"
NINJA="$(dirname "$CMAKE")/ninja"; GEN=()
[[ -x "$NINJA" ]] && GEN=(-G Ninja "-DCMAKE_MAKE_PROGRAM=$NINJA")
flock "${GRADLE_LOCK:-/tmp/gradle-build.lock}" bash -c '
  set -e
  "$1" -S "$2" -B "$3" -DCMAKE_BUILD_TYPE=Release "${@:5}" >/dev/null
  "$1" --build "$3" -j "$4" >/dev/null' _ "$CMAKE" "$ROOT/tools/sd-host-check" "$BUILD" "${JOBS:-2}" "${GEN[@]}"
exec "$BUILD/sd-host-check" "$@"
