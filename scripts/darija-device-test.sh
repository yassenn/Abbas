#!/usr/bin/env bash
# Run the Darija recognizer and voice on a connected phone, in a side-by-side test install.
#
# Usage: scripts/darija-device-test.sh <files dir> [package]
#
# <files dir> must hold:
#   model.gguf, mmproj.gguf          the recognizer (fihrIA-ASR 0.6B Q4_K_M and its projector)
#   clip.f32, clip.expect            a 16 kHz mono float recording and the words it should give
#   voice-raw/model.onnx, voice-raw/model.onnx.json, voice-raw/espeak-ng-data.tar.bz2
# [package] defaults to ai.alal.app.darija (build with -PsideId=darija). The real app is
# never touched: nothing is uninstalled, and the script refuses to run against ai.alal.app.
#
# Environment: ASR_THREADS (recognizer threads to try; default: what the app uses), ADB (default: adb on PATH or the Android SDK's), APK and TEST_APK (default:
# the debug outputs under app/build). Prints timings and the test result; exit 0 = passed.
set -uo pipefail

if [[ $# -lt 1 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,13p' "$0"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FILES="$1"; PKG="${2:-ai.alal.app.darija}"
[[ "$PKG" == "ai.alal.app" ]] && { echo "Refusing to run against the real app." >&2; exit 2; }
ADB="${ADB:-$(command -v adb || echo "$HOME/Android/Sdk/platform-tools/adb")}"
APK="${APK:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
TEST_APK="${TEST_APK:-$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
for f in model.gguf mmproj.gguf clip.f32 clip.expect voice-raw/model.onnx voice-raw/model.onnx.json voice-raw/espeak-ng-data.tar.bz2; do
  [[ -f "$FILES/$f" ]] || { echo "Missing $FILES/$f" >&2; exit 2; }
done
[[ -f "$APK" && -f "$TEST_APK" ]] || { echo "Build the app and androidTest APKs first." >&2; exit 2; }

"$ADB" install -r "$APK" >/dev/null || { echo "Could not install $APK" >&2; exit 3; }
"$ADB" install -r "$TEST_APK" >/dev/null || { echo "Could not install $TEST_APK" >&2; exit 3; }

TMP=/data/local/tmp/darija-test
"$ADB" shell "rm -rf $TMP && mkdir -p $TMP/voice-raw"
for f in model.gguf mmproj.gguf clip.f32 clip.expect voice-raw/model.onnx voice-raw/model.onnx.json voice-raw/espeak-ng-data.tar.bz2; do
  "$ADB" push "$FILES/$f" "$TMP/$f" >/dev/null || { echo "Could not push $f" >&2; exit 3; }
done
# The files have to be created by the app's own user, so they are piped through run-as.
"$ADB" shell "run-as $PKG sh -c 'rm -rf files/darija-test && mkdir -p files/darija-test/voice-raw'" \
  || { echo "Could not prepare the files folder of $PKG" >&2; exit 3; }
for f in model.gguf mmproj.gguf clip.f32 clip.expect voice-raw/model.onnx voice-raw/model.onnx.json voice-raw/espeak-ng-data.tar.bz2; do
  "$ADB" shell "cat $TMP/$f | run-as $PKG sh -c 'cat > files/darija-test/$f'" \
    || { echo "Could not copy $f into $PKG" >&2; exit 3; }
done
"$ADB" shell "rm -rf $TMP"

OUT="$("$ADB" shell am instrument -w -r ${ASR_THREADS:+-e asr_threads $ASR_THREADS} -e class ai.alal.app.DarijaVoiceDeviceTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1)"
echo "$OUT" | grep -E "INSTRUMENTATION_STATUS: (asr_|tts_|roundtrip_)|OK \(|FAILURES|Error|AssertionError|assum" | sed 's/INSTRUMENTATION_STATUS: //'
"$ADB" shell "run-as $PKG rm -rf files/darija-test"
echo "$OUT" | grep -q "^OK (1 test)" && ! echo "$OUT" | grep -q "INSTRUMENTATION_STATUS_CODE: -3"
