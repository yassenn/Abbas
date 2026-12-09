#!/usr/bin/env python3
"""Download a URL over HTTPS to a file, verifying its sha256 (stdlib only, project-agnostic).

Usage: fetch-verified.py URL DEST [EXPECTED_SHA256]

- Streams to a temp file next to DEST, prints "url size sha256".
- With EXPECTED_SHA256, exits non-zero on mismatch (temp file removed, DEST untouched).
- Exits non-zero on HTTP/network errors.
- Moves atomically into place; skips the download if DEST already exists and matches
  EXPECTED_SHA256.
"""
import hashlib
import os
import sys
import tempfile
import urllib.request


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main(argv):
    if len(argv) not in (3, 4):
        print(__doc__, file=sys.stderr)
        return 2
    url, dest = argv[1], argv[2]
    expected = argv[3].strip().lower() if len(argv) == 4 else ""
    if not url.startswith("https://"):
        print("error: only https:// URLs are allowed", file=sys.stderr)
        return 2

    if expected and os.path.isfile(dest):
        have = sha256_file(dest)
        if have == expected:
            print(f"{url} {os.path.getsize(dest)} {have} (already present, skipped)")
            return 0

    dest_dir = os.path.dirname(os.path.abspath(dest))
    os.makedirs(dest_dir, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".fetch-", suffix=".part", dir=dest_dir)
    try:
        h = hashlib.sha256()
        size = 0
        with os.fdopen(fd, "wb") as out:
            req = urllib.request.Request(url, headers={"User-Agent": "fetch-verified/1.0"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                while True:
                    chunk = resp.read(1 << 20)
                    if not chunk:
                        break
                    out.write(chunk)
                    h.update(chunk)
                    size += len(chunk)
        digest = h.hexdigest()
        print(f"{url} {size} {digest}")
        if expected and digest != expected:
            print(f"error: sha256 mismatch: expected {expected}, got {digest}", file=sys.stderr)
            return 1
        os.replace(tmp, dest)
        tmp = None
        return 0
    except Exception as e:  # HTTPError, URLError, OSError, timeouts
        print(f"error: {e}", file=sys.stderr)
        return 1
    finally:
        if tmp and os.path.exists(tmp):
            os.unlink(tmp)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
