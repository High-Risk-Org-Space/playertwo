"""Arena scenarios for power supply the companion makes itself, registered into scenarios.py.

Charcoal from gathered logs is vanilla (base set, and pack); the rest are pack-only,
except the TechReborn generator plant (techreborn set). Nothing here is harness-supplied
power: the blood altar starts empty and is filled by sacrifice, the blast furnace burns
charcoal instead of coal coke, and the smeltery's lava is bucketed out of a pool. The
standing FE generator plants hand the companion the machine, its generator and charcoal;
it builds the plant (which stays standing, unlike the adapter setups that pack up),
refuels it, then runs the machine on the generated power. Passing a plant needs the
"Built the ..." and "Refuelled." lines, the product, the machine's station in the log,
and the machine and generator still standing at the anchor afterwards -- not back in
inventory. One thermal case gathers instead: trees in the arena, no charcoal carried, so
the build's charcoal is made from gathered logs through the planner. Failure dumps come
from scenarios.py, as everywhere.
"""

import re


def _plant(name, gear, order, want, station, machine, generator, cmds=(), generator_at=(3, 0, 0)):
    def passed(y, inv, log):
        if f"Built the {name}." not in log or "Refuelled." not in log or (want and inv.get(want, 0) < 1):
            return False
        if station and f"station={station}" not in log:
            return False
        if inv.get(machine, 0) or inv.get(generator, 0):
            return False  # packed back up: a standing plant stays standing
        m = re.search(rf"build {re.escape(name)} anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        return all(_probe(f"execute if block {ax + dx} {ay + dy} {az + dz} {block}", f"PLANT {ax + dx} {ay + dy} {az + dz} {block}")(y, inv, log)
                   for (dx, dy, dz), block in (((2, 0, 0), machine), (generator_at, generator)))
    def build(ox):
        return list(cmds(ox) if callable(cmds) else cmds), (ox + 2, -60, 5), \
            [f"companion give {g}" for g in gear], order, passed
    return build


_probe = None  # scenarios.py's probe, handed in at registration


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


def _blood_bound_orb_alchemy(ox):
    # The bound-orb sub-case, end to end with no harness LP anywhere: the orb arrives
    # already bound (the owner's one right-click, which Blood Magic refuses a fake
    # player; here the binding NBT an owner's click would have written). The companion
    # builds a tier 1 altar, sacrifices 1,500 LP into it with the orb seated so the
    # altar drains into that soul network, then spends 500 LP a time at an alchemy
    # table it places itself, twice over (so at least 1,000 LP must have landed; the
    # altar's buffer keeps some of a charge back), and the orb comes back still bound.
    bound = ('{Item:{id:"bloodmagic:weakbloodorb",Count:1b,'
             'tag:{binding:{id:[I;0,0,0,1],name:"Arena"}}},PickupDelay:0}')
    cmds = [f"summon minecraft:item {ox + 5}.5 -59.5 5.5 {bound}"]
    gear = _gear("bloodmagic:altar 1", "bloodmagic:sacrificialdagger 1",
                 "minecraft:bread 8", "bloodmagic:alchemytable 1",
                 "minecraft:redstone 2", "minecraft:white_dye 2",
                 "minecraft:gunpowder 2", "minecraft:coal 2")
    return cmds, (ox + 5, -60, 5), gear, \
        ("build a tier 1 blood altar then charge the blood orb 1500 lp "
         "then get 2 bloodmagic:arcaneashes"), \
        lambda y, inv, log: inv.get("bloodmagic:arcaneashes", 0) >= 2 \
            and inv.get("bloodmagic:weakbloodorb", 0) >= 1 \
            and inv.get("bloodmagic:alchemytable", 0) >= 1 \
            and "charge orb bloodmagic:weakbloodorb into altar" in log \
            and "alchemy table orb bloodmagic:weakbloodorb bound, tier 1" in log \
            and "released bloodmagic:weakbloodorb bound" in log


def _blood_unbound_orb_refused(ox):
    # The other half: an unbound orb cannot be bound by the companion (Blood Magic
    # refuses fake players), so charging refuses fast and says whose click it needs,
    # instead of sacrificing into an altar that drains nowhere.
    gear = _gear("bloodmagic:altar 1", "bloodmagic:sacrificialdagger 1",
                 "bloodmagic:weakbloodorb 1", "minecraft:bread 8")
    return [], (ox + 5, -60, 5), gear, \
        "build a tier 1 blood altar then charge the blood orb 1000 lp", \
        lambda y, inv, log: "the blood orb isn't bound" in log \
            and inv.get("bloodmagic:weakbloodorb", 0) >= 1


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
    global _probe
    _probe = probe


    def thermal_gathered(ox):
        # No charcoal carried: two trees and cobblestone for a furnace, so the plant's
        # charcoal is smelted from gathered logs in one batch of 8. One coal is carried as
        # the furnace seed (the no-seed plank bootstrap is the charcoal-stockpile arena's
        # proof); the extra refuel charcoal is ordered too.
        cmds = []
        for tx in (ox + 11, ox + 15):
            cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:oak_leaves[distance=1]",
                     f"fill {tx} -60 5 {tx} -53 5 minecraft:oak_log"]
        return cmds

    charcoal = ("make a charcoal stockpile from gathered logs", 360, _charcoal_stockpile)
    scenarios.append(charcoal)
    mod_scenarios["pack"] += [
        charcoal,
        ("fill a blood altar by self-sacrifice and infuse a slate", 300, _blood_self_sacrifice),
        ("fill a blood altar by mob sacrifice and infuse a slate", 300, _blood_mob_sacrifice),
        ("charge a bound blood orb by sacrifice and spend it at an alchemy table", 300, _blood_bound_orb_alchemy),
        ("refuse to charge an unbound blood orb", 300, _blood_unbound_orb_refused),
        ("make charcoal in a built coke oven", 300, _coke_oven_charcoal),
        ("make steel in a blast furnace burning charcoal", 300, _blast_furnace_charcoal),
        ("bucket lava from a pool into the smeltery", 180, _smeltery_lava_pool(probe)),
        ("build and use a thermal generator plant", 240, _plant(
            "thermal generator",
            ["thermal:machine_pulverizer 1", "thermal:dynamo_stirling 1", "minecraft:charcoal 8",
             "minecraft:iron_ingot 1"],
            "build a thermal generator then refuel then get 1 thermal:iron_dust",
            "thermal:iron_dust", "thermal:machine_pulverizer",
            "thermal:machine_pulverizer", "thermal:dynamo_stirling")),
        ("build and use an ender io generator plant", 240, _plant(
            "ender io generator",
            ["enderio:sag_mill 1", "enderio:stirling_generator 1", "enderio:basic_capacitor 2",
             "minecraft:charcoal 8", "minecraft:quartz 1"],
            "build an ender io generator then refuel then get 1 enderio:powdered_quartz",
            "enderio:powdered_quartz", "enderio:sag_mill",
            "enderio:sag_mill", "enderio:stirling_generator")),
        ("build and use a powah generator plant", 300, _plant(
            "powah generator",
            ["powah:energizing_orb 1", "powah:energy_cable_starter 1", "powah:furnator_starter 1",
             "powah:energizing_rod_starter 1", "minecraft:charcoal 8",
             "minecraft:iron_ingot 1", "minecraft:gold_ingot 1"],
            "build a powah generator then refuel then get 1 powah:steel_energized",
            "powah:steel_energized", "powah:energizing_orb",
            "powah:energizing_orb", "powah:furnator_starter", generator_at=(5, 0, 0))),
        # Three pitiful generators around the chamber (90 FE/t against its draw): one was
        # arena-disproven (60 FE stored in 60 s beside, on top, facing, and cabled) because
        # 30 FE/t can never keep the work buffer ahead. Product claimed now.
        ("build and use a pitiful generator plant", 360, _plant(
            "pitiful generator",
            ["industrialforegoing:dissolution_chamber 1", "industrialforegoing:pitiful_generator 3",
             "minecraft:charcoal 24", "minecraft:white_dye 1", "minecraft:glass_pane 4",
             "industrialforegoing:latex_bucket 1"],
            "build a pitiful generator then refuel then get 1 industrialforegoing:laser_lens0",
            "industrialforegoing:laser_lens0", "industrialforegoing:dissolution_chamber",
            "industrialforegoing:dissolution_chamber", "industrialforegoing:pitiful_generator")),
        ("build a thermal generator plant gathering its charcoal", 480, _plant(
            "thermal generator",
            ["thermal:machine_pulverizer 1", "thermal:dynamo_stirling 1",
             "minecraft:cobblestone 8", "minecraft:coal 1", "minecraft:iron_ingot 1"],
            "get 8 charcoal then build a thermal generator then refuel then get 1 thermal:iron_dust",
            "thermal:iron_dust", "thermal:machine_pulverizer",
            "thermal:machine_pulverizer", "thermal:dynamo_stirling", thermal_gathered)),
    ]
    mod_scenarios["techreborn"] += [
        ("build and use a techreborn generator plant", 240, _plant(
            "techreborn generator",
            ["techreborn:grinder 1", "techreborn:solid_fuel_generator 1", "minecraft:charcoal 8",
             "techreborn:bronze_ingot 1"],
            "build a techreborn generator then refuel then get 1 techreborn:bronze_dust",
            "techreborn:bronze_dust", "techreborn:grinder",
            "techreborn:grinder", "techreborn:solid_fuel_generator")),
    ]
