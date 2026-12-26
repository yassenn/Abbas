#!/usr/bin/env python3
"""Reads the output of `gradle dependencies` and prints each library once, as group:name:version (the version really used)."""
import re
import sys

found = set()
for line in sys.stdin:
    m = re.match(r"^[| ]*[+\\]--- ([^: ]+):([^: ]+)(?::([^ ]+))?(?: -> ([^ ]+))?", line)
    if m and (m[4] or m[3]):
        found.add(f"{m[1]}:{m[2]}:{(m[4] or m[3]).split(':')[-1]}")
print("\n".join(sorted(found)))
