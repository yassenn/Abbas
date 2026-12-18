#!/usr/bin/env bash
# Download a file and refuse it unless its sha256 matches. Project-agnostic.
#   scripts/fetch-verified.sh <url> <sha256> <destination-file>
# Exits 0 when the destination already holds the right file (no download), 1 on mismatch.
set -euo pipefail
if [ "$#" -ne 3 ]; then
  echo "usage: $0 <url> <sha256> <destination-file>" >&2
  exit 2
fi
url=$1; want=$(printf '%s' "$2" | tr 'A-F' 'a-f'); dest=$3
sum() { sha256sum "$1" | cut -d' ' -f1; }
if [ -f "$dest" ] && [ "$(sum "$dest")" = "$want" ]; then
  echo "ok (already present): $dest"
  exit 0
fi
mkdir -p "$(dirname "$dest")"
tmp=$(mktemp "$dest.XXXXXX")
trap 'rm -f "$tmp"' EXIT
curl -fL --retry 3 --proto '=https' --tlsv1.2 -o "$tmp" "$url"
got=$(sum "$tmp")
if [ "$got" != "$want" ]; then
  echo "sha256 mismatch for $url" >&2
  echo "  want $want" >&2
  echo "  got  $got" >&2
  exit 1
fi
mv "$tmp" "$dest"
trap - EXIT
echo "ok: $dest"
