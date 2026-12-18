#!/usr/bin/env python3
"""Sum JUnit XML results under a folder (stdlib only, project-agnostic).

Usage: junit-summary.py [RESULTS_DIR ...]   (default: every */build/test-results folder)

Prints "tests=N failures=N errors=N skipped=N" and the failing test names.
Exits 1 when anything failed or no result file was found.
"""
import glob
import sys
import xml.etree.ElementTree as ET


def main(argv):
    roots = argv[1:] or glob.glob("**/build/test-results", recursive=True)
    files = [f for r in roots for f in glob.glob(r + "/**/*.xml", recursive=True)]
    total = dict(tests=0, failures=0, errors=0, skipped=0)
    failed = []
    for path in files:
        try:
            suite = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for s in ([suite] if suite.tag == "testsuite" else suite.iter("testsuite")):
            for k in total:
                total[k] += int(s.get(k, 0) or 0)
            for case in s.iter("testcase"):
                if case.find("failure") is not None or case.find("error") is not None:
                    failed.append(f"{case.get('classname')}.{case.get('name')}")
    print(" ".join(f"{k}={v}" for k, v in total.items()))
    for name in failed:
        print("FAILED", name)
    return 1 if (failed or not files or total["tests"] == 0) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
