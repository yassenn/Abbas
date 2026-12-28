#!/usr/bin/env bash
# Runs one heavy command (a build, a test with a large model) so that it can never take the
# computer's memory from the person's own programs. Knows nothing about any project.
#
# Usage: scripts/limited-run.sh command [arguments...]
#
#   MEM_MAX          most memory the command and all it starts may use      (default: 14G)
#   MIN_FREE_MEM_GB  memory that must be available before it starts         (default: 8)
#   RUN_LOCKS        lock files held while it runs, one heavy job at a time (default: /tmp/heavy-job.lock)
#   BUSY_PATTERN     do not start while a process matches this pattern      (default: none)
#   MEM_WAIT         seconds to wait for all of that                        (default: 300)
#   ALLOW_UNLIMITED  1: run without a limit where systemd user scopes are missing (default: refuse)
#
# The command runs in a systemd user scope: over the limit only the scope is stopped. It gets no
# swap, and it is marked as the first thing to end when the whole computer runs short.
# Exit codes: the command's own; 75 when it did not become free in time; 69 without scopes.
set -uo pipefail
[[ $# -gt 0 && "$1" != "-h" && "$1" != "--help" ]] || { sed -n '2,18p' "$0"; exit 64; }
say() { echo "limited-run: $*" >&2; }

if systemd-run --user --scope -q -p MemoryMax=64M true 2>/dev/null; then
  limit=(systemd-run --user --scope -q -p "MemoryMax=${MEM_MAX:-14G}" -p MemorySwapMax=0)
  command -v choom >/dev/null && limit+=(choom -n 1000 --)
elif [[ "${ALLOW_UNLIMITED:-}" == 1 ]]; then limit=(); say "no systemd user scopes here, running without a limit"
else say "no systemd user scopes here, so memory cannot be limited; not started"; exit 69; fi

available_gb() { awk '/^MemAvailable:/ { print int($2 / 1048576) }' /proc/meminfo; }
need="${MIN_FREE_MEM_GB:-8}"
read -ra locks <<< "${RUN_LOCKS:-/tmp/heavy-job.lock}"
fds=()
release() { local fd; for fd in "${fds[@]}"; do exec {fd}>&-; done; fds=(); }
take() {  # all locks or none
  local lock fd
  for lock in "${locks[@]}"; do
    exec {fd}>>"$lock" || return 1
    fds+=("$fd")
    flock -n "$fd" || { release; why="another job holds $lock"; return 1; }
  done
}
start=$SECONDS
while :; do
  why=""
  if [[ -n "${BUSY_PATTERN:-}" ]] && other="$(pgrep -f -- "$BUSY_PATTERN" | grep -vxF -e "$$" -e "$PPID" | wc -l)" && [[ "$other" -gt 0 ]]; then
    why="$other other heavy processes are running"
  elif [[ "$(available_gb)" -lt "$need" ]]; then why="$(available_gb) GB of memory available, $need GB needed"
  elif take; then break; fi
  if (( SECONDS - start >= ${MEM_WAIT:-300} )); then say "not started: $why"; exit 75; fi
  sleep 5
done
say "started with $(available_gb) GB available after $((SECONDS - start)) s, limit ${MEM_MAX:-14G}"
"${limit[@]}" "$@"
code=$?
[[ $code -eq 137 || $code -eq 143 ]] && say "ended with code $code: stopped, most likely at the memory limit"
exit $code
