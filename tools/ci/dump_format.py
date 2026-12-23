"""Readable, bounded failure-dump formatting for the CI harnesses.

The full server/debug log is saved as an artifact. The visible failure dump is evidence a
person reads first, so it keeps decisions, stops and reasons, collapses repeated lines as xN,
and does not repeat hundreds of state snapshots that happened to be emitted while a dump
command was being captured.
"""
import re

_PREFIX = re.compile(r"^(?:\[[^\]]+\] )+(?:\([^)]+\) )?:? ?")
_DEBUG_TIME = re.compile(r"^(?:debug )?\d\d:\d\d:\d\d \[[^\]]+\] ")
_VOLATILE = re.compile(r"\b(?:motionY|fall|mining)=[^ ]+")
_SNAPSHOT = re.compile(r"\bsnapshot pos=")


def _key(line):
    """Identity of a log line for repeat collapsing: no timestamps, no volatile snapshot fields."""
    text = _PREFIX.sub("", line.strip())
    text = _DEBUG_TIME.sub("", text)
    text = _VOLATILE.sub("", text)
    return re.sub(r"\s+", " ", text).strip()


def collapse(lines, limit):
    """Collapse repeated lines (including short alternating cycles) as xN, keep the last `limit`.

    The first occurrence keeps its place and gains the repeat count; this preserves the order
    in which distinct things first happened while making a loop read as one line.
    """
    order = []
    by_key = {}
    for line in lines:
        line = line.rstrip()
        if not line:
            continue
        key = _key(line)
        if key in by_key:
            by_key[key][1] += 1
        else:
            entry = [line, 1]
            by_key[key] = entry
            order.append(entry)
    out = [line if n == 1 else f"{line}  [x{n}]" for line, n in order]
    return out[-limit:] if limit else out


def clean_section(lines, limit=260):
    """Clean one captured dump-command section.

    Snapshot lines emitted by the periodic debug snapshot while the harness waits for a command
    reply are not part of the reply: drop them and say how many were dropped. The in-game dump
    itself carries the last few distinct snapshots. Everything else is repeat-collapsed and
    bounded; mandatory sections (state, block map, timeline) fit well inside the bound.
    """
    kept, snapshots = [], 0
    for line in lines:
        if _SNAPSHOT.search(line) and "debug" in line:
            snapshots += 1
        else:
            kept.append(line)
    out = collapse(kept, limit)
    if snapshots:
        out.append(f"  [periodic snapshot lines omitted while capturing: {snapshots}; "
                   "last distinct snapshots are in the failure dump above]")
    return out


def meaningful_debug(lines, keys, limit=40):
    """Last meaningful debug lines for a milestone/scenario, snapshots excluded, repeats xN."""
    picked = [l.rstrip() for l in lines
              if " debug " in l and not _SNAPSHOT.search(l) and any(k in l for k in keys)]
    return collapse(picked, limit), len(picked)
