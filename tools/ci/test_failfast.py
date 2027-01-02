#!/usr/bin/env python3
"""Option B fail-fast coverage: explicit allow_idle, failure say-lines, chained then."""
import os, subprocess, sys, pathlib

CI = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(CI))
from stall import GoalFailureDetector, scenario_allow_idle, chain_link_count

SETS = ["", "create", "botania", "techreborn", "tinkers", "pack", "perf", "backpacks",
        "trees", "veinminer", "polymorph", "water", "dragon", "outcomes"]

EXEMPT = {
    "craft a pickaxe from starting logs",
    "keep to a stock rule",
    "restock a marked slot from a chest",
    "restock a marked slot by crafting",
    "equip shield to offhand and better chestplate",
    "perception: every item/block name resolves exactly",
    "hungry companion eats its own food, hunger rises",
    "poisoned companion drinks milk cure",
    "hurt companion drinks healing potion",
    "lethal risk: totem held in offhand",
    "hungry with no food: planner obtains food",
    "cooperation: fresh companion takes spare tool from nearby chest",
    "default stocking: worn axe spare withdrawn from chest",
    "default stocking: worn pickaxe spare crafted from carried materials",
    "default stocking: missing hoe and shears stocked from chest",
    "dismiss removes the companion without respawning it",
    "get out from under a roof under water",
    "report a problem",
    "telemetry is on by default",
    "memory: storage POI still listed after walking away",
    "state: stay holds position while owner moves away",
    "state: follow owner across water",
}

PREVIOUSLY_MISSED = {
    "flatten an area to a marked block",
    "haul from one chest to another",
    "empty a chest into another",
    "fill a chest from another",
    "keep a chest stocked",
    "load a brewing stand",
    "die mid-order, respawn at spawn, retrieve its things and resume the order",
    "place a carried brewing stand and load it",
    "active goal runs without idle chores",
    "retrieve drops from flooded pocket after drowning",
    "stow into and take back out of a Traveler's Backpack",
    "stow into and take back out of a Sophisticated backpack",
    "stow into and take back out of an Inmis backpack",
    "put into and take out of an AE2 network",
    "put into and take out of a Refined Storage network",
    "have AE2 autocraft what a network is short of",
    "have Refined Storage autocraft what a network is short of",
}


def load_set(scenario_set):
    source = (CI / "scenarios.py").read_text()
    cut = source.index("\ndef wait_generated")

    class FakeProc:
        stdout = []
        def poll(self):
            return 0

    saved_argv, saved_env = sys.argv, dict(os.environ)
    saved_popen, saved_run = subprocess.Popen, subprocess.run
    try:
        sys.argv = ["scenarios.py", "fabric-1.21.1"]
        os.environ.pop("HEAD_MESSAGE", None)
        if scenario_set:
            os.environ["SCENARIO_SET"] = scenario_set
        else:
            os.environ.pop("SCENARIO_SET", None)
        subprocess.Popen = lambda *a, **k: FakeProc()
        subprocess.run = lambda *a, **k: None
        ns = {"__name__": "failfast_enumeration", "__file__": str(CI / "scenarios.py")}
        exec(compile(source[:cut], "scenarios.py", "exec"), ns)
    finally:
        sys.argv, subprocess.Popen, subprocess.run = saved_argv, saved_popen, saved_run
        os.environ.clear()
        os.environ.update(saved_env)
    return ns["SCENARIOS"]


import shutil
shutil.rmtree(CI.parent.parent / "fabric-1.21.1" / "run", ignore_errors=True)
rows = []
for st in SETS:
    for scenario in load_set(st):
        rows.append((st or "base", scenario))

assert len(rows) == 548, len(rows)
exempt = [(st, s[0]) for st, s in rows if scenario_allow_idle(s)]
enforced = [(st, s[0]) for st, s in rows if not scenario_allow_idle(s)]
assert len(exempt) == 28, (len(exempt), exempt)
assert len(enforced) == 520, len(enforced)

for st, name in exempt:
    if name.startswith("stay alive:"):
        assert "mining" not in name, name
    else:
        assert name in EXEMPT, name
assert sum(1 for _, name in exempt if name.startswith("stay alive:")) == 6

seen_missed = set()
for st, s in rows:
    if s[0] in PREVIOUSLY_MISSED:
        seen_missed.add(s[0])
        assert not scenario_allow_idle(s), s[0]
assert seen_missed == PREVIOUSLY_MISSED, sorted(PREVIOUSLY_MISSED - seen_missed)
print(f"explicit allow_idle: {len(rows)} entries, {len(exempt)} exempt, {len(enforced)} fail-fast")

START = "decision-event decision/brain/goal-start Obtain[sand]; ordered/queued goal"
START2 = "decision-event decision/brain/goal-start Obtain[diamond]; ordered/queued goal"
DONE = "decision-event decision/brain/goal-finished Obtain[sand] Got 5 minecraft:sand."
DONE2 = "decision-event decision/brain/goal-finished Obtain[diamond] Got 5 minecraft:diamond."
IDLE = "decision-event decision/brain/idle-enter Obtain[wooden_axe] from Follow[]; idle gate: queue=0"
SAY = "<Player 48> I couldn't get 5 minecraft:diamond."
DEBUG = "problem: I couldn't find or reach enough coal_ore"

d = GoalFailureDetector()
assert d.observe([START]) is None
assert d.observe([SAY])
d = GoalFailureDetector()
assert d.observe([START, "<Player Two> I couldn't reach the chest."])
d = GoalFailureDetector()
assert d.observe([START, DEBUG]) is None
d = GoalFailureDetector()
assert d.observe([START, "<Player Two> I'm stuck on diamond for now; I'll keep trying."]) is None
d = GoalFailureDetector()
assert d.observe([START, "<Player Two> I couldn't get my things back; carrying on."]) is None
print("failure say-line abort OK")

def harness_step(passed, detector, new_lines):
    if passed:
        return "pass"
    reason = detector.observe(new_lines)
    return "abort" if reason else "continue"

refusals = [
    "<Player Two> I couldn't sleep: it is day: cannot sleep until night, and no bed is standing.",
    "<Player Two> the eye didn't fly",
    "<Player Two> the blood orb isn't bound",
]
for line in refusals:
    d = GoalFailureDetector()
    d.observe([START])
    assert harness_step(True, d, [line]) == "pass", line
print("refusal pass-before-abort OK")

assert chain_link_count("get 1 oak planks then get 4 stick") == 2
assert chain_link_count(None, ["companion tell get 64 cobblestone then get 5 diamond"]) == 2
assert chain_link_count("get 5 sand") == 1

d = GoalFailureDetector(chain_links=2)
assert d.observe([START]) is None
assert d.observe([DONE]) is None
assert d.observe([IDLE])
d = GoalFailureDetector(chain_links=2)
d.observe([START, DONE, START2, DONE2])
assert d.observe([IDLE]) is None
d = GoalFailureDetector()
d.observe([START, DONE])
assert d.observe([IDLE]) is None
print("chained then mid-chain idle abort OK")

d = GoalFailureDetector(allow_idle=True)
d.observe([START])
assert d.observe([IDLE, SAY]) is None
print("explicit allow_idle exemption OK")


# --- v2 sweep harness false-fails -------------------------------------------------------
# After a successful ordered goal the brain returns to Follow[] and logs it as an
# "ordered/queued goal"; that must not re-arm idle-enter fail-fast before the next proof poll.
FOLLOW_BACK = "decision-event decision/brain/goal-start Follow[] from Obtain[item=minecraft:oak_log, count=1]; ordered/queued goal; categories=State management"
START_LOG = "decision-event decision/brain/goal-start Obtain[item=minecraft:oak_log, count=1] from Stay[]; ordered/queued goal"
DONE_LOG = "decision-event decision/brain/goal-finished Obtain[item=minecraft:oak_log, count=1] Got 1 minecraft:oak_log."
d = GoalFailureDetector()
assert d.observe([START_LOG, DONE_LOG, FOLLOW_BACK]) is None
assert d.observe([IDLE]) is None, "idle-enter after a successful goal must not abort"
print("post-success Follow goal-start does not re-arm idle abort OK")

# Abandonment before success still aborts, even after Follow/Stay transitions at setup.
d = GoalFailureDetector()
assert d.observe(["decision-event decision/brain/goal-start Stay[] from Follow[]; ordered/queued goal"]) is None
assert d.observe([START_LOG]) is None
assert d.observe([IDLE]), "idle-enter while the ordered goal is unresolved still aborts"

# Chained order: Follow back after the first link keeps the detector armed for the next link.
d = GoalFailureDetector(chain_links=2)
d.observe([START, DONE, FOLLOW_BACK])
assert d.observe([IDLE]), "mid-chain idle-enter still aborts"
print("unresolved and mid-chain idle-enter still abort OK")

# Harness source checks: fresh gametime baseline, cap grace polls, final proof poll before abort.
src = (CI / "scenarios.py").read_text()
assert "g0 = GAMETIME[0] if TIME_FRESH[0] else None" in src, "g0 must come from this scenario's own time reply"
assert "if g0 is None and TIME_FRESH[0]: g0 = GAMETIME[0]" in src
assert "LATE_REPLY_WAIT" in src and "TIME_FRESH[0] = True" in src
assert "cap_grace < CAP_GRACE_POLLS" in src
assert "def final_proof()" in src and "proof met on final poll before abort" in src
print("harness fresh-g0, cap grace and final proof poll present OK")
assert "log_seen = mark" in src, "fail-fast must observe goal-start lines emitted during setup"
assert 'end_marker = "P2PROBE DONE %d" % PROBE_SEQ[0]' in src, "probe end marker must not contain the probe marker"
assert "return any(marker in l and end_marker not in l for l in lines[mark:])" in src, "probe must judge its own reply"


# --- playthrough.py bracketed status() / send_order() harness tests ---------------------
def _load_playthrough_helpers():
    import re, time as _time
    p_src = (CI / "playthrough.py").read_text()
    start = p_src.index("DIMS = (")
    end = p_src.index("\ndef failure_dump(")
    class FakeProc:
        def poll(self):
            return None
    class FakeTime:
        def __init__(self):
            self.now = 0.0
        def time(self):
            return self.now
        def sleep(self, dt):
            self.now += dt
    ns = {"re": re, "time": FakeTime(), "proc": FakeProc(), "lines": [], "send": lambda cmd, pause=0: None}
    exec(compile(p_src[start:end], "playthrough.py", "exec"), ns)
    return ns

# (a) Late overworld status reply arriving before nether's STATUS_START must not be tagged the_nether.
pt = _load_playthrough_helpers()
def _late_overworld_send(cmd, pause=0):
    if cmd == "say STATUS_START 1 minecraft:overworld":
        pt["lines"].append("[Server] STATUS_START 1 minecraft:overworld\n")
    elif cmd == "time query gametime":
        pt["lines"].append("The time is 12345\n")
    elif cmd == "say STATUS_END 1 minecraft:overworld":
        # Overworld reply didn't make it before STATUS_END 1.
        pt["lines"].append("[Server] STATUS_END 1 minecraft:overworld\n")
    elif cmd == "say STATUS_START 2 minecraft:the_nether":
        # Late overworld reply leaks BEFORE nether's STATUS_START.
        pt["lines"].append("Player Two @ -432, 62, -1568 goal=Follow[] inv={minecraft:ender_eye=18}\n")
        pt["lines"].append("[Server] STATUS_START 2 minecraft:the_nether\n")
    elif cmd == "say STATUS_END 2 minecraft:the_nether":
        pt["lines"].append("[Server] STATUS_END 2 minecraft:the_nether\n")
    elif cmd == "say STATUS_START 3 minecraft:the_end":
        pt["lines"].append("[Server] STATUS_START 3 minecraft:the_end\n")
    elif cmd == "say STATUS_END 3 minecraft:the_end":
        pt["lines"].append("[Server] STATUS_END 3 minecraft:the_end\n")
pt["send"] = _late_overworld_send
gt, dim, goal, inv, pos = pt["status"]()
assert gt == 12345 and dim is None and pos is None, (gt, dim, pos)

# Matching overworld bracket still succeeds cleanly.
pt = _load_playthrough_helpers()
def _ok_overworld_send(cmd, pause=0):
    if cmd.startswith("say STATUS_START "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
    elif cmd == "time query gametime":
        pt["lines"].append("The time is 22222\n")
    elif cmd == "execute in minecraft:overworld run companion status":
        pt["lines"].append("Player Two @ -432, 62, -1568 goal=Explore[kind=end] inv={minecraft:ender_eye=18}\n")
    elif cmd.startswith("say STATUS_END "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
pt["send"] = _ok_overworld_send
gt, dim, goal, inv, pos = pt["status"]()
assert (gt, dim, goal, pos) == (22222, "minecraft:overworld", "Explore[kind=end]", (-432, 62, -1568)), (gt, dim, goal, pos)
assert inv == {"minecraft:ender_eye": 18}, inv

# (b) send_order() detects "You don't have a companion here" strictly inside ORDER_START/ORDER_END.
pt = _load_playthrough_helpers()
def _missing_order_send(cmd, pause=0):
    if cmd.startswith("say ORDER_START "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
    elif "companion tell " in cmd:
        pt["lines"].append("You don't have a companion here. Use /companion spawn.\n")
    elif cmd.startswith("say ORDER_END "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
pt["send"] = _missing_order_send
omark, missing = pt["send_order"]("minecraft:the_nether", (-432, 62, -1568), "enter the end")
assert omark == 0 and missing is True, (omark, missing)

# Fast-fail diagnostic messages exist in playthrough.py for dim is None and retry failure.
pt_src = (CI / "playthrough.py").read_text()
assert "order delivery failed: companion not found in any dimension after status refresh" in pt_src
assert 'f"order delivery failed: companion not found in {dim} after status refresh"' in pt_src

# (c) GoalFailureDetector observes goal-start emitted BEFORE ORDER_END when log_seen = order_mark.
pt = _load_playthrough_helpers()
pt["lines"].append("old line\n")
def _order_with_goal_start(cmd, pause=0):
    if cmd.startswith("say ORDER_START "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
    elif "companion tell " in cmd:
        pt["lines"].append("decision-event decision/brain/goal-start Explore[kind=end]; ordered/queued goal\n")
    elif cmd.startswith("say ORDER_END "):
        pt["lines"].append("[Server] " + cmd[4:] + "\n")
pt["send"] = _order_with_goal_start
omark, missing = pt["send_order"]("minecraft:overworld", (-432, 62, -1568), "enter the end")
assert omark == 1 and missing is False
d = GoalFailureDetector()
assert d.observe(pt["lines"][omark:]) is None
assert d.observe(["decision-event decision/brain/idle-enter Obtain[item=minecraft:iron_axe, count=1] from Follow[]; idle gate: queue=0"])
print("playthrough bracketed status(), send_order(), and goal-start arming OK")
