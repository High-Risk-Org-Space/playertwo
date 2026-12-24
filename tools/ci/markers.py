#!/usr/bin/env python3
"""Reads commit message / PR title / PR body text on stdin and prints KEY=VALUE lines for $GITHUB_OUTPUT.

  [scenario:<regex>]  run only scenarios whose name matches (several markers are OR-ed)
  [module:<name>]     module to run them on (default fabric-1.21.1; use a loader-specific one only when the behaviour is)
  [set:<name>]        scenario set (e.g. water); default is the base set
The text is untrusted, so only an allowlisted module/set is accepted and the regex is never put in a shell command line.
"""
import re, sys

MODULES = ("fabric-1.21.1", "neoforge-1.21.1", "fabric-1.20.1", "forge-1.20.1")
text = sys.stdin.read()
regexes = [r.strip() for r in re.findall(r"\[scenario:((?:\\\]|[^\]])+)\]", text) if r.strip()]
modules = [m for m in re.findall(r"\[module:([^\]]+)\]", text) if m in MODULES]
sets = re.findall(r"\[set:([a-z]+)\]", text)
for r in regexes:
    re.compile(r)  # a broken regex fails here with a clear message
print("regex=" + "|".join(f"(?:{r})" for r in regexes) if regexes else "regex=")
print("module=" + (modules[0] if modules else "fabric-1.21.1"))
print("set=" + (sets[0] if sets else ""))
