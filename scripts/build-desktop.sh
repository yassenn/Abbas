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
#   NATIVE_OPTIONAL "file|what it gives|what the build needs for it" entries separated by ";":
#                   the report says for each whether the library was built (default: none)
#   PKG_FORMATS     extra packages of each packaged app: "deb", "appimage" or both (default: none)
#   PKG_ICON        PNG icon for those packages            (default: none)
#   PKG_DESCRIPTION one line about the app                 (default: the app's name)
#   PKG_MAINTAINER  maintainer line of the .deb            (default: "unknown <unknown@localhost>")
#   PKG_CATEGORIES  desktop entry categories               (default: "Utility;")
#   APPIMAGETOOL    the appimagetool program               (default: appimagetool on PATH)
#   APPIMAGETOOL_SHA256  checksum the appimagetool file must have before it is run
#                   (default: the official 1.9.1 x86_64 release's, see below; "any" to skip)
#   SMOKE_ENV       "NAME=value" settings, separated by spaces, given to the app in start checks (default: none)
#   GRADLE_LOCK     lock file shared by everyone building here (default: /tmp/gradle-build.lock)
#   GRADLE_WORKERS  --max-workers                          (default: 2)
#   GRADLE_HEAP     most memory the Gradle process may use (default: 3072m)
#   MIN_FREE_MEM_GB memory that must be available before Gradle starts (default: 8). With less
#                   it waits, then builds one job at a time; under 3 GB it does not build
#   MEM_WAIT        seconds to wait for that memory         (default: 300)
#   MEM_MAX         hard memory limit of the whole build, see limited-run.sh  (default: 14G)
#   EXTRA_LOCKS     more lock files to hold while building (default: none)
#   LOW_MEMORY_ARGS extra Gradle arguments when it is short, e.g. "-PnativeJobs=1" (default: none)
set -uo pipefail
if [[ $# -eq 0 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,45p' "$0"; exit 0; fi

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

# 2. Gradle, one build at a time on a shared machine, and only with memory to spare: a build
# that takes the last of it makes the system stop other people's programs.
available_gb() { awk '/^MemAvailable:/ { print int($2 / 1048576) }' /proc/meminfo 2>/dev/null; }
low_args=()
memory_check() {
  local need="${MIN_FREE_MEM_GB:-8}" waited=0 now
  now="$(available_gb)"
  [[ -n "$now" ]] || { say "memory: not known on this system, not checked"; return 0; }
  while [[ "$now" -lt "$need" && "$waited" -lt "${MEM_WAIT:-300}" ]]; do sleep 10; waited=$((waited + 10)); now="$(available_gb)"; done
  if [[ "$now" -lt 3 ]]; then say "FAILED preflight: only $now GB of memory is available"; exit 3; fi
  if [[ "$now" -lt "$need" ]]; then
    export GRADLE_WORKERS=1
    read -ra low_args <<< "${LOW_MEMORY_ARGS:-}"
    say "memory: $now GB available after waiting $waited s, under $need GB: building one job at a time"
  else say "memory: $now GB available$([[ $waited -gt 0 ]] && echo " after waiting $waited s")"; fi
}
memory_check
export GRADLE_HEAP="${GRADLE_HEAP:-3072m}"
# No background process is left behind, so its memory comes back when the build ends.
run_gradle() { ( cd "$project" && nice ./gradlew "$@" --no-daemon "-Dorg.gradle.jvmargs=-Xmx$GRADLE_HEAP -Dfile.encoding=UTF-8" --max-workers="${GRADLE_WORKERS:-2}" --console=plain ); }
start=$SECONDS
# In a memory-limited scope (scripts/limited-run.sh), so that a build that grows too large ends itself and
# nothing else. The Kotlin compiler runs inside Gradle: its shared background process would be outside the limit.
MEM_MAX="${MEM_MAX:-14G}" MIN_FREE_MEM_GB=3 MEM_WAIT="${LOCK_WAIT:-1800}" RUN_LOCKS="${GRADLE_LOCK:-/tmp/gradle-build.lock}${EXTRA_LOCKS:+ $EXTRA_LOCKS}" \
  "$(dirname "${BASH_SOURCE[0]}")/limited-run.sh" bash -c "$(declare -f run_gradle); project='$project' run_gradle \"\$@\"" _ \
  "${tasks[@]}" "${low_args[@]}" -Pkotlin.compiler.execution.strategy=in-process > "$log" 2>&1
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

if [[ -n "${NATIVE_OPTIONAL:-}" && -n "${NATIVE_DIR:-}" ]]; then
  IFS=';' read -ra optional <<< "$NATIVE_OPTIONAL"
  for entry in "${optional[@]}"; do
    IFS='|' read -r lib gives needs <<< "$entry"
    [[ -n "$lib" ]] || continue
    if [[ -f "$project/$NATIVE_DIR/$lib" ]]; then say "native: $gives is built in ($lib)"
    else say "native: WITHOUT $gives; to build it this machine needs $needs"; fi
  done
fi

artifact() {  # path
  say "artifact: $1"
  say "size:     $(du -h "$1" | cut -f1) ($(stat -c %s "$1") bytes)"
  say "sha256:   $(sha256sum "$1" | cut -d' ' -f1)"
}

desktop_entry() {  # name, exec, icon
  printf '[Desktop Entry]\nType=Application\nName=%s\nComment=%s\nExec=%s\nIcon=%s\nTerminal=false\nCategories=%s\n' \
    "$1" "${PKG_DESCRIPTION:-$1}" "$2" "$3" "${PKG_CATEGORIES:-Utility;}"
}

# Starts a program for $2 seconds and says whether it stayed up without errors. Stops only what it started.
start_check() {  # label, seconds, log, command...
  local label="$1" secs="$2" err="$3"; shift 3
  if [[ -z "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]]; then say "start check ($label): skipped, no display"; return 0; fi
  # shellcheck disable=SC2086
  env ${SMOKE_ENV:-} "$@" > "$err" 2>&1 &
  local pid=$!
  sleep "$secs"
  if kill -0 "$pid" 2>/dev/null; then
    pkill -P "$pid" 2>/dev/null; kill "$pid" 2>/dev/null; wait "$pid" 2>/dev/null
    if grep -qE 'Exception|Error:' "$err"; then say "start check ($label): FAILED, errors in $err"; return 1; fi
    say "start check ($label): ok, ran $secs s with no errors"; return 0
  fi
  say "start check ($label): FAILED, exited early, see $err"; return 1
}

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
    artifact "$archive"
    secs="${SMOKE_SECONDS:-0}"

    # 5b. Optional extra packages of the same app folder.
    lower="$(echo "$name" | tr '[:upper:]' '[:lower:]')"
    stage="$(mktemp -d)"
    for fmt in ${PKG_FORMATS:-}; do
      case "$fmt" in
        deb)
          if ! command -v dpkg-deb >/dev/null; then say "deb: skipped, dpkg-deb is not installed"; continue; fi
          case "$arch" in x86_64) deb_arch=amd64 ;; aarch64) deb_arch=arm64 ;; *) deb_arch="$arch" ;; esac
          root="$stage/deb"
          mkdir -p "$root/DEBIAN" "$root/opt" "$root/usr/bin" "$root/usr/share/applications" "$root/usr/share/icons/hicolor/256x256/apps"
          cp -a "$app_dir/$name" "$root/opt/$lower"
          ln -s "/opt/$lower/bin/$name" "$root/usr/bin/$lower"
          desktop_entry "$name" "/opt/$lower/bin/$name" "$lower" > "$root/usr/share/applications/$lower.desktop"
          [[ -f "${PKG_ICON:-}" ]] && cp "$PKG_ICON" "$root/usr/share/icons/hicolor/256x256/apps/$lower.png"
          chmod -R u+rwX,go+rX,go-w "$root"
          printf 'Package: %s\nVersion: %s\nArchitecture: %s\nMaintainer: %s\nInstalled-Size: %s\nSection: utils\nPriority: optional\nDescription: %s\n' \
            "$lower" "$version" "$deb_arch" "${PKG_MAINTAINER:-unknown <unknown@localhost>}" "$(du -sk "$root" | cut -f1)" "${PKG_DESCRIPTION:-$name}" > "$root/DEBIAN/control"
          deb="$dist/${lower}_${version}_${deb_arch}.deb"
          if dpkg-deb --build --root-owner-group "$root" "$deb" >> "$log" 2>&1; then
            artifact "$deb"; packaged=$((packaged + 1))
            listing="$(dpkg-deb -c "$deb")"
            if grep -q "/opt/$lower/bin/$name\$" <<< "$listing" && grep -q "/usr/share/applications/$lower.desktop\$" <<< "$listing"; then
              say "deb: $(wc -l <<< "$listing") entries; launcher, desktop entry$(grep -q "apps/$lower.png\$" <<< "$listing" && echo ', icon') present; version $(dpkg-deb -f "$deb" Version); not installed"
            else say "deb: FAILED, the launcher or desktop entry is missing from the package"; status=1; fi
            command -v desktop-file-validate >/dev/null && { desktop-file-validate "$root/usr/share/applications/$lower.desktop" >> "$log" 2>&1 || { say "deb: FAILED, the desktop entry is not valid"; status=1; }; }
          else say "deb: FAILED, see $log"; status=1; fi
          ;;
        appimage)
          tool="${APPIMAGETOOL:-appimagetool}"
          if ! command -v "$tool" >/dev/null; then say "appimage: skipped, appimagetool is not installed on this machine"; continue; fi
          # https://github.com/AppImage/appimagetool/releases/download/1.9.1/appimagetool-x86_64.AppImage
          want="${APPIMAGETOOL_SHA256:-ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0}"
          if [[ "$want" != "any" && "$(sha256sum "$(command -v "$tool")" | cut -d' ' -f1)" != "$want" ]]; then
            say "appimage: FAILED, $(command -v "$tool") does not have the expected checksum, so it was not run"; status=1; continue
          fi
          dir="$stage/$name.AppDir"
          mkdir -p "$dir/usr"
          cp -a "$app_dir/$name" "$dir/usr/app"
          printf '#!/bin/sh\nexec "$(dirname "$(readlink -f "$0")")/usr/app/bin/%s" "$@"\n' "$name" > "$dir/AppRun"; chmod +x "$dir/AppRun"
          desktop_entry "$name" "$lower" "$lower" > "$dir/$lower.desktop"
          [[ -f "${PKG_ICON:-}" ]] && cp "$PKG_ICON" "$dir/$lower.png"
          image="$dist/$name-$version-$arch.AppImage"
          if ARCH="$arch" "$tool" --no-appstream "$dir" "$image" >> "$log" 2>&1; then
            chmod +x "$image"; artifact "$image"; packaged=$((packaged + 1))
            if [[ "$secs" -gt 0 ]]; then
              # Without FUSE an AppImage cannot mount itself; it then unpacks itself to run.
              if [[ -e /dev/fuse ]] && command -v fusermount >/dev/null; then start_check "AppImage" "$secs" "$dist/$name-appimage-start.log" "$image" || status=1
              else start_check "AppImage, extract-and-run for lack of FUSE" "$secs" "$dist/$name-appimage-start.log" "$image" --appimage-extract-and-run || status=1; fi
            fi
          else say "appimage: FAILED, see $log"; status=1; fi
          ;;
        *) say "package: unknown format $fmt" ;;
      esac
    done
    rm -rf "$stage"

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

    # 7. Optional start check, of the archive as someone would unpack it. Stops only the process started here.
    if [[ "$secs" -gt 0 ]]; then
      unpacked="$(mktemp -d)"
      if tar -C "$unpacked" -xzf "$archive" && [[ -x "$unpacked/$name/bin/$name" ]]; then
        start_check "unpacked archive" "$secs" "$dist/$name-start.log" "$unpacked/$name/bin/$name" || status=1
      else say "start check: FAILED, no launcher in the unpacked archive"; status=1; fi
      rm -rf "$unpacked"
    fi
  done
fi
[[ $status -eq 0 && $packaged -eq 0 ]] && say "artifact: none (no packaged app under $app_dir)"

say "result: $([[ $status -eq 0 ]] && echo OK || echo FAILED)"
exit $status
