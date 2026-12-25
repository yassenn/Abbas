#!/usr/bin/env bash
# Build, test and package a Gradle desktop (JVM) application, and write a short report.
#
# Usage: scripts/build-desktop.sh <project dir> [gradle task ...]
#
# <project dir> holds its own ./gradlew. With no tasks given it runs:
#   compileKotlin test createDistributable
#
# Steps: toolchain check, Gradle tasks (which also build any native code the project wires
# into them), test totals, the bundled native libraries, one .tar.gz per packaged app with
# its sha256, optional start checks, and a report. Exits non-zero when a step fails.
#
# Environment (all optional):
#   DIST_DIR        where the archive and report go        (default: ./dist under the current folder)
#   APP_DIR         packaged apps, relative to the project (default: build/compose/binaries/main/app)
#   APP_VERSION     version used in the archive name       (default: first "...ersion=" line of gradle.properties)
#   MIN_JAVA        lowest accepted Java major version     (default: 17)
#   NEED_TOOLS      extra programs the build needs, e.g. "cmake cargo c++" (default: none)
#   NATIVE_DIR      folder of bundled native libraries, relative to the project, to list
#                   in the report and require to be non-empty (default: none)
#   SELFTEST_ARGS   run each packaged app with these arguments and require exit 0; several
#                   runs are separated by ";" and happen in order, each a new process.
#                   Their "self-test:" lines go into the report (default: none = skip)
#   SELFTEST_TIMEOUT  seconds allowed for each run          (default: 600)
#   SMOKE_SECONDS   start each packaged app for this long and check it stays up (default: 0 = skip)
#   GRADLE_LOCK     lock file shared by everyone building here (default: /tmp/gradle-build.lock)
#   GRADLE_WORKERS  --max-workers                          (default: 2)
set -uo pipefail
if [[ $# -eq 0 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,27p' "$0"; exit 0; fi

project="$(cd "$1" 2>/dev/null && pwd)" || { echo "No such project folder: $1" >&2; exit 2; }
shift
tasks=("$@"); [[ ${#tasks[@]} -eq 0 ]] && tasks=(compileKotlin test createDistributable)

dist="${DIST_DIR:-$PWD/dist}"; mkdir -p "$dist"; dist="$(cd "$dist" && pwd)"
report="$dist/desktop-build-report.txt"
log="$dist/desktop-build.log"
app_dir="$project/${APP_DIR:-build/compose/binaries/main/app}"
min_java="${MIN_JAVA:-17}"
arch="$(uname -m)"; os="$(uname -s | tr '[:upper:]' '[:lower:]')"
status=0

say() { echo "$*" | tee -a "$report"; }
: > "$report"
say "Desktop build report  $(date -u +%Y-%m-%dT%H:%M:%SZ)"
say "project: $project"
say "tasks:   ${tasks[*]}"

# 1. Toolchain.
missing=()
for tool in java jlink jpackage tar sha256sum ${NEED_TOOLS:-}; do command -v "$tool" >/dev/null || missing+=("$tool"); done
[[ -x "$project/gradlew" ]] || missing+=("$project/gradlew")
java_major=0
if command -v java >/dev/null; then
  java_major="$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1)"
fi
free_gb="$(df -BG --output=avail "$project" | tail -1 | tr -dc '0-9')"
say "toolchain: java ${java_major:-?} (need $min_java+), $os $arch, ${free_gb} GB free"
if [[ ${#missing[@]} -gt 0 ]]; then say "FAILED preflight, missing: ${missing[*]}"; exit 3; fi
if [[ "${java_major:-0}" -lt "$min_java" ]]; then say "FAILED preflight: Java $min_java or newer is needed"; exit 3; fi
if [[ "${free_gb:-0}" -lt 2 ]]; then say "FAILED preflight: less than 2 GB of free disk"; exit 3; fi

# 2. Gradle, one build at a time on a shared machine.
run_gradle() { ( cd "$project" && ./gradlew "$@" --max-workers="${GRADLE_WORKERS:-2}" --console=plain ); }
start=$SECONDS
if command -v flock >/dev/null; then
  flock "${GRADLE_LOCK:-/tmp/gradle-build.lock}" bash -c "$(declare -f run_gradle); project='$project' run_gradle \"\$@\"" _ "${tasks[@]}" > "$log" 2>&1
else
  run_gradle "${tasks[@]}" > "$log" 2>&1
fi
code=$?
if [[ $code -eq 0 ]]; then say "gradle: ok in $((SECONDS - start)) s"; else
  say "gradle: FAILED (exit $code) in $((SECONDS - start)) s, log: $log"
  grep -E '^e: |FAILED|What went wrong' -A1 "$log" | head -12 | tee -a "$report"
  status=1
fi

# 3. Tests.
results="$project/build/test-results"
if [[ -d "$results" ]]; then
  read -r total failed skipped < <(find "$results" -name '*.xml' -exec cat {} + | awk '
    /<testsuite / { for (i = 1; i <= NF; i++) {
        if ($i ~ /^tests=/)    { gsub(/[^0-9]/, "", $i); t += $i }
        if ($i ~ /^failures=/) { gsub(/[^0-9]/, "", $i); f += $i }
        if ($i ~ /^errors=/)   { gsub(/[^0-9]/, "", $i); f += $i }
        if ($i ~ /^skipped=/)  { gsub(/[^0-9]/, "", $i); s += $i } } }
    END { print t + 0, f + 0, s + 0 }')
  say "tests: $total run, $failed failed, $skipped skipped"
  [[ "$failed" -gt 0 ]] && status=1
else
  say "tests: no results found"
fi

# 4. Native libraries bundled with the app.
if [[ -n "${NATIVE_DIR:-}" ]]; then
  native="$project/$NATIVE_DIR"
  count="$(find "$native" -maxdepth 1 -type f \( -name '*.so' -o -name '*.dylib' -o -name '*.dll' \) 2>/dev/null | wc -l)"
  if [[ "$count" -gt 0 ]]; then
    say "native: $count libraries, $(du -sh "$native" | cut -f1), in $native"
  else
    say "native: FAILED, no libraries in $native"; status=1
  fi
fi

# 5. Package and hash.
version="${APP_VERSION:-$(sed -n 's/^[A-Za-z.]*[Vv]ersion=//p' "$project/gradle.properties" 2>/dev/null | head -1)}"
version="${version:-0}"
packaged=0
if [[ $status -eq 0 && -d "$app_dir" ]]; then
  for app in "$app_dir"/*/; do
    [[ -d "$app" ]] || continue
    name="$(basename "$app")"
    archive="$dist/$name-$version-$os-$arch.tar.gz"
    tar -C "$app_dir" -czf "$archive" "$name" || { say "package: FAILED for $name"; status=1; continue; }
    packaged=$((packaged + 1))
    say "artifact: $archive"
    say "size:     $(du -h "$archive" | cut -f1)"
    say "sha256:   $(sha256sum "$archive" | cut -d' ' -f1)"

    # 6. Optional self-test: the packaged app checks itself and exits.
    if [[ -n "${SELFTEST_ARGS:-}" ]]; then
      out="$dist/$name-selftest.log"; : > "$out"
      IFS=';' read -ra runs <<< "$SELFTEST_ARGS"
      for run in "${runs[@]}"; do
        [[ -n "${run// /}" ]] || continue
        part="$(mktemp)"
        # shellcheck disable=SC2086
        timeout "${SELFTEST_TIMEOUT:-600}" "$app/bin/$name" $run > "$part" 2>&1; rc=$?
        grep '^self-test:' "$part" | tee -a "$report"
        cat "$part" >> "$out"; rm -f "$part"
        if [[ $rc -ne 0 ]]; then say "self-test: FAILED (exit $rc) for: ${run%% /*}, see $out"; status=1; fi
      done
    fi

    # 7. Optional start check. Stops only the process started here.
    secs="${SMOKE_SECONDS:-0}"
    if [[ "$secs" -gt 0 ]]; then
      bin="$app/bin/$name"
      if [[ ! -x "$bin" ]]; then say "start check: no launcher at $bin"; status=1; continue; fi
      if [[ -z "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]]; then say "start check: skipped, no display"; continue; fi
      err="$dist/$name-start.log"
      "$bin" > "$err" 2>&1 &
      pid=$!
      sleep "$secs"
      if kill -0 "$pid" 2>/dev/null; then
        kill "$pid"; wait "$pid" 2>/dev/null
        if grep -qE 'Exception|Error:' "$err"; then say "start check: FAILED, errors in $err"; status=1
        else say "start check: ok, ran $secs s with no errors"; fi
      else
        say "start check: FAILED, exited early, see $err"; status=1
      fi
    fi
  done
fi
[[ $status -eq 0 && $packaged -eq 0 ]] && say "artifact: none (no packaged app under $app_dir)"

say "result: $([[ $status -eq 0 ]] && echo OK || echo FAILED)"
exit $status
