#!/usr/bin/env python3
"""
The highest build number and the highest versionCode in the update server's answers (GET /api/updates), for publish.sh.

    highest_build.py <answer.json>...   ->   "97 22101097", or "0 0" when nothing is out

A versionCode is the version and then the build number, three digits (app/build.gradle.kts): 2.21.1 build 97 -> 22101097.
The label says the build as well ("2.21.1 (build 97) ..."); the higher of the two counts. An answer that isn't the
server's stops the publish: a number is never guessed.
"""
import json
import re
import sys


def highest(answers: list) -> tuple:
    build = code = 0
    for a in answers:
        if not isinstance(a, dict) or "update" not in a:
            raise ValueError("not an answer of the update server")
        u = a["update"]
        if u is None:
            continue                         # nothing out there
        v = u["version"]
        if type(v) is not int or v <= 0:
            raise ValueError(f"no versionCode in the answer: {v!r}")
        m = re.search(r"\(build (\d+)\)", u.get("label") or "")
        build = max(build, v % 1000, int(m[1]) if m else 0)
        code = max(code, v)
    return build, code


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    read = []
    for name in sys.argv[1:]:
        with open(name, encoding="utf-8") as f:
            read.append(json.load(f))
    print(*highest(read))
