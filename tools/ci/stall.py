"""Early stall/loop abort for simulation harnesses.

Established no-progress cycle = same signature (position, goal, inventory)
across polls while the log repeats the same action lines. Legitimate long
work changes the signature: branch mining moves/gains ore, smelting changes
inventory, travel changes position/dimension. Waiting with a changing
progress counter (prospect advances, farm kills) resets via log progress.

Thresholds (wall seconds): bow run 50947131134 looped escape/hunt x13487
for the full 1562s cap; the cycle was established within seconds. 45s of
identical signature + >=20 repeats of one action line, or 120s identical
signature regardless, is orders of magnitude past established and still
>90% time saved vs a 1560s cap.
"""
import re
from collections import Counter

LOOP_SECONDS = 45
STALL_SECONDS = 120
LOOP_REPEATS = 20

_PROGRESS = re.compile(
    r"prospecting .* advances|farmed kill|Got \d+ minecraft:|mining .* broken|"
    r"smelt|enchant|level \d+ now|checkpoint|milestone", re.I)
_TS = re.compile(r"^\[[^\]]*\]\s*(\[[^\]]*\]\s*)*")
_NUM = re.compile(r"-?\d+(\.\d+)?")


def _norm(line):
    line = _TS.sub("", line.strip())
    line = re.sub(r"\[x\d+\]", "", line)
    return _NUM.sub("#", line)[:160]


class StallDetector:
    def __init__(self, loop_seconds=LOOP_SECONDS, stall_seconds=STALL_SECONDS):
        self.loop_seconds = loop_seconds
        self.stall_seconds = stall_seconds
        self.sig = None
        self.since = None
        self.lines = Counter()
        self.polls = 0

    def observe(self, now, signature, new_log_lines=()):
        """Return abort reason string, or None. signature: hashable progress state."""
        if signature != self.sig:
            self.sig, self.since, self.lines, self.polls = signature, now, Counter(), 0
            return None
        self.polls += 1
        for line in new_log_lines:
            if _PROGRESS.search(line):
                self.since, self.lines = now, Counter()
                return None
            n = _norm(line)
            if n and "debug" in line and "Player Two @" not in line and "snapshot pos=" not in line:
                self.lines[n] += 1
        held = now - self.since
        top, repeats = (self.lines.most_common(1) or [("", 0)])[0]
        if held >= self.loop_seconds and repeats >= LOOP_REPEATS:
            return (f"established loop: same position/goal/inventory for {int(held)}s, "
                    f"action repeated x{repeats}: {top}")
        if held >= self.stall_seconds:
            return (f"no progress: same position/goal/inventory for {int(held)}s "
                    f"({self.polls} polls, top repeat x{repeats}: {top})")
        return None
