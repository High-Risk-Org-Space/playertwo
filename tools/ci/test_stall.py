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
print("stall detector OK (game ticks)")
