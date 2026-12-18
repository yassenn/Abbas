#!/usr/bin/env bash
# Run Gradle one build at a time on a shared machine, with bounded memory.
#
# Usage: scripts/gradle-locked.sh <gradle args...>
#
# Environment (all optional):
#   GRADLE_LOCK     lock file shared by everyone building here  (default: /tmp/gradle-build.lock)
#   GRADLE_WORKERS  --max-workers                               (default: 2)
#   JAVA_HOME       JDK; taken from org.gradle.java.home in ~/.gradle/gradle.properties when unset
#   GRADLE_STOP=1   stop the Gradle daemons afterwards (inside the lock) to free their memory
#
# Waits for the lock, runs ./gradlew from the current folder, returns Gradle's exit code.
set -uo pipefail

if [[ $# -eq 0 || "$1" == "-h" || "$1" == "--help" ]]; then sed -n '2,12p' "$0"; exit 0; fi
if [[ -z "${JAVA_HOME:-}" && -f "$HOME/.gradle/gradle.properties" ]]; then
  jh="$(sed -n 's/^org.gradle.java.home=//p' "$HOME/.gradle/gradle.properties" | head -1)"
  [[ -n "$jh" && -x "$jh/bin/java" ]] && export JAVA_HOME="$jh"
fi
# The stop runs while the lock is still held: stopping daemons kills any build in progress.
export GRADLE_WORKERS="${GRADLE_WORKERS:-2}" GRADLE_STOP="${GRADLE_STOP:-0}"
flock "${GRADLE_LOCK:-/tmp/gradle-build.lock}" bash -c '
  ./gradlew "$@" --max-workers="$GRADLE_WORKERS" --console=plain; code=$?
  [[ "$GRADLE_STOP" == 1 ]] && ./gradlew --stop >/dev/null 2>&1
  exit $code' gradle-locked "$@"
