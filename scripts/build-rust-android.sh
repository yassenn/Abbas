#!/usr/bin/env bash
# Build a Rust cdylib crate for Android ABIs with cargo-ndk (project-agnostic).
#
# Usage: scripts/build-rust-android.sh <crate-dir> <out-dir> [abi ...]
#   crate-dir  directory holding Cargo.toml
#   out-dir    receives <abi>/lib<name>.so (a jniLibs layout)
#   abi        arm64-v8a (default), armeabi-v7a, x86_64, x86
#
# Environment:
#   ANDROID_NDK_HOME  NDK to use (default: newest under $ANDROID_HOME/ndk or ~/Android/Sdk/ndk)
#   ANDROID_PLATFORM  minimum API level (default 26)
#   CARGO_PROFILE     release (default) or dev
#   HOST=1            also build the crate for this machine (for JVM unit tests)
#
# Exit codes: 0 ok · 2 usage · 10 missing tool · 20 build failed
set -euo pipefail

[[ $# -ge 2 ]] || { sed -n '2,15p' "$0"; exit 2; }
CRATE="$(cd "$1" && pwd)"; OUT="$2"; shift 2
ABIS=("$@"); [[ ${#ABIS[@]} -gt 0 ]] || ABIS=(arm64-v8a)

export PATH="$HOME/.cargo/bin:$PATH"
command -v cargo >/dev/null || { echo "cargo not found: install Rust from https://rustup.rs" >&2; exit 10; }
cargo ndk --version >/dev/null 2>&1 || { echo "cargo-ndk not found: run 'cargo install cargo-ndk'" >&2; exit 10; }

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
  ANDROID_NDK_HOME="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "${ANDROID_NDK_HOME:-}" ]] || { echo "Android NDK not found: set ANDROID_NDK_HOME" >&2; exit 10; }
export ANDROID_NDK_HOME

declare -A TRIPLE=([arm64-v8a]=aarch64-linux-android [armeabi-v7a]=armv7-linux-androideabi [x86_64]=x86_64-linux-android [x86]=i686-linux-android)
INSTALLED="$(rustup target list --installed 2>/dev/null || true)"
TARGETS=()
for abi in "${ABIS[@]}"; do
  t="${TRIPLE[$abi]:-}"
  [[ -n "$t" ]] || { echo "Unknown ABI: $abi" >&2; exit 2; }
  grep -qx "$t" <<<"$INSTALLED" || { echo "Rust target $t missing: run 'rustup target add $t'" >&2; exit 10; }
  TARGETS+=(-t "$abi")
done

PROFILE_FLAG=(--release); [[ "${CARGO_PROFILE:-release}" == "dev" ]] && PROFILE_FLAG=()
mkdir -p "$OUT"
cd "$CRATE"
cargo ndk "${TARGETS[@]}" --platform "${ANDROID_PLATFORM:-26}" -o "$OUT" build "${PROFILE_FLAG[@]}" || exit 20
if [[ "${HOST:-0}" == "1" ]]; then
  cargo build "${PROFILE_FLAG[@]}" || exit 20
fi
for abi in "${ABIS[@]}"; do ls -l "$OUT/$abi"/*.so; done
