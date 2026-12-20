"""Arena scenarios for standing FE generator blueprints, registered into scenarios.py.

Nothing stands and no creative power is supplied: the companion is handed the machine, its
generator and charcoal, builds the plant (which stays standing, unlike the adapter setups
that pack up), refuels it, then runs the machine on the generated power. Passing needs the
"Built the ..." and "Refuelled." lines, the product, the machine's station in the log, and
the machine and generator still standing at the anchor afterwards -- not back in inventory.
One thermal case gathers instead: trees in the arena, no charcoal carried, so the build's
charcoal is made from gathered logs through the planner.
"""
import re


def _plant(name, gear, order, want, station, machine, generator, cmds=(), generator_at=(3, 0, 0)):
    def passed(y, inv, log):
        if f"Built the {name}." not in log or "Refuelled." not in log or inv.get(want, 0) < 1:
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


def register_power_scenarios(mod_scenarios, probe):
    global _probe
    _probe = probe

    def thermal_gathered(ox):
        # No charcoal carried: two trees and cobblestone for a furnace, so the plant's
        # charcoal is smelted from gathered logs in one batch of 8. One coal seeds the furnace (the planner's
        # furnace-fuel model is coal/charcoal, so the first charcoal cannot bootstrap from
        # planks); the extra refuel charcoal is ordered too.
        cmds = []
        for tx in (ox + 11, ox + 15):
            cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:oak_leaves[distance=1]",
                     f"fill {tx} -60 5 {tx} -53 5 minecraft:oak_log"]
        return cmds

    mod_scenarios["pack"] += [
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
        ("build and use a pitiful generator plant", 240, _plant(
            "pitiful generator",
            ["industrialforegoing:dissolution_chamber 1", "powah:energy_cable_starter 1", "industrialforegoing:pitiful_generator 1",
             "minecraft:charcoal 8", "minecraft:white_dye 1", "minecraft:glass_pane 4",
             "industrialforegoing:latex_bucket 1"],
            "build a pitiful generator then refuel then get 1 industrialforegoing:laser_lens0",
            "industrialforegoing:laser_lens0", "industrialforegoing:dissolution_chamber",
            "industrialforegoing:dissolution_chamber", "industrialforegoing:pitiful_generator", generator_at=(4, 0, 0))),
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
