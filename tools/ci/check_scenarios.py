#!/usr/bin/env python3
"""Fail on scenario-harness patterns that only break in the full nightly suite.

Two rules, both from nightly run 50903663031 (dev 5178533), where the four
*-scenarios checks (#109/#111/#112/#116) were the remaining failures:

1. No hard-coded roster address ("companion tell p2 ...") in a scenario.
   A companion's roster number depends on how many scenarios ran before it
   in the same server (the portal companion was Player 48, not Player Two),
   so "p2" addressed nobody, the nether place was never marked, and the
   portal scenario burned its whole 240 s limit on every loader while
   passing when run alone. Address a companion by where it stands
   ("execute in <dim> positioned ... run companion tell ...") instead.
2. Coin-flip mob farms keep a spawn cap of at least 16. Pearl/rod/tear
   drops are 0-1 per kill, so cap 8 misses every time with probability
   1/256 per loader; cap 16 makes it 1/65536. The scenario time limits
   are the real budget and are unchanged.

usage: check_scenarios.py
"""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
os.chdir(ROOT)

problems = []
for name in sorted(os.listdir("tools/ci")):
    if not name.endswith(".py") or name.startswith("check_"):
        continue
    path = os.path.join("tools/ci", name)
    for lineno, line in enumerate(open(path), 1):
        if re.search(r"\btell p\d+\b", line):
            problems.append(
                f"{path}:{lineno}: hard-coded roster address in {line.strip()!r}; "
                "the number depends on suite position, address by position/dimension instead")
        m = re.search(r'\bfarming\("[^"]+",\s*"[^"]+",\s*\d+,\s*(\d+)', line)
        if m and int(m.group(1)) < 16:
            problems.append(
                f"{path}:{lineno}: farming spawn cap {m.group(1)} < 16; "
                "a coin-flip drop misses cap 8 with probability 1/256 per loader")

if problems:
    print("check_scenarios: scenario pattern(s) that break in the full suite:", file=sys.stderr)
    for p in problems:
        print(f"  {p}", file=sys.stderr)
    sys.exit(1)
print("check_scenarios: no hard-coded roster addresses, farm caps >= 16")
