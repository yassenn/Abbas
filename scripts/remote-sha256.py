#!/usr/bin/env python3
"""Stream URLs over HTTPS and print: url, size (bytes), sha256. Stdlib only, project-agnostic.

Usage: remote-sha256.py URL [URL ...]
       remote-sha256.py --file urls.txt     (one URL per line; '#' comments allowed)
Exits non-zero if any URL is not HTTPS or returns an HTTP/network error.
"""
import argparse
import hashlib
import sys
import urllib.error
import urllib.request


def hash_url(url):
    if not url.lower().startswith("https://"):
        raise ValueError("only https:// URLs are allowed")
    req = urllib.request.Request(url, headers={"User-Agent": "remote-sha256/1.0"})
    digest = hashlib.sha256()
    size = 0
    with urllib.request.urlopen(req, timeout=60) as resp:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
            size += len(chunk)
    return size, digest.hexdigest()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("urls", nargs="*")
    ap.add_argument("--file", "-f", help="file with one URL per line")
    args = ap.parse_args()
    urls = list(args.urls)
    if args.file:
        with open(args.file, encoding="utf-8") as fh:
            urls += [l.strip() for l in fh if l.strip() and not l.lstrip().startswith("#")]
    if not urls:
        ap.error("no URLs given")
    failed = False
    for url in urls:
        try:
            size, sha = hash_url(url)
            print(f"{url}\t{size}\t{sha}", flush=True)
        except (urllib.error.URLError, OSError, ValueError) as e:
            print(f"ERROR\t{url}\t{e}", file=sys.stderr, flush=True)
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
