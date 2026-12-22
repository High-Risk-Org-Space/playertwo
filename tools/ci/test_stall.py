#!/usr/bin/env python3
"""Regression: canopy escape/hunt loop aborts early; branch mining does not."""
import sys, pathlib
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from stall import StallDetector

# Canopy loop: same pos/goal/inv, alternating escape/hunt lines (run 50947131134)
d = StallDetector(); sig = ((-248, 69, 22), "Obtain[bow]", (("stick", 61),))
reason = None
for t in range(0, 200, 3):
    lines = [f"[t] debug escape/ascend rotate x{t}", "[t] debug hunt spider prey=none"] * 2
    reason = d.observe(t, sig, lines)
    if reason: break
assert reason and t <= 60, (reason, t)
print(f"canopy loop aborted at {t}s: {reason}")

# Branch mining: position/inventory advance -> never aborts over 600s
d = StallDetector()
for t in range(0, 600, 3):
    sig = ((-100 - t // 30, -49, 0), "Obtain[diamond]", (("diamond", t // 90),))
    assert d.observe(t, sig, ["debug prospecting diamond_ore advances=12"]) is None
print("branch mining 600s: no abort")

# Smelting/waiting with inventory change, then brief stillness < thresholds
d = StallDetector()
for t in range(0, 300, 3):
    sig = ((0, 64, 0), "Obtain[iron_ingot]", (("iron_ingot", t // 20),))
    assert d.observe(t, sig, []) is None
print("smelting progress: no abort")

# Pure stillness aborts at stall bound, not cap
d = StallDetector(); sig = ((1, 64, 1), "Obtain[bow]", ())
reason = None
for t in range(0, 400, 3):
    reason = d.observe(t, sig, [])
    if reason: break
assert reason and t <= 125, (reason, t)
print(f"stillness aborted at {t}s: {reason}")
print("stall detector OK")
