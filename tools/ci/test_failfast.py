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
