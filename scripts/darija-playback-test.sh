#!/usr/bin/env bash
# Measure whether the phone hears its own Darija voice as someone cutting in.
#
# Usage: scripts/darija-playback-test.sh [package]
#
# Plays three Darija replies through the loudspeaker of the connected phone (it makes sound)
# while the microphone watches for speech, the way a voice conversation does. Keep the room
# quiet: every "own_voice_cut_ins" it counts is then the phone hearing itself.
# [package] defaults to ai.alal.app.darija (build with -PsideId=darija); it needs the Darija
# voice installed and the microphone permission. The real app is never touched.
#
# Environment: ADB, APK and TEST_APK as in scripts/darija-device-test.sh. Exit 0 = test ran.
set -uo pipefail

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then sed -n '2,12p' "$0"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="${1:-ai.alal.app.darija}"
[[ "$PKG" == "ai.alal.app" ]] && { echo "Refusing to run against the real app." >&2; exit 2; }
ADB="${ADB:-$(command -v adb || echo "$HOME/Android/Sdk/platform-tools/adb")}"
APK="${APK:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
TEST_APK="${TEST_APK:-$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
[[ -f "$APK" && -f "$TEST_APK" ]] || { echo "Build the app and androidTest APKs first." >&2; exit 2; }

"$ADB" install -r "$APK" >/dev/null || { echo "Could not install $APK" >&2; exit 3; }
"$ADB" install -r "$TEST_APK" >/dev/null || { echo "Could not install $TEST_APK" >&2; exit 3; }
OUT="$("$ADB" shell am instrument -w -r -e class ai.alal.app.DarijaPlaybackDeviceTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1)"
echo "$OUT" | grep -E "INSTRUMENTATION_STATUS: play_|OK \(|FAILURES|Error|AssertionError|assum" | sed 's/INSTRUMENTATION_STATUS: //'
echo "$OUT" | grep -q "^OK (1 test)" && ! echo "$OUT" | grep -q "INSTRUMENTATION_STATUS_CODE: -3"
