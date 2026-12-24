#!/usr/bin/env python3
"""Regression: canopy loop aborts in game ticks; branch mining does not."""
import sys, pathlib
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from stall import StallDetector

# Canopy loop (run 50947131134): same sig, alternating escape/hunt lines.
# Poll every 600 game ticks; must abort by 0.1 day + one poll, not 2.7M ticks.
d = StallDetector(); sig = ((-248, 69, 22), "Obtain[bow]", (("stick", 61),))
reason = None
for t in range(0, 240000, 600):
    lines = [f"[t] debug escape/ascend rotate x{t}", "[t] debug hunt spider prey=none"] * 10
    reason = d.observe(t, sig, lines)
    if reason: break
assert reason and t <= 3000, (reason, t)
print(f"canopy loop aborted at {t} game ticks: {reason}")

# Branch mining over 10 game days: position/inventory advance, no abort.
d = StallDetector()
for t in range(0, 240000, 600):
    sig = ((-100 - t // 6000, -49, 0), "Obtain[diamond]", (("diamond", t // 24000),))
    assert d.observe(t, sig, [f"debug prospecting diamond_ore advances={t//600}"]) is None
print("branch mining 10 game days: no abort")

# Smelting with inventory change over 5 game days: no abort.
d = StallDetector()
for t in range(0, 120000, 600):
    sig = ((0, 64, 0), "Obtain[iron_ingot]", (("iron_ingot", t // 1200),))
    assert d.observe(t, sig, []) is None
print("smelting progress: no abort")

# Pure stillness aborts at 0.5 game day, not milestone cap.
d = StallDetector(); sig = ((1, 64, 1), "Obtain[bow]", ())
reason = None
for t in range(0, 240000, 600):
    reason = d.observe(t, sig, [])
    if reason: break
assert reason and t <= 2700, (reason, t)
print(f"stillness aborted at {t} game ticks: {reason}")
# Repeat markers are not actions: escape staircase climbing with only
# "(previous line repeated)" debug lines must not early-abort (50985839666).
d = StallDetector(); sig = ((-313, 13, -37), "Obtain[diamond_leggings]", ())
for t in range(0, 1800, 600):
    assert d.observe(t, sig, ["[playertwo] debug [Player Two] (previous line repeated 99 more times)"] * 30) is None
print("repeat markers: no abort")
print("stall detector OK (game ticks)")

# City doorway (run 51274020802): identical NAVPLAN replanned, body stuck
# 2111,64,8, wedge every ~102t, then idle to cap 6000. Must abort in
# hundreds of ticks after the wedge starts, not after 4,909 idle ticks.
d = StallDetector(); sig = ((2111, 64, 8), "GoTo 2122,64,5", ())
reason = None
for t in range(780, 6000, 102):
    lines = ["[t] debug approach step no progress: replanning to 2122, 66, 5 node=2113,64,8 index=2/13 dist=1.84 pos=2111, 64, 8",
             "[t] debug NAVPLAN kind=segment nodes=13 reached=true cost=12.828 placements=0 route=2111,64,8;2112,64,8;2113,64,8;2122,64,5"]
    reason = d.observe(t, sig, lines)
    if reason: break
assert reason and t - 780 <= 500, (reason, t)
print(f"city doorway aborted {t-780} ticks after wedge start: {reason}")

# Silent idle after skip (no log lines at all): stillness abort at 2400t.
d = StallDetector(); sig = ((2111, 64, 8), "GoTo 2122,64,5", ())
reason = None
for t in range(0, 6000, 300):
    reason = d.observe(t, sig, [])
    if reason: break
assert reason and t <= 2700, (reason, t)
print(f"silent idle aborted at {t} game ticks")

# Growing wait: progress counter changes, signature held, no abort.
d = StallDetector(); sig = ((5, -60, 5), "Obtain[wheat]", (("wheat_seeds", 3),))
for t in range(0, 24000, 600):
    assert d.observe(t, sig, [f"debug crop growing age={t//600}"]) is None
print("growing wait: no abort")

# Long travel: position changes every poll, no abort.
d = StallDetector()
for t in range(0, 24000, 300):
    assert d.observe(t, ((t // 10, 64, 5), "GoTo", ()), []) is None
print("long travel: no abort")

# Falling-sand clearing: mining progress + inventory/position change.
d = StallDetector()
for t in range(0, 6000, 300):
    sig = ((13, -49 + t // 3000, 5), "GoTo", (("sand", t // 600),))
    assert d.observe(t, sig, [f"debug mining sand broken count={t//300}"]) is None
print("falling-sand clearing: no abort")

# registerPoi repeat (segment 51304101027): identical registration decision
# event every poll (dbg emits at most every 100t), signature unchanged,
# nav idle underground. Was x19435 counted only in the post-stall dump;
# must abort in hundreds of ticks.
d = StallDetector(); sig = ((-4, 18, -163), "Obtain[feather]", (("feather", 3),))
reason = None
for t in range(0, 19435, 100):
    reason = d.observe(t, sig, ["[t] debug decision-event poi/registerPoi/ranch @ -19, 18, -155 minecraft:chicken herd=7"])
    if reason: break
assert reason and t <= 400, (reason, t)
print(f"registerPoi repeat aborted at {t} game ticks: {reason}")

# Any subsystem: identical brain decision repeated, no state change.
d = StallDetector(); sig = ((10, 64, 10), "Obtain[iron_ingot]", ())
reason = None
for t in range(0, 6000, 100):
    reason = d.observe(t, sig, ["[t] debug decision-event decision/brain/plan-failed iron_ingot have=0 need=1"])
    if reason: break
assert reason and t <= 400, (reason, t)
print(f"identical decision aborted at {t} game ticks")

# Legit decision events with changing counters/targets: no abort.
d = StallDetector(); sig = ((10, 64, 10), "Obtain[cobblestone]", ())
for t in range(0, 6000, 100):
    assert d.observe(t, sig, [f"[t] debug decision-event mining/mineCell/progress @ {10+t//100}, 64, 10 progress={t}"]) is None
print("changing decision events: no abort")

# Scaffold place/mine oscillation (segment 51425012327): inventory toggles
# dirt 15<->16 every poll, identical decision events repeat. Signature
# change each cycle must not reset the detector; abort in hundreds of ticks.
d = StallDetector(stall_ticks=6000)
reason = None
for i, t in enumerate(range(0, 168000, 100)):
    sig = ("overworld", (-41, 70, -18), "Obtain[iron_pickaxe]",
           (("dirt", 15 + i % 2), ("raw_iron", 3)))
    lines = ["[t] debug decision-event mining/mineCell/broken @ -40, 68, -18 air",
             "[t] debug scaffold: placed minecraft:dirt at -40, 68, -18"] * 5
    reason = d.observe(t, sig, lines)
    if reason: break
assert reason and t <= 1000, (reason, t)
print(f"scaffold oscillation aborted at {t} game ticks: {reason}")

# Returning to an old signature after a long trip is not a cycle: no abort.
d = StallDetector()
base = ((0, 64, 0), "Obtain[iron]", (("dirt", 15),))
assert d.observe(0, base, []) is None
for t in range(600, 60000, 600):
    assert d.observe(t, ((t // 600, 64, 0), "Obtain[iron]", (("dirt", 15),)), []) is None
assert d.observe(60000, base, []) is None
print("return to base signature: no abort")

# Harness enforcement (run 51477444836): goal failure / idle-enter during
# an unresolved ordered goal fails immediately; success, survival
# preemption, and idle-enter before any ordered goal starts (the spawn
# tick before the harness order lands, pack run 51592661284) do not.
from stall import GoalFailureDetector
d = GoalFailureDetector()
assert d.observe(["decision-event decision/brain/idle-enter Obtain[wooden_axe] from Follow[]; idle gate: queue=0"]) is None
assert d.observe(["decision-event decision/brain/goal-start Build[portal] from Stay[]; ordered/queued goal"]) is None
assert d.observe(["decision-event decision/brain/idle-enter Obtain[wooden_axe] from Follow[]; idle gate: queue=0"])
d = GoalFailureDetector()
d.observe(["decision-event decision/brain/goal-start Build[portal] from Stay[]; ordered/queued goal"])
assert d.observe(["decision-event decision/brain/goal-finished Build[portal] I couldn't build: stuck on obsidian"])
d = GoalFailureDetector(allow_idle=True)
d.observe(["decision-event decision/brain/goal-start Follow[] from Stay[]; ordered/queued goal"])
assert d.observe(["decision-event decision/brain/idle-enter Obtain[wooden_axe] from Follow[]"]) is None
d = GoalFailureDetector()
d.observe(["decision-event decision/brain/goal-start Obtain[sand] from Stay[]; ordered/queued goal"])
assert d.observe(["decision-event decision/brain/goal-finished Obtain[sand] Got 5 minecraft:sand.",
                  "decision-event decision/brain/idle-enter Obtain[wooden_pickaxe] from Follow[]; idle gate: queue=0"]) is None
# A queued next goal re-arms after the previous one finished.
assert d.observe(["decision-event decision/brain/goal-start Obtain[iron] from Follow[]; ordered/queued goal"]) is None
assert d.observe(["decision-event decision/brain/idle-enter Obtain[wooden_pickaxe] from Follow[]"])
print("goal failure fail-fast OK")
