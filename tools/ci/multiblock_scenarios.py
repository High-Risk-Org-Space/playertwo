"""Arena scenarios for building modded multiblocks (Tinkers' smeltery, IE coke oven and crude
blast furnace), registered into the pack set in scenarios.py.

Each gives the companion the structure's materials (and, for IE, the engineer's hammer) and
nothing standing: it must raise the structure itself, then use it. The coke oven one gives no
build order at all — the planner has to put the build in the coal-coke plan. Failure dumps
come from scenarios.py, as for every scenario.
"""


def _gear(*items):
    return [f"companion give {item}" for item in items]


def _smeltery(ox):
    gear = _gear(
        "tconstruct:seared_bricks 1", "tconstruct:smeltery_controller 1",
        "tconstruct:seared_fuel_tank 1", "tconstruct:seared_drain 2",
        "tconstruct:seared_faucet 2", "tconstruct:seared_table 1",
        "tconstruct:seared_basin 1", "tconstruct:ingot_cast 1",
        "minecraft:raw_iron 1", "minecraft:lava_bucket 1")
    return [], (ox + 5, -60, 5), gear, "build a smeltery then get 1 iron ingot", \
        lambda y, inv, log: "Built the smeltery." in log and inv.get("minecraft:iron_ingot", 0) >= 1


def _foundry(ox):
    gear = _gear(
        "tconstruct:scorched_bricks 14", "tconstruct:foundry_controller 1",
        "tconstruct:scorched_fuel_tank 1", "tconstruct:scorched_drain 2",
        "tconstruct:scorched_faucet 2", "tconstruct:scorched_table 1",
        "tconstruct:scorched_basin 1", "tconstruct:ingot_cast 1",
        "minecraft:raw_iron 1", "minecraft:lava_bucket 1")
    return [], (ox + 5, -60, 5), gear, "build a foundry then get 1 iron ingot", \
        lambda y, inv, log: "Built the foundry." in log and inv.get("minecraft:iron_ingot", 0) >= 1


def _coke_oven_planned(ox):
    # No build order: getting coal coke with no oven standing must plan building one from
    # the carried coke bricks and hammer, form it, then run coal through it (90 s a run).
    gear = _gear("immersiveengineering:cokebrick 27", "immersiveengineering:hammer 1",
                 "minecraft:coal 1")
    return [], (ox + 5, -60, 5), gear, "get 1 immersiveengineering:coal_coke", \
        lambda y, inv, log: "build coke oven anchored at" in log \
            and inv.get("immersiveengineering:coal_coke", 0) >= 1 \
            and not inv.get("immersiveengineering:cokebrick")


def _blast_furnace(ox):
    gear = _gear("immersiveengineering:blastbrick 27", "immersiveengineering:hammer 1",
                 "minecraft:iron_ingot 1", "immersiveengineering:coal_coke 1")
    return [], (ox + 5, -60, 5), gear, \
        "build a blast furnace then get 1 immersiveengineering:ingot_steel", \
        lambda y, inv, log: "Built the blast furnace." in log \
            and inv.get("immersiveengineering:ingot_steel", 0) >= 1


def register_multiblock_scenarios(mod_scenarios):
    mod_scenarios["pack"] += [
        ("build a smeltery from its parts and melt iron in it", 180, _smeltery),
        ("build a foundry from its parts and melt iron in it", 180, _foundry),
        ("build a coke oven because the coal coke plan needs one", 240, _coke_oven_planned),
        ("build a blast furnace from blast bricks and make steel in it", 240, _blast_furnace),
    ]
