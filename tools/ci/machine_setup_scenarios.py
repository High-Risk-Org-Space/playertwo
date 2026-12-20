"""Arena scenarios for machine/structure setups, registered into scenarios.py.

Nothing stands in these arenas: the companion is handed the materials (machine, generator,
casing, fuel, inputs), builds the working arrangement itself, uses it, and packs it back up --
so passing means the output is in its inventory and the machine is back there too.
"""


def _built(gear, want, station):
    return lambda ox: ([], (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get 1 {want}",
                       lambda y, inv, log: inv.get(want, 0) >= 1 and inv.get(station, 0) >= 1)


def register_machine_setup_scenarios(mod_scenarios):
    mod_scenarios["pack"] += [
        ("build setup: pulverizer and dynamo from materials, pulverize iron", 180,
         _built(["thermal:machine_pulverizer 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:iron_ingot 1"], "thermal:iron_dust", "thermal:machine_pulverizer")),
        ("build setup: sag mill, generator and capacitor from materials, mill quartz", 180,
         _built(["enderio:sag_mill 1", "enderio:stirling_generator 1", "enderio:basic_capacitor 2",
                 "minecraft:coal 4", "minecraft:quartz 1"], "enderio:powdered_quartz", "enderio:sag_mill")),
        ("build setup: alloy smelter, generator and capacitor from materials, alloy redstone", 240,
         _built(["enderio:alloy_smelter 1", "enderio:stirling_generator 1", "enderio:basic_capacitor 2",
                 "minecraft:coal 4", "minecraft:redstone 1", "enderio:silicon 1"],
                "enderio:redstone_alloy_ingot", "enderio:alloy_smelter")),
        ("build setup: energizing orb, rod, cable and furnator from materials, energize steel", 300,
         _built(["powah:energizing_orb 1", "powah:energizing_rod_starter 1", "powah:energy_cable_starter 1", "powah:furnator_starter 1",
                 "minecraft:coal 4", "minecraft:iron_ingot 1", "minecraft:gold_ingot 1"],
                "powah:steel_energized", "powah:energizing_orb")),
        ("build setup: cooking pot over a campfire from materials, cook vegetable soup", 180,
         _built(["farmersdelight:cooking_pot 1", "minecraft:campfire 1", "minecraft:bowl 1",
                 "minecraft:carrot 1", "minecraft:potato 1", "minecraft:beetroot 1",
                 "farmersdelight:cabbage_leaf 1"], "farmersdelight:vegetable_soup", "farmersdelight:cooking_pot")),
    ]
    mod_scenarios["techreborn"] += [
        ("build setup: wire mill and generator from materials, mill copper cable", 180,
         _built(["techreborn:wire_mill 1", "techreborn:solid_fuel_generator 1", "minecraft:coal 4",
                 "minecraft:copper_ingot 1"], "techreborn:copper_cable", "techreborn:wire_mill")),
        ("build setup: vacuum freezer casing from materials, freeze blue ice", 240,
         _built(["techreborn:vacuum_freezer 1", "techreborn:advanced_machine_casing 18", "techreborn:industrial_machine_casing 8",
                 "techreborn:solid_fuel_generator 1", "minecraft:coal 8", "minecraft:packed_ice 4"],
                "minecraft:blue_ice", "techreborn:vacuum_freezer")),
        ("build setup: industrial blast furnace casing from materials, fire a pottery sherd", 360,
         _built(["techreborn:industrial_blast_furnace 1", "techreborn:basic_machine_casing 34",
                 "techreborn:solid_fuel_generator 1", "minecraft:coal 8",
                 "minecraft:clay_ball 4", "minecraft:fishing_rod 1", "minecraft:lava_bucket 2", "techreborn:copper_cable 1"],
                "minecraft:angler_pottery_sherd", "techreborn:industrial_blast_furnace")),
    ]
