"""Arena scenarios for building modded multiblocks (Tinkers' smeltery, IE coke oven, crude and
improved blast furnaces and the alloy kiln), registered into the pack set in scenarios.py.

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
        lambda y, inv, log: "Built the smeltery." in log and "build smeltery: formed pattern verified" in log and inv.get("minecraft:iron_ingot", 0) >= 1


def _foundry(ox):
    gear = _gear(
        "tconstruct:scorched_bricks 13", "tconstruct:foundry_controller 1",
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
        lambda y, inv, log: "build coke oven anchored at" in log and "build coke oven: formed pattern verified" in log \
            and inv.get("immersiveengineering:coal_coke", 0) >= 1 \
            and not inv.get("immersiveengineering:cokebrick")


def _blast_furnace(ox):
    gear = _gear("immersiveengineering:blastbrick 27", "immersiveengineering:hammer 1",
                 "minecraft:iron_ingot 1", "immersiveengineering:coal_coke 1")
    return [], (ox + 5, -60, 5), gear, \
        "build a blast furnace then get 1 immersiveengineering:ingot_steel", \
        lambda y, inv, log: "Built the blast furnace." in log \
            and inv.get("immersiveengineering:ingot_steel", 0) >= 1


def _alloy_kiln(ox):
    # 2x2x2 kiln bricks hammered into form, then copper + nickel over charcoal fuel.
    gear = _gear("immersiveengineering:alloybrick 8", "immersiveengineering:hammer 1",
                 "minecraft:copper_ingot 1", "immersiveengineering:ingot_nickel 1",
                 "minecraft:charcoal 4")
    return [], (ox + 5, -60, 5), gear, \
        "build an alloy kiln then get 2 immersiveengineering:ingot_constantan", \
        lambda y, inv, log: "Built the alloy kiln." in log \
            and inv.get("immersiveengineering:ingot_constantan", 0) >= 2


def _improved_blast_furnace(ox):
    # Reinforced cube plus the hopper on top centre, hammered into form; the steel order then
    # has to recognise the improved furnace as the blast-furnace station it aliases.
    gear = _gear("immersiveengineering:blastbrick_reinforced 27", "minecraft:hopper 1",
                 "immersiveengineering:hammer 1", "minecraft:iron_ingot 1",
                 "immersiveengineering:coal_coke 1",
                 "immersiveengineering:blastfurnace_preheater 2", "thermal:dynamo_stirling 2",
                 "minecraft:charcoal 8")
    return [], (ox + 5, -60, 5), gear, \
        "build an improved blast furnace then get 1 immersiveengineering:ingot_steel", \
        lambda y, inv, log: "Built the improved blast furnace." in log \
            and inv.get("immersiveengineering:ingot_steel", 0) >= 1 \
            and log.count("fuelled thermal:dynamo_stirling") >= 2 \
            and "preheater at" in log


def _creosote(ox):
    # Two coal through a built coke oven leave 1,000 mB of creosote in its tank (500 a run);
    # the bucket order runs both and fills the carried bucket from the tank, and the coal
    # coke the runs also made comes out with it.
    gear = _gear("immersiveengineering:cokebrick 27", "immersiveengineering:hammer 1",
                 "minecraft:coal 2", "minecraft:bucket 1")
    return [], (ox + 5, -60, 5), gear, \
        "build a coke oven then get 1 immersiveengineering:creosote_bucket", \
        lambda y, inv, log: "Built the coke oven." in log \
            and inv.get("immersiveengineering:creosote_bucket", 0) >= 1 \
            and inv.get("immersiveengineering:coal_coke", 0) >= 2


def _first_smeltery_controller(ox):
    # No controller and nothing standing: the plan must build the seared melter on its
    # heater, melt 4 copper ingots (360 mB) and cast the controller over seared bricks,
    # then raise the smeltery with it and melt iron. The from-nothing first controller.
    gear = _gear(
        "tconstruct:seared_heater 1", "tconstruct:seared_melter 1",
        "tconstruct:seared_table 1", "tconstruct:seared_basin 1",
        "tconstruct:seared_faucet 2", "tconstruct:seared_bricks 2",
        "minecraft:charcoal 4", "minecraft:copper_ingot 4",
        "tconstruct:seared_fuel_tank 1", "tconstruct:seared_drain 2",
        "tconstruct:ingot_cast 1", "minecraft:raw_iron 1", "minecraft:lava_bucket 1")
    # Two faucets/tables/basins are shared: the melter's pair is reused by the smeltery
    # only if gathered again, so give the smeltery its own table, basin and faucets too.
    gear += _gear("tconstruct:seared_table 1", "tconstruct:seared_basin 1",
                  "tconstruct:seared_faucet 2")
    return [], (ox + 5, -60, 5), gear, \
        "get 1 tconstruct:smeltery_controller then build a smeltery then get 1 iron ingot", \
        lambda y, inv, log: "build seared melter anchored at" in log \
            and "Built the smeltery." in log and inv.get("minecraft:iron_ingot", 0) >= 1


def _first_foundry_controller(ox):
    # No foundry controller and nothing standing: the plan must build the scorched
    # alloyer on a lava tank, alloy water and lava from its side tanks into 1000 mB
    # molten obsidian and cast the controller over scorched bricks, then raise the
    # foundry with it and melt iron.
    gear = _gear(
        "tconstruct:scorched_alloyer 1", "tconstruct:scorched_fuel_tank 3",
        "tconstruct:scorched_basin 1", "tconstruct:scorched_table 1",
        "tconstruct:scorched_faucet 2", "tconstruct:scorched_bricks 14",
        "minecraft:lava_bucket 3", "minecraft:water_bucket 1",
        "tconstruct:scorched_drain 2", "tconstruct:ingot_cast 1",
        "minecraft:raw_iron 1")
    gear += _gear("tconstruct:scorched_table 1", "tconstruct:scorched_basin 1",
                  "tconstruct:scorched_faucet 2", "tconstruct:scorched_fuel_tank 1")
    return [], (ox + 5, -60, 5), gear, \
        "get 1 tconstruct:foundry_controller then build a foundry then get 1 iron ingot", \
        lambda y, inv, log: "build scorched alloyer anchored at" in log \
            and "Built the foundry." in log and inv.get("minecraft:iron_ingot", 0) >= 1


def _creosote_auto(ox):
    # Ordered for coal coke, not creosote: two runs leave 1,000 mB in the tank and the
    # carried empty bucket is filled as the craft completes, no bucket order needed.
    gear = _gear("immersiveengineering:cokebrick 27", "immersiveengineering:hammer 1",
                 "minecraft:coal 2", "minecraft:bucket 1")
    return [], (ox + 5, -60, 5), gear, \
        "build a coke oven then get 2 immersiveengineering:coal_coke", \
        lambda y, inv, log: "Built the coke oven." in log \
            and inv.get("immersiveengineering:coal_coke", 0) >= 2 \
            and inv.get("immersiveengineering:creosote_bucket", 0) >= 1 \
            and "creosote auto-bucketed" in log


def register_multiblock_scenarios(mod_scenarios):
    mod_scenarios["pack"] += [
        ("cast the first smeltery controller in a melter, build the smeltery, melt iron", 420, _first_smeltery_controller),
        ("cast the first foundry controller in an alloyer, build the foundry, melt iron", 420, _first_foundry_controller),
        ("build a smeltery from its parts and melt iron in it", 180, _smeltery),
        ("build a foundry from its parts and melt iron in it", 180, _foundry),
        ("build a coke oven because the coal coke plan needs one", 240, _coke_oven_planned),
        ("build a blast furnace from blast bricks and make steel in it", 240, _blast_furnace),
        ("build an alloy kiln from kiln bricks and alloy constantan in it", 240, _alloy_kiln),
        ("build an improved blast furnace and make steel in it", 300, _improved_blast_furnace),
        ("bucket creosote out of a built coke oven", 420, _creosote),
        ("creosote auto-bucketed after a coal coke order", 420, _creosote_auto),
    ]
