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
    assert d.observe(t, sig, ["debug prospecting diamond_ore advances=12"]) is None
print("branch mining 10 game days: no abort")

# Smelting with inventory change over 5 game days: no abort.
d = StallDetector()
for t in range(0, 120000, 600):
    sig = ((0, 64, 0), "Obtain[iron_ingot]", (("iron_ingot", t // 6000),))
    assert d.observe(t, sig, []) is None
print("smelting progress: no abort")

# Pure stillness aborts at 0.5 game day, not milestone cap.
d = StallDetector(); sig = ((1, 64, 1), "Obtain[bow]", ())
reason = None
for t in range(0, 240000, 600):
    reason = d.observe(t, sig, [])
    if reason: break
assert reason and t <= 12600, (reason, t)
print(f"stillness aborted at {t} game ticks: {reason}")
# Repeat markers are not actions: escape staircase climbing with only
# "(previous line repeated)" debug lines must not early-abort (50985839666).
d = StallDetector(); sig = ((-313, 13, -37), "Obtain[diamond_leggings]", ())
for t in range(0, 6000, 600):
    assert d.observe(t, sig, ["[playertwo] debug [Player Two] (previous line repeated 99 more times)"] * 30) is None
print("repeat markers: no abort")

# City doorway identical-replan loop (51274020802): same wedge node+pos
# every ~102t must abort at the 3rd repeat, not burn 4909 idle ticks.
d = StallDetector(); sig = ((2111, 64, 8), "GoTo[2122,64,5]", ())
wedge = "[t] debug [Player Two] approach step no progress: replanning to 2122, 66, 5 node=2113,64,8 index=2/13 dist=1.84 pos=2111, 64, 8 exact=2111.7,64.0,8.11"
assert d.observe(1033, sig, [wedge]) is None
assert d.observe(1135, sig, [wedge]) is None
reason = d.observe(1237, sig, [wedge])
assert reason and "identical-replan loop" in reason, reason
print(f"city identical-replan aborted at 1237 game ticks: {reason}")

# Transient wedges at successive nodes (falling column) never abort.
d = StallDetector()
for i, x in enumerate((9, 11, 13, 14)):
    line = f"[t] debug approach step no progress: replanning to 18, -47, 5 node={x},-49,5 pos={x-2}, -49, 5"
    assert d.observe(249 + i * 150, ((x - 2, -49, 5), "GoTo", ()), [line]) is None
print("transient successive wedges: no abort")

# Runtime IDENTICAL_REPLAN_LOOP event aborts immediately with its reason.
d = StallDetector()
reason = d.observe(1237, sig, ["debug IDENTICAL_REPLAN_LOOP: identical plan x3 to 2122, 64, 5"])
assert reason and "IDENTICAL_REPLAN_LOOP" in reason, reason
print("runtime identical-replan event: immediate abort")
print("stall detector OK (game ticks)")
