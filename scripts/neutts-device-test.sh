#!/usr/bin/env bash
# Run the NeuTTS Darija voice on a connected phone, in a side-by-side test install. Plays nothing.
#
# Usage: scripts/neutts-device-test.sh <voice dir> [out dir] [package]
#
# <voice dir> holds the files of the voice (names in NeuTtsPack.kt), the same folder a
# person picks in the app. [out dir] receives the spoken samples (raw 24 kHz float).
# [package] defaults to ai.alal.app.neutts (build with -PsideId=neutts). The real app is
# never touched: nothing is uninstalled, and the script refuses to run against ai.alal.app.
#
# Environment: CLIP (a base path: CLIP.f32 is a 16 kHz float recording and CLIP.txt what it
# says; a voice is then made from it on the phone), ASR_DIR (folder with the two Darija
# recognizer files, to also run the app's own test on that voice), VOICES
# (e.g. 0,4), TTS_THREADS (default 4), ADB, APK, TEST_APK. Prints timings; exit 0 = passed.
set -uo pipefail

if [[ $# -lt 1 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,14p' "$0"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FILES="$1"; OUTDIR="${2:-}"; PKG="${3:-ai.alal.app.neutts}"
[[ "$PKG" == "ai.alal.app" ]] && { echo "Refusing to run against the real app." >&2; exit 2; }
ADB="${ADB:-$(command -v adb || echo "$HOME/Android/Sdk/platform-tools/adb")}"
APK="${APK:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
TEST_APK="${TEST_APK:-$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
NAMES=(neutts-air-darija-v1.Q4_K_M.gguf neucodec-decoder-int8.onnx neucodec-encoder-int8.onnx neutts-voices.json espeak-ng-data-ar.zip)
for f in "${NAMES[@]}"; do [[ -f "$FILES/$f" ]] || { echo "Missing $FILES/$f" >&2; exit 2; }; done
[[ -f "$APK" && -f "$TEST_APK" ]] || { echo "Build the app and androidTest APKs first." >&2; exit 2; }

"$ADB" install --user 0 -r "$APK" >/dev/null || { echo "Could not install $APK" >&2; exit 3; }
"$ADB" install --user 0 -r "$TEST_APK" >/dev/null || { echo "Could not install $TEST_APK" >&2; exit 3; }

"$ADB" shell "run-as $PKG mkdir -p files/neutts-test" || { echo "Could not prepare the files folder of $PKG" >&2; exit 3; }
# send <file> <path under files/>: skips a large file that is already there.
send() {
  local size have tmp="/data/local/tmp/$(basename "$2")"
  size="$(stat -c %s -L "$1")"
  have="$("$ADB" shell "run-as $PKG stat -c %s files/$2" 2>/dev/null | tr -d '\r')"
  # Small files may change without changing size: always send them.
  [[ "$have" == "$size" && "$size" -gt 10000000 ]] && return 0
  # Pushed first, then piped through run-as: the app's own user has to create the file, and
  # streaming it straight in (adb exec-in) can lose the end of a large file.
  "$ADB" push "$1" "$tmp" >/dev/null \
    && "$ADB" shell "cat $tmp | run-as $PKG sh -c 'cat > files/$2'; rm -f $tmp" \
    && [[ "$("$ADB" shell "run-as $PKG stat -c %s files/$2" | tr -d '\r')" == "$size" ]] \
    || { echo "Could not copy $1 into $PKG" >&2; exit 3; }
}
for f in "${NAMES[@]}"; do send "$FILES/$f" "neutts-test/$f"; done
if [[ -n "${ASR_DIR:-}" ]]; then
  P=stt-packs/fihria-asr-0.6b-q4
  "$ADB" shell "run-as $PKG mkdir -p files/$P"
  send "$ASR_DIR"/fihria-asr-*-Q4_K_M.gguf "$P/model.gguf"
  send "$ASR_DIR"/mmproj-*.gguf "$P/mmproj.gguf"
  "$ADB" shell "run-as $PKG touch files/$P/.complete"
fi

if [[ -n "${CLIP:-}" ]]; then
  for e in f32 txt; do send "$CLIP.$e" "neutts-test/clip.$e"; done
fi

OUT="$("$ADB" shell am instrument -w -r ${TTS_THREADS:+-e tts_threads $TTS_THREADS} ${VOICES:+-e voices $VOICES} -e class ai.alal.app.NeuTtsDeviceTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1)"
echo "$OUT" | grep -E "INSTRUMENTATION_STATUS: (load_|voice|added_|stop_)|OK \(|FAILURES|Error|Exception|assum" | sed 's/INSTRUMENTATION_STATUS: //'
if [[ -n "$OUTDIR" ]]; then
  mkdir -p "$OUTDIR"
  "$ADB" exec-out "run-as $PKG tar cf - -C files neutts-out" | tar xf - -C "$OUTDIR"
fi
echo "$OUT" | grep -q "^OK (1 test)" && ! echo "$OUT" | grep -q "INSTRUMENTATION_STATUS_CODE: -3"
