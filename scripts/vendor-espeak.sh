#!/usr/bin/env bash
# Fetch the espeak-ng source the NeuTTS Darija voice needs for its phonemes.
#
# Usage: scripts/vendor-espeak.sh [dest]        (default: third_party/espeak-ng, git-ignored)
#
# espeak-ng is GPL-3.0-or-later. It is not kept in this repository; it is fetched at a pinned
# release and its commit is checked. Without it the app still builds, minus the NeuTTS voice.
set -euo pipefail
TAG="1.52.0"
COMMIT="4870adfa25b1a32b4361592f1be8a40337c58d6c"
DEST="${1:-$(cd "$(dirname "$0")/.." && pwd)/third_party/espeak-ng}"
if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then sed -n '2,8p' "$0"; exit 0; fi
if [[ -d "$DEST/.git" ]]; then
  have="$(git -C "$DEST" rev-parse HEAD)"
else
  mkdir -p "$(dirname "$DEST")"
  git clone -q --depth 1 --branch "$TAG" https://github.com/espeak-ng/espeak-ng.git "$DEST"
  have="$(git -C "$DEST" rev-parse HEAD)"
fi
if [[ "$have" != "$COMMIT" ]]; then
  echo "espeak-ng at $DEST is $have, expected $COMMIT ($TAG)" >&2
  exit 1
fi
echo "espeak-ng $TAG ready at $DEST"
