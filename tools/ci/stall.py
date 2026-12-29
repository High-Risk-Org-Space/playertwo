"""Repo-wide early stall/loop abort for every simulation harness.

One detector for all scenario types (nav, goto, gather, craft, segment
milestones, nav-perf): an established no-progress cycle fails fast with a
dump reason instead of burning the cap. Three established patterns, all
judged in game ticks while the progress signature (position, goal,
inventory) is unchanged:

1. Identical plan/decision fingerprint replanned >=3 times (city doorway,
   run 51274020802: identical 13-node NAVPLAN x5, then 4,909 idle ticks).
   Decision/registration events count the same as plans (segment
   51304101027: registerPoi x19435 — ring-only events never reached this
   detector, and the fingerprint regex matched plan/nav lines only).
2. Same action line repeated >=8 times over >=600 ticks (canopy loop,
   run 50947131134: escape/hunt x13487).
3. Pure stillness: signature unchanged for stall_ticks with no progress.

Legitimate long work does not false-abort: branch mining moves/gains,
smelting/growing/brewing change inventory or emit progress lines whose
counters change, long travel changes position. A progress line only
resets the clock when its exact text (counters included) is new; the
identical progress line repeated is a repeat, not progress.
"""
import re
from collections import Counter

LOOP_TICKS = 600
LOOP_REPEATS = 8
PLAN_REPEATS = 3
PLAN_TICKS = 200
STALL_TICKS = 2400  # 0.1 game day of identical signature, no progress

_PROGRESS = re.compile(
    r"prospecting .* advances|farmed kill|Got \d+ minecraft:|mining .* broken|"
    r"smelt|enchant|level \d+ now|checkpoint|milestone|growing|ripen|"
    r"cooking|brewing|ferment|waiting .* \d|progress", re.I)
_PLAN = re.compile(
    r"NAVPLAN|plan for |step \d+/\d+|skipping .* for |approach step|"
    r"wedged repeatedly|replanning to", re.I)
# Any identical decision/registration event repeated with no state change is
# the same established loop as an identical replan, whatever subsystem made it.
_DECISION = re.compile(r"decision-event|registerPoi", re.I)
_TS = re.compile(r"^\[[^\]]*\]\s*(\[[^\]]*\]\s*)*")
_NUM = re.compile(r"-?\d+(\.\d+)?")


def _norm(line, keep_numbers=False):
    line = _TS.sub("", line.strip())
    line = re.sub(r"\[x\d+\]", "", line)
    if not keep_numbers:
        line = _NUM.sub("#", line)
    return line[:200]


class StallDetector:
    def __init__(self, loop_ticks=LOOP_TICKS, stall_ticks=STALL_TICKS,
                 loop_repeats=LOOP_REPEATS, plan_repeats=PLAN_REPEATS):
        self.loop_ticks = loop_ticks
        self.stall_ticks = stall_ticks
        self.loop_repeats = loop_repeats
        self.plan_repeats = plan_repeats
        self.sig = None
        self.since = None
        self.lines = Counter()
        self.plans = Counter()
        self.decisions = Counter()
        self.progress_seen = set()
        self.polls = 0
        self.sig_seen = {}  # signature -> last tick seen (cycle detection)

    def is_progressing(self, now):
        """True while the detector has seen a state change or progress line recently."""
        return self.since is not None and (now - self.since) < self.stall_ticks

    def _reset(self, now, signature):
        self.sig, self.since = signature, now
        self.lines, self.plans, self.decisions = Counter(), Counter(), Counter()
        self.progress_seen, self.polls = set(), 0
        # sig_seen survives resets (pruned by age in observe): clearing it
        # here destroyed the cycle memory the oscillation check needs.
        self.sig_seen[signature] = now

    def observe(self, now, signature, new_log_lines=()):
        """Return abort reason or None. now = game tick; signature: progress state."""
        if signature != self.sig:
            # Revisiting a recently-seen signature is a cycle, not progress:
            # place/mine scaffold toggled dirt 15<->16 every ~15 ticks, so
            # the signature changed each cycle and counters reset, letting
            # an established loop run to cap (segment 51425012327 x7840).
            # Keep counters/progress_seen across oscillation; only a
            # genuinely new signature (or one not seen for a while, e.g.
            # returning to base after a trip) resets the episode.
            last = self.sig_seen.get(signature)
            if last is None or now - last > 2000:
                self._reset(now, signature)
                return None
            self.sig = signature
        self.sig_seen[signature] = now
        if len(self.sig_seen) > 512:
            self.sig_seen = {k: v for k, v in self.sig_seen.items() if now - v <= 2000}
        self.polls += 1
        for line in new_log_lines:
            if "previous line repeated" in line or "snapshot pos=" in line or " diag " in line:
                continue  # repeat markers/diag are not actions (run 50985839666)
            if _DECISION.search(line):
                self.decisions[_norm(line, keep_numbers=True)] += 1
            if _PROGRESS.search(line):
                exact = _norm(line, keep_numbers=True)
                if exact not in self.progress_seen:
                    self.progress_seen.add(exact)
                    self.since, self.lines, self.plans, self.decisions = now, Counter(), Counter(), Counter()
                continue  # progress lines are never loop actions
            if _PLAN.search(line):
                self.plans[_norm(line, keep_numbers=True)] += 1
            n = _norm(line)
            if n and "debug" in line and "Player Two @" not in line:
                self.lines[n] += 1
        held = now - self.since
        plan, plan_repeats = (self.plans.most_common(1) or [("", 0)])[0]
        decision, decision_repeats = (self.decisions.most_common(1) or [("", 0)])[0]
        top, repeats = (self.lines.most_common(1) or [("", 0)])[0]
        aware = f"signature={signature!r}"
        if held >= PLAN_TICKS and decision_repeats >= self.plan_repeats:
            return (f"identical decision event repeated x{decision_repeats} with no state change over "
                    f"{int(held)} game ticks; aware: {aware}; progressing: no; "
                    f"why: same decision fingerprint: {decision}")
        if held >= PLAN_TICKS and plan_repeats >= self.plan_repeats:
            return (f"identical plan replanned x{plan_repeats} with no state change over "
                    f"{int(held)} game ticks; aware: {aware}; progressing: no; "
                    f"why: same decision fingerprint: {plan}")
        if held >= self.loop_ticks and repeats >= self.loop_repeats:
            return (f"established loop: same position/goal/inventory for {int(held)} game ticks, "
                    f"action repeated x{repeats}: {top}; aware: {aware}; progressing: no")
        if held >= self.stall_ticks:
            return (f"no progress: same position/goal/inventory for {int(held)} game ticks "
                    f"({self.polls} polls, top repeat x{repeats}: {top}, "
                    f"identical plans x{plan_repeats}); aware: {aware}; progressing: no; "
                    f"why: nav/action idle with unchanged state")
        return None


_IDLE_ENTER = re.compile(r"decision-event .*idle-enter", re.I)
_GOAL_FINISHED = re.compile(r"decision-event .*goal-finished", re.I)
_GOAL_START_ORDERED = re.compile(r"decision-event .*goal-start .*ordered/queued goal", re.I)
_RETURN_TO_IDLE_STATE = re.compile(r"goal-start (Follow|Stay)\[\] from (?!Follow\[\]|Stay\[\])", re.I)
_GOAL_FAILURE = re.compile(
    r"couldn't|stuck|don't know|failed|can't|nowhere|I need|problem|"
    r"not enough|no reachable|unreachable", re.I)


_SAY_FAILURE = re.compile(
    r"<Player (?:Two|\d+)> (I couldn't(?! build the (shelter|portal frame)| reach the rest of that tree| get my things back)|I didn't understand|I don't know how to get|"
    r"I fell at|.*no fortress found|.*the eye didn't fly|.*I've thrown \d+ eyes|"
    r".*there's no (lit portal|end portal)|.*I don't know a place|"
    r".*need eyes of ender|.*dug down to .*no end portal|"
    r".*lava or water blocks the way down|.*not allowed to dig)", re.I)


def scenario_allow_idle(scenario):
    """Explicit 4th tuple field. Missing means fail-fast stays on."""
    return len(scenario) > 3 and scenario[3] is True


def chain_link_count(order, gear=()):
    """How many ordered links a scenario asked for, including orders sent in gear."""
    texts = []
    if order:
        texts.append(order)
    for g in gear or ():
        if isinstance(g, str) and "companion tell " in g:
            texts.append(g.split("companion tell ", 1)[1])
    links = 1
    for t in texts:
        links = max(links, 1 + len(re.findall(r"\bthen\b", t)))
    return links


class GoalFailureDetector:
    """Immediate fail-fast for an unresolved ordered goal/milestone.

    Proof already satisfied is checked by the harness first and passes.
    Before proof, a goal-finished with a failure/stuck reason, a failure
    say-line from the companion itself, or an idle-enter while the ordered
    goal is unresolved, fails at that tick.

    allow_idle is an explicit scenario flag for follow/stay autonomy and
    passive checks. It is not inferred from the order text or the name.

    A successful goal-finished disarms the detector only when no chained
    link remains. Between "then" links it stays armed, so an idle-enter
    before the next link starts fails fast. After the last link succeeds,
    the idle chore on the next tick is after resolution, not abandonment
    (arena 51518564033: Got 5 sand t=3282, idle-enter t=3283, stale poll).

    Idle-enter before any ordered goal starts is ignored: a companion can
    tick once at spawn before the harness order lands.
    """

    def __init__(self, allow_idle=False, chain_links=1):
        self.allow_idle = allow_idle
        self.chain_links = max(1, chain_links)
        self.successes = 0
        self.active = False
        self.resolved = False  # the ordered goal (every chained link) finished successfully

    def observe(self, new_log_lines):
        for line in new_log_lines:
            if _GOAL_START_ORDERED.search(line):
                # After the ordered goal finished, the brain goes back to Follow[]/Stay[] and logs
                # that as "goal-start Follow[] from Obtain[...]; ordered/queued goal". That is not a
                # new order: re-arming here made the idle chore right after success abort the
                # scenario before the next proof poll (branched trees, shelter bed, guardian hunt).
                if (self.resolved or not self.active) and _RETURN_TO_IDLE_STATE.search(line):
                    continue
                self.active = True
                self.resolved = False
            elif _GOAL_FINISHED.search(line):
                if self.active and _GOAL_FAILURE.search(line):
                    return "goal-finished failure before milestone proof: " + line.strip()[:200]
                if self.active:
                    self.successes += 1
                    if self.successes >= self.chain_links:
                        self.active = False
                        self.resolved = True
            elif self.active and not self.allow_idle and _SAY_FAILURE.search(line):
                return "failure say-line before milestone proof: " + line.strip()[:200]
            elif self.active and not self.allow_idle and _IDLE_ENTER.search(line):
                return "idle-enter before milestone proof: " + line.strip()[:200]
        return None


def goal_failure_reason(new_log_lines, allow_idle=False):
    """One-batch form of GoalFailureDetector (state does not carry over)."""
    return GoalFailureDetector(allow_idle=allow_idle).observe(new_log_lines)
