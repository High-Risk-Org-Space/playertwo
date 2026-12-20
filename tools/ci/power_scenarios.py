"""Arena scenarios for power supply the companion makes itself, registered into scenarios.py.

Charcoal from gathered logs is vanilla (base set, and pack); the rest are pack-only.
Nothing here is harness-supplied power: the blood altar starts empty and is filled by
sacrifice, the blast furnace burns charcoal instead of coal coke, and the smeltery's
lava is bucketed out of a pool. Failure dumps come from scenarios.py, as everywhere.
"""


def _gear(*items):
    return [f"companion give {item}" for item in items]


def _charcoal_stockpile(ox):
    # Three trees and cobblestone for a furnace, nothing else: no coal, no charcoal to start
    # the fire with. Eight charcoal must come from gathered logs, burning planks from the
    # same trees — the bootstrap every later fuel stockpile depends on.
    cmds = []
    for tx in (ox + 11, ox + 15, ox + 19):
        cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:oak_leaves[persistent=true]",
                 f"fill {tx} -60 5 {tx} -53 5 minecraft:oak_log"]
    return cmds, (ox + 5, -60, 5), _gear("minecraft:cobblestone 8"), "get 8 charcoal", \
        lambda y, inv, log: inv.get("minecraft:charcoal", 0) >= 8


def _blood_self_sacrifice(ox):
    # Build a tier 1 altar, fill it with the companion's own health (ten hearts: a blank
    # slate costs 1,000 LP and the altar keeps some back, bread to recover on), then infuse it. The altar
    # starts empty; no LP is supplied by the harness.
    gear = _gear("bloodmagic:altar 1", "bloodmagic:sacrificialdagger 1",
                 "minecraft:stone 1", "minecraft:bread 8")
    return [], (ox + 5, -60, 5), gear, \
        "build a tier 1 blood altar then sacrifice 2000 lp then get 1 bloodmagic:blankslate", \
        lambda y, inv, log: inv.get("bloodmagic:blankslate", 0) >= 1 and "sacrifice self" in log


def _blood_mob_sacrifice(ox):
    # Four cows penned east of a standing altar, no sacrificial dagger carried: the LP for a
    # blank slate has to come from the mobs, taken with a dagger of sacrifice.
    cmds = [f"setblock {ox + 7} -60 5 bloodmagic:altar"]
    for dx, dz in ((7, 4), (7, 6), (8, 4), (8, 6), (9, 4), (9, 5), (9, 6)):
        cmds.append(f"setblock {ox + dx} -60 {dz} minecraft:oak_fence")
    cmds += [f"summon minecraft:cow {ox + 8}.5 -60 5.5"] * 4
    gear = _gear("bloodmagic:daggerofsacrifice 1", "minecraft:stone 1")
    return cmds, (ox + 5, -60, 5), gear, \
        "sacrifice 2000 lp then get 1 bloodmagic:blankslate", \
        lambda y, inv, log: inv.get("bloodmagic:blankslate", 0) >= 1 and "sacrifice mob" in log


def _coke_oven_charcoal(ox):
    # A coke oven built from carried bricks, one log through it: charcoal with creosote,
    # the IE way, instead of a furnace.
    gear = _gear("immersiveengineering:cokebrick 27", "immersiveengineering:hammer 1",
                 "minecraft:oak_log 1")
    return [], (ox + 5, -60, 5), gear, "build a coke oven then get 1 charcoal", \
        lambda y, inv, log: "Built the coke oven." in log and inv.get("minecraft:charcoal", 0) >= 1


def _blast_furnace_charcoal(ox):
    # Steel on charcoal alone: four charcoal at 15 s each cover the 60-second run, where
    # the adapter used to demand a coal coke.
    gear = _gear("immersiveengineering:blastbrick 27", "immersiveengineering:hammer 1",
                 "minecraft:iron_ingot 1", "minecraft:charcoal 4")
    return [], (ox + 5, -60, 5), gear, \
        "build a blast furnace then get 1 immersiveengineering:ingot_steel", \
        lambda y, inv, log: "Built the blast furnace." in log \
            and inv.get("immersiveengineering:ingot_steel", 0) >= 1 \
            and inv.get("minecraft:charcoal", 0) < 4


def _smeltery_lava_pool(probe):
    def build(ox):
        # The 1x1 smeltery with an empty fuel tank, a contained lava source east of it and
        # one empty bucket: refuelling buckets the lava out of the pool into the tank.
        x, z = ox + 4, 5
        cmds = [f"setblock {x} -60 {z} tconstruct:seared_bricks",
                f"setblock {x + 1} -59 {z} tconstruct:seared_drain[facing=east]",
                f"setblock {x - 1} -59 {z} tconstruct:seared_fuel_tank",
                f"setblock {x} -59 {z + 1} tconstruct:seared_drain[facing=south]",
                f"setblock {x + 2} -60 {z} tconstruct:seared_table",
                f"setblock {x + 2} -59 {z} tconstruct:seared_faucet[facing=east]",
                f"setblock {x} -60 {z + 2} tconstruct:seared_basin",
                f"setblock {x} -59 {z + 2} tconstruct:seared_faucet[facing=south]",
                f"setblock {x} -59 {z - 1} tconstruct:smeltery_controller[facing=north]"]
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                if dx or dz:
                    cmds.append(f"setblock {ox + 10 + dx} -60 {5 + dz} minecraft:stone")
        cmds.append(f"setblock {ox + 10} -60 5 minecraft:lava")
        full = probe(f'execute if data block {x - 1} -59 {z} tank{{FluidName:"minecraft:lava"}}',
                     f"POOL FUELLED {ox}")
        return cmds, (x + 3, -60, z + 3), _gear("minecraft:bucket 1"), "refuel", full
    return build


def register_power_scenarios(scenarios, mod_scenarios, probe):
    charcoal = ("make a charcoal stockpile from gathered logs", 360, _charcoal_stockpile)
    scenarios.append(charcoal)
    mod_scenarios["pack"] += [
        charcoal,
        ("fill a blood altar by self-sacrifice and infuse a slate", 300, _blood_self_sacrifice),
        ("fill a blood altar by mob sacrifice and infuse a slate", 300, _blood_mob_sacrifice),
        ("make charcoal in a built coke oven", 300, _coke_oven_charcoal),
        ("make steel in a blast furnace burning charcoal", 300, _blast_furnace_charcoal),
        ("bucket lava from a pool into the smeltery", 180, _smeltery_lava_pool(probe)),
    ]
