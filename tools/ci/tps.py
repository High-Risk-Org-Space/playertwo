#!/usr/bin/env python3
"""Ticks per second a test server really ran at, from the "time query gametime" replies in its logs (20 is full speed).
usage: tps.py <log>...   prints "<average> | <worst>" over windows of at least 10 s."""
import re, sys

LINE = re.compile(r"^\[(\d\d):(\d\d):(\d\d)\].*The time is (\d+)")


def rates(path):
    start = None
    for line in open(path, errors="replace"):
        if "WORLD READY" in line:  # don't average in the time spent generating
            start = None
        m = LINE.match(line)
        if not m:
            continue
        h, mi, s, tick = map(int, m.groups())
        now = h * 3600 + mi * 60 + s
        if start is None or tick < start[1]:  # first reply, or a fresh world
            start = (now, tick)
        elif (now - start[0]) % 86400 >= 10:
            yield tick - start[1], (now - start[0]) % 86400
            start = (now, tick)


windows = [w for path in sys.argv[1:] for w in rates(path)]
if windows:
    print(f"{sum(t for t, _ in windows) / sum(s for _, s in windows):.1f} | {min(t / s for t, s in windows):.1f}")
else:
    print("- | -")
