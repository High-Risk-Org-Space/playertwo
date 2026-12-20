"""Arena scenarios for the build goal (shelter / portal frame), registered into scenarios.py.

Kept in their own file so the playthrough lane's edits to scenarios.py/playthrough.py don't
collide with these. Each checks the log line the companion says when done, plus the blocks
actually standing where the layout puts them, relative to the anchor it logged.
"""
import re


def _shelter_checks():
    # any solid block counts for a shelter cell, so "solid" probes not-air rather than a material
    return [(-2, 0, -2, "solid"), (2, 1, -2, "solid"), (0, 2, 0, "solid"), (2, 2, 2, "solid"),
            (0, 0, 2, "air"), (0, 1, 0, "air")]  # doorway and interior stay open


def _passed(name, done, checks, probe):
    def passed(y, inv, log):
        if done not in log:
            return False
        m = re.search(rf"build {name} anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        for dx, dy, dz, want in checks:
            at = f"{ax + dx} {ay + dy} {az + dz}"
            if want == "solid":
                question = f"execute unless block {at} minecraft:air"
            elif want == "air":
                question = f"execute if block {at} minecraft:air"
            else:
                question = f"execute if block {at} {want}"
            if not probe(question, f"BUILD CELL {at} {want}")(y, inv, log):
                return False
        return True
    return passed


def register_build_scenarios(scenarios, probe):
    def shelter_carried(ox):
        # Materials in hand: pure placement. (No exact leftover count: once built, idle
        # free-tool crafting spends spare planks before the next status poll can see them.)
        gear = ["companion give minecraft:oak_planks 64"]
        return [], (ox + 5, -60, 5), gear, "build a shelter", \
            _passed("shelter", "Built the shelter.", _shelter_checks(), probe)

    def shelter_gathered(ox):
        # Nothing carried: two trees are the shelter. 55 planks = 14 logs; the trees hold 16.
        cmds = []
        for tx in (ox + 11, ox + 15):
            cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:oak_leaves[distance=1]",
                     f"fill {tx} -60 5 {tx} -53 5 minecraft:oak_log"]
        return cmds, (ox + 5, -60, 5), [], "build a shelter", \
            _passed("shelter", "Built the shelter.", _shelter_checks(), probe)

    def portal_carried(ox):
        gear = ["companion give minecraft:obsidian 10"]
        checks = [(-1, 0, 0, "minecraft:obsidian"), (2, 2, 0, "minecraft:obsidian"),
                  (0, 3, 0, "minecraft:obsidian"), (1, -1, 0, "minecraft:obsidian"),
                  (0, 1, 0, "air"), (1, 2, 0, "air")]
        return [], (ox + 5, -60, 5), gear, "build a nether portal", \
            lambda y, inv, log: not inv.get("minecraft:obsidian") and \
                _passed("portal frame", "Built the portal frame.", checks, probe)(y, inv, log)

    def portal_gathered(ox):
        # Obsidian standing in the arena and a diamond pickaxe: mine the frame's material first.
        cmds = [f"fill {ox + 10} -60 3 {ox + 11} -56 3 minecraft:obsidian"]
        gear = ["companion give minecraft:diamond_pickaxe 1"]
        checks = [(-1, 0, 0, "minecraft:obsidian"), (2, 2, 0, "minecraft:obsidian"),
                  (0, 3, 0, "minecraft:obsidian"), (1, -1, 0, "minecraft:obsidian"),
                  (0, 1, 0, "air")]
        return cmds, (ox + 5, -60, 5), gear, "build a nether portal", \
            _passed("portal frame", "Built the portal frame.", checks, probe)

    def shelter_bed(ox):
        # Planks, chest and a bed carried: the bed is placed in the corner and used,
        # setting the respawn point (proof is the log line plus the bed block standing).
        gear = ["companion give minecraft:oak_planks 64", "companion give minecraft:chest 1",
                "companion give minecraft:white_bed 1"]
        checks = _shelter_checks() + [(1, 0, -1, "minecraft:white_bed"), (1, 0, 0, "minecraft:white_bed"),
                                      (-1, 0, -1, "minecraft:chest")]
        return [], (ox + 5, -60, 5), gear, "build a shelter", \
            lambda y, inv, log: "respawn point set" in log and \
                _passed("shelter", "Built the shelter.", checks, probe)(y, inv, log)

    scenarios += [
        ("build a shelter from carried planks", 120, shelter_carried),
        ("build a shelter with a bed and set respawn", 120, shelter_bed),
        ("build a shelter gathering its own timber", 300, shelter_gathered),
        ("build a nether portal frame from carried obsidian", 120, portal_carried),
        ("build a nether portal frame mining its obsidian", 360, portal_gathered),
    ]
