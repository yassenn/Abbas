#!/usr/bin/env bash
# Measure an Android app's speed on a connected phone and save the numbers.
#
# Usage: scripts/phone-speed-bench.sh [--label NAME] [--compare FILE] [--starts N]
#                                     [--skip-start] [--skip-tests] [-e NAME VALUE]...
#
# Measures:
#   app start     cold start time (am start -W), median of N runs (default 5)
#   in-app tests  runs an instrumented benchmark class inside the app and collects every
#                 key=value it reports (for Alal: time to first token, tokens/sec, model
#                 load, voice round-trip parts)
#
# It never taps or types on the phone: it only starts the app and its test runner.
# To measure the shrunk release app (the build users install) instead of the debug build,
# build and install both APKs with -Pbench=true: assembleRelease assembleReleaseAndroidTest.
# The app and its test APK must already be installed (this script does not build).
#
# Environment (all optional):
#   APP_ID        application id                      (default: ai.alal.app)
#   BENCH_CLASS   instrumented benchmark class        (default: ai.alal.app.SpeedBenchTest)
#   TEST_RUNNER   instrumentation component           (default: $APP_ID.test/androidx.test.runner.AndroidJUnitRunner)
#   BENCH_OUT     folder for result files             (default: <repo>/dist/bench)
#   ANDROID_SERIAL  which phone, when several are connected
#   ADB           adb binary                          (default: adb on PATH, else $ANDROID_HOME or ~/Android/Sdk)
#
# -e NAME VALUE is passed to the benchmark class (for Alal: -e model <id>, -e tokens <n>).
# Output: one key=value file per run in BENCH_OUT; with --compare, a before/after table.
# Exit codes: 0 ok, 2 usage, 3 no phone, 4 app not installed, 5 benchmark failed.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_ID="${APP_ID:-ai.alal.app}"
BENCH_CLASS="${BENCH_CLASS:-ai.alal.app.SpeedBenchTest}"
TEST_RUNNER="${TEST_RUNNER:-$APP_ID.test/androidx.test.runner.AndroidJUnitRunner}"
OUT_DIR="${BENCH_OUT:-$ROOT/dist/bench}"
LABEL="run"; COMPARE=""; STARTS=5; DO_START=1; DO_TESTS=1; EXTRA=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --label) LABEL="$2"; shift ;;
    --compare) COMPARE="$2"; shift ;;
    --starts) STARTS="$2"; shift ;;
    --skip-start) DO_START=0 ;;
    --skip-tests) DO_TESTS=0 ;;
    -e) EXTRA+=(-e "$2" "$3"); shift 2 ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

ADB="${ADB:-$(command -v adb || true)}"
[[ -z "$ADB" ]] && for d in "${ANDROID_HOME:-}" "$HOME/Android/Sdk"; do
  [[ -n "$d" && -x "$d/platform-tools/adb" ]] && ADB="$d/platform-tools/adb" && break
done
[[ -x "$ADB" ]] || { echo "adb not found" >&2; exit 3; }

devices="$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1}')"
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  [[ "$(echo "$devices" | grep -c .)" == 1 ]] || { echo "Need exactly one authorised phone (or set ANDROID_SERIAL). Found: ${devices:-none}" >&2; exit 3; }
  export ANDROID_SERIAL="$devices"
fi
"$ADB" shell pm path "$APP_ID" >/dev/null 2>&1 || { echo "$APP_ID is not installed" >&2; exit 4; }

mkdir -p "$OUT_DIR"
OUT="$OUT_DIR/$(date +%Y%m%d-%H%M%S)-$LABEL.txt"
put() { printf '%s=%s\n' "$1" "$2" | tee -a "$OUT"; }

put label "$LABEL"
put device "$("$ADB" shell getprop ro.product.model | tr -d '\r')"
put app_version "$("$ADB" shell dumpsys package "$APP_ID" | sed -n 's/.*versionName=//p' | head -1 | tr -d '\r')"
put battery_temp_c "$("$ADB" shell dumpsys battery | awk '/^ *temperature:/{printf "%.1f", $2/10; exit}')"

if [[ "$DO_START" == 1 ]]; then
  launcher="$("$ADB" shell cmd package resolve-activity --brief "$APP_ID" | tail -1 | tr -d '\r')"
  times=()
  for _ in $(seq "$STARTS"); do
    "$ADB" shell am force-stop "$APP_ID"
    sleep 1
    t="$("$ADB" shell am start -W -n "$launcher" | awk '/TotalTime/{print $2}' | tr -d '\r')"
    [[ -n "$t" ]] && times+=("$t")
  done
  "$ADB" shell am force-stop "$APP_ID"
  if [[ ${#times[@]} -gt 0 ]]; then
    put app_start_runs_ms "$(IFS=,; echo "${times[*]}")"
    put app_start_median_ms "$(printf '%s\n' "${times[@]}" | sort -n | awk '{a[NR]=$1} END{print a[int((NR+1)/2)]}')"
  fi
fi

status=0
if [[ "$DO_TESTS" == 1 ]]; then
  if ! "$ADB" shell pm list instrumentation | grep -q "${TEST_RUNNER%%/*}"; then
    echo "Test APK for $APP_ID is not installed (build and install the androidTest APK first)" >&2
    exit 4
  fi
  raw="$OUT.instrument.log"
  "$ADB" shell am instrument -w -r "${EXTRA[@]}" -e class "$BENCH_CLASS" "$TEST_RUNNER" >"$raw" 2>&1
  tr -d '\r' <"$raw" | sed -n 's/^INSTRUMENTATION_STATUS: \([a-z0-9_]*=.*\)$/\1/p' \
    | grep -vE '^(class|current|id|numtests|stream|test|stack)=' | tee -a "$OUT"
  if ! grep -q '^OK (' "$raw"; then
    echo "Benchmark did not finish cleanly; see $raw" >&2
    status=5
  fi
fi

echo "Saved: $OUT"
if [[ -n "$COMPARE" && -f "$COMPARE" ]]; then
  echo
  printf '%-30s %14s %14s %9s\n' metric before after change
  awk -F= 'NR==FNR{b[$1]=$2; next}
    ($1 in b) && $2 ~ /^[0-9.]+$/ && b[$1] ~ /^[0-9.]+$/ && b[$1] > 0 {
      printf "%-30s %14s %14s %+8.1f%%\n", $1, b[$1], $2, ($2-b[$1])*100/b[$1] }' "$COMPARE" "$OUT"
fi
exit $status
