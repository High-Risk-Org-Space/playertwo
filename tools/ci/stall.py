"""Early stall/loop abort for simulation harnesses.

Established no-progress cycle = same signature (position, goal, inventory)
across polls while the log repeats the same action lines. Legitimate long
work changes the signature: branch mining moves/gains ore, smelting changes
inventory, travel changes position/dimension. Waiting with a changing
progress counter (prospect advances, farm kills) resets via log progress.

Thresholds are game ticks (24000/day), never wall time: bow run
50947131134 looped escape/hunt x13487 for 2715897 game ticks. A cycle
repeated >=20 times over 2400 ticks (0.1 day), or 12000 ticks (0.5 day)
of identical signature regardless, is established long before that.
Wall time is reported for CI cost only.
"""
import re
from collections import Counter

LOOP_TICKS = 2400  # 0.1 game day
STALL_TICKS = 12000  # 0.5 game day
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


# Identical-replan fail-fast (city doorway, run 51274020802): identical
# 13-node route replanned at ticks 1033/1135/1237/1339 from unchanged body
# cell 2111,64,8, then nav idle 4909 ticks to cap. One identical replan can
# be transient (falling-column clearing); second is a repeat wedge whose
# exclusion must change the route; third identical plan/wedge from same
# state is a proven loop -- abort then (~204t of no-progress), not at cap.
IDENTICAL_REPLAN_LIMIT = 3
_WEDGE = re.compile(r"approach step (?:no progress|wedged): replanning to ([-\d, ]+) node=([-\d,]+).*?pos=([-\d, ]+)")
_PLAN = re.compile(r"NAVPLAN .*?route=([-\d,;]+)")
_ABORT = re.compile(r"IDENTICAL_REPLAN_LOOP.*")


class StallDetector:
    def __init__(self, loop_ticks=LOOP_TICKS, stall_ticks=STALL_TICKS):
        self.loop_ticks = loop_ticks
        self.stall_ticks = stall_ticks
        self.sig = None
        self.since = None
        self.lines = Counter()
        self.polls = 0
        self.nav_repeats = Counter()

    def observe(self, now, signature, new_log_lines=()):
        """Return abort reason or None. now = game tick; signature: progress state."""
        # Nav identical-replan loop: checked regardless of signature polls,
        # because the wedge period (~102t) is far below the generic bounds.
        for line in new_log_lines:
            m = _ABORT.search(line)
            if m:
                return f"identical-replan loop abort at {int(now)} game ticks: {m[0][:160]}"
            m = _WEDGE.search(line) or _PLAN.search(line)
            if m:
                key = m[0] if _PLAN.search(line) else f"wedge to={m[1].strip()} node={m[2]} pos={m[3].strip()}"
                self.nav_repeats[key] += 1
                if self.nav_repeats[key] >= IDENTICAL_REPLAN_LIMIT:
                    return (f"identical-replan loop: same plan/wedge x{self.nav_repeats[key]} "
                            f"from unchanged state at {int(now)} game ticks: {key[:160]}")
        if signature != self.sig:
            self.sig, self.since, self.lines, self.polls = signature, now, Counter(), 0
            return None
        self.polls += 1
        for line in new_log_lines:
            if _PROGRESS.search(line):
                self.since, self.lines = now, Counter()
                return None
            n = _norm(line)
            if n and "debug" in line and "Player Two @" not in line and "snapshot pos=" not in line and "previous line repeated" not in line and "diag " not in line:  # repeat markers/diag are not actions (diamond gear run 50985839666)
                self.lines[n] += 1
        held = now - self.since
        top, repeats = (self.lines.most_common(1) or [("", 0)])[0]
        if held >= self.loop_ticks and repeats >= LOOP_REPEATS:
            return (f"established loop: same position/goal/inventory for {int(held)} game ticks ({held/24000:.2f} days), "
                    f"action repeated x{repeats}: {top}")
        if held >= self.stall_ticks:
            return (f"no progress: same position/goal/inventory for {int(held)} game ticks ({held/24000:.2f} days) "
                    f"({self.polls} polls, top repeat x{repeats}: {top})")
        return None
