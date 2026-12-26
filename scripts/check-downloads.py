#!/usr/bin/env python3
"""Checks a list of download links against what their hosts say, without downloading the files.

Usage: <program that prints the list> | scripts/check-downloads.py [--out report.json]

Input: one JSON object per line with "url", "size" (bytes) and "sha256"; "id" is optional.
For every link it asks the host's API for the file's size and SHA-256 (Hugging Face
repositories and GitHub releases) and makes a HEAD request, following redirects, to see that
the file is there with that size. Repositories that need an account are reported as failures.
Exits 1 when a link fails. Nothing about the caller is sent; names of hosts and files only.
"""
import argparse, concurrent.futures, functools, json, re, sys, time, urllib.error, urllib.parse, urllib.request

AGENT = {"User-Agent": "download-list-check"}


def request(url, method="GET"):
    for attempt in range(3):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers=AGENT, method=method), timeout=40)
        except urllib.error.HTTPError as e:
            if e.code < 500 and e.code != 429 or attempt == 2:
                raise
        except (urllib.error.URLError, TimeoutError):
            if attempt == 2:
                raise
        time.sleep(2 * (attempt + 1))


@functools.lru_cache(maxsize=None)
def api(url):
    with request(url) as r:
        return json.load(r)


def known(url):
    """(size, sha256) as the host's API gives them."""
    m = re.match(r"https://huggingface\.co/([^/]+/[^/]+)/resolve/([^/]+)/(.+)$", url)
    if m:
        repo, revision, name = m[1], m[2], urllib.parse.unquote(m[3])
        info = api(f"https://huggingface.co/api/models/{repo}/revision/{revision}?blobs=true")
        if info.get("gated"):
            raise ValueError("the repository needs an account")
        entry = next((s for s in info["siblings"] if s["rfilename"] == name), None)
        if entry is None:
            raise ValueError("the file is not in the repository")
        if "lfs" not in entry:  # a small file: the API gives no SHA-256, so its few bytes are read
            if entry["size"] > 1_000_000:
                raise ValueError("the API gives no checksum")
            import hashlib
            with request(url) as r:
                return entry["size"], hashlib.sha256(r.read()).hexdigest()
        return entry["size"], entry["lfs"]["sha256"]
    m = re.match(r"https://github\.com/([^/]+/[^/]+)/releases/download/([^/]+)/([^/]+)$", url)
    if m:
        release = api(f"https://api.github.com/repos/{m[1]}/releases/tags/{m[2]}")
        page = 1
        while True:
            assets = api(f"https://api.github.com/repos/{m[1]}/releases/{release['id']}/assets?per_page=100&page={page}")
            entry = next((a for a in assets if a["name"] == urllib.parse.unquote(m[3])), None)
            if entry:
                return entry["size"], (entry.get("digest") or "").removeprefix("sha256:")
            if len(assets) < 100:
                raise ValueError("the file is not in the release")
            page += 1
    raise ValueError("no API known for this host")


def check(item):
    url, problems, notes = item["url"], [], []
    if not url.startswith("https://"):
        return item, ["not https"], notes
    try:
        size, sha = known(url)
        if size != item["size"]:
            problems.append(f"size {item['size']} in the list, {size} at the host")
        if not sha:
            notes.append("the host publishes no checksum for it")
        elif sha != item["sha256"]:
            problems.append("the checksum differs from the host's")
    except Exception as e:
        problems.append(f"API: {e}")
    try:
        with request(url, "HEAD") as r:
            length = r.headers.get("Content-Length")
            if length and int(length) != item["size"]:
                problems.append(f"the server offers {length} bytes")
    except Exception as e:
        problems.append(f"not reachable: {e}")
    return item, problems, notes


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--out", help="write the results here as JSON")
    args = p.parse_args()
    items = [json.loads(line) for line in sys.stdin if line.startswith("{")]
    if not items:
        sys.exit("no links in the input")
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        results = list(pool.map(check, items))
    for item, problems, notes in results:
        print(f"{'FAILED' if problems else 'ok':6} {item['size']:>12}  {item.get('id', '')}  {item['url'].rsplit('/', 1)[-1]}"
              + "".join(f"\n         {x}" for x in problems + notes))
    failed = sum(1 for r in results if r[1])
    unproven = sum(1 for r in results if r[2])
    print(f"{len(results)} links: {len(results) - failed} ok, {failed} failed, {unproven} without a checksum from the host")
    if args.out:
        with open(args.out, "w") as f:
            json.dump([{**i, "problems": p, "notes": n} for i, p, n in results], f, indent=1, ensure_ascii=False)
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
