"""Arena scenarios for machine/structure setups, registered into scenarios.py.

Nothing stands in these arenas: the companion is handed the materials (machine, generator,
casing, fuel, inputs), builds the working arrangement itself, uses it, and packs it back up --
so passing means the output is in its inventory and the machine is back there too.
"""


def _built(gear, want, station, count=1, extra=None):
    def passed(y, inv, log):
        if inv.get(want, 0) < count or inv.get(station, 0) < 1:
            return False
        return all(inv.get(k, 0) >= v for k, v in (extra or {}).items())
    return lambda ox: ([], (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get {count} {want}",
                       passed)


def register_machine_setup_scenarios(mod_scenarios):
    mod_scenarios["pack"] += [
        ("build setup: pulverizer and dynamo from materials, pulverize iron", 180,
         _built(["thermal:machine_pulverizer 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:iron_ingot 1"], "thermal:iron_dust", "thermal:machine_pulverizer")),
        # Six planks from one log: hand-crafting the same log gives four, so only the sawmill proves it.
        ("build setup: thermal sawmill and dynamo from materials, saw a log into six planks", 180,
         _built(["thermal:machine_sawmill 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:oak_log 1"], "minecraft:oak_planks", "thermal:machine_sawmill", count=6)),
        # Bronze alloy: three copper and one tin for four ingots (the {"value":[...]} slots).
        ("build setup: thermal smelter and dynamo from materials, alloy bronze", 240,
         _built(["thermal:machine_smelter 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:copper_ingot 3", "thermal:tin_ingot 1"],
                "thermal:bronze_ingot", "thermal:machine_smelter", count=4)),
        # The redstone furnace's own recipe: four rotten flesh to a leather.
        ("build setup: thermal furnace and dynamo from materials, render rotten flesh to leather", 240,
         _built(["thermal:machine_furnace 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:rotten_flesh 4"], "minecraft:leather", "thermal:machine_furnace")),
        # Three yellow dye from one dandelion: hand-crafting gives one.
        ("build setup: thermal centrifuge and dynamo from materials, centrifuge a dandelion", 180,
         _built(["thermal:machine_centrifuge 1", "thermal:dynamo_stirling 1", "minecraft:coal 4",
                 "minecraft:dandelion 1"], "minecraft:yellow_dye", "thermal:machine_centrifuge", count=3)),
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
        # Blazing crystal is 120,000 FE: a starter furnator (20 FE/t) would take 100 minutes,
        # so the planner must pick the carried basic tier (80 FE/t, about 75 s) by recipe energy.
        ("build setup: energizing orb on basic tier from materials, energize a blazing crystal", 300,
         _built(["powah:energizing_orb 1", "powah:energizing_rod_basic 1", "powah:energy_cable_basic 1", "powah:furnator_basic 1",
                 "minecraft:coal 16", "minecraft:blaze_rod 1"],
                "powah:crystal_blazing", "powah:energizing_orb",
                extra={"powah:furnator_basic": 1, "powah:energizing_rod_basic": 1})),
        # Three pitiful generators (30 FE/t each) around the chamber: one starves against
        # its draw, three reach 90 FE/t, and the setup pre-charges 20 s before inputs go in.
        ("build setup: dissolution chamber and pitiful generators from materials, dissolve a laser lens", 300,
         _built(["industrialforegoing:dissolution_chamber 1", "industrialforegoing:pitiful_generator 3",
                 "minecraft:charcoal 12", "minecraft:white_dye 1", "minecraft:glass_pane 4",
                 "industrialforegoing:latex_bucket 1"],
                "industrialforegoing:laser_lens0", "industrialforegoing:dissolution_chamber",
                extra={"industrialforegoing:pitiful_generator": 3})),
        # One pitiful generator sustains the latex unit's 20 FE/t: a latex bucket and a
        # water bucket in, one dry rubber out (750 mB latex + 500 mB water; arena-proven
        # output, the bucket remainder stays in the tank).
        ("build setup: latex processing unit and pitiful generator from materials, process latex", 300,
         _built(["industrialforegoing:latex_processing_unit 1", "industrialforegoing:pitiful_generator 1",
                 "minecraft:charcoal 4", "industrialforegoing:latex_bucket 1", "minecraft:water_bucket 1"],
                "industrialforegoing:dryrubber", "industrialforegoing:latex_processing_unit")),
        # Logs on every side (the front face is whichever way it was set down) and a pitiful
        # generator on top: the tank fills with latex until a bucket can be drawn from it.
        ("build setup: fluid extractor and logs from materials, extract a latex bucket", 420,
         _built(["industrialforegoing:fluid_extractor 1", "industrialforegoing:pitiful_generator 1",
                 "minecraft:charcoal 4", "minecraft:oak_log 4", "minecraft:bucket 1"],
                "industrialforegoing:latex_bucket", "industrialforegoing:fluid_extractor")),
        # The seed reprocessor burns coal itself: placing it is the whole setup.
        ("build setup: seed reprocessor from materials, reprocess seeds", 180,
         _built(["mysticalagriculture:seed_reprocessor 1", "mysticalagriculture:inferium_seeds 1",
                 "minecraft:coal 4"],
                "mysticalagriculture:inferium_essence", "mysticalagriculture:seed_reprocessor")),
        ("build setup: cooking pot over a campfire from materials, cook vegetable soup", 180,
         _built(["farmersdelight:cooking_pot 1", "minecraft:campfire 1", "minecraft:bowl 1",
                 "minecraft:carrot 1", "minecraft:potato 1", "minecraft:beetroot 1",
                 "farmersdelight:cabbage_leaf 1"], "farmersdelight:vegetable_soup", "farmersdelight:cooking_pot")),
        # Served into a whole pumpkin, not a bowl: no bowl is carried, so only the recipe's
        # declared container can serve it (rice, onion, mushroom, potato, berries, vegetable).
        ("build setup: cooking pot over a campfire from materials, cook a stuffed pumpkin", 240,
         _built(["farmersdelight:cooking_pot 1", "minecraft:campfire 1", "minecraft:pumpkin 1",
                 "farmersdelight:rice 1", "farmersdelight:onion 1", "minecraft:brown_mushroom 1",
                 "minecraft:potato 1", "minecraft:sweet_berries 1", "minecraft:carrot 1"],
                "farmersdelight:stuffed_pumpkin_block", "farmersdelight:cooking_pot")),
    ]
    # Tech Reborn: every machine type with a setup gets a build-from-materials scenario
    # except the distillation tower, whose only recipe turns 32 cells into 32 cells of
    # other fluids -- an Obtain order cannot target it (see docs/adapter-stations.md).
    # A coal in the solid fuel generator is 4000E at 10/t, so timeouts cover the recipe
    # energy at that supply rate, not just the recipe time.
    gen = "techreborn:solid_fuel_generator 1"
    mod_scenarios["techreborn"] += [
        ("build setup: wire mill and generator from materials, mill copper cable", 180,
         _built(["techreborn:wire_mill 1", gen, "minecraft:coal 4",
                 "minecraft:copper_ingot 1"], "techreborn:copper_cable", "techreborn:wire_mill")),
        ("build setup: grinder and generator from materials, grind bronze", 180,
         _built(["techreborn:grinder 1", gen, "minecraft:coal 4",
                 "techreborn:bronze_ingot 1"], "techreborn:bronze_dust", "techreborn:grinder")),
        ("build setup: compressor and generator from materials, press an iron plate", 180,
         _built(["techreborn:compressor 1", gen, "minecraft:coal 4",
                 "minecraft:iron_ingot 1"], "techreborn:iron_plate", "techreborn:compressor")),
        ("build setup: extractor and generator from materials, extract black dye", 180,
         _built(["techreborn:extractor 1", gen, "minecraft:coal 4",
                 "minecraft:ink_sac 1"], "minecraft:black_dye", "techreborn:extractor", count=2)),
        ("build setup: assembly machine and generator from materials, assemble a circuit", 180,
         _built(["techreborn:assembly_machine 1", gen, "minecraft:coal 4",
                 "techreborn:silicon_plate 1", "techreborn:copper_plate 2"],
                "techreborn:electronic_circuit", "techreborn:assembly_machine")),
        ("build setup: centrifuge and generator from materials, centrifuge ashes", 240,
         _built(["techreborn:industrial_centrifuge 1", gen, "minecraft:coal 8",
                 "techreborn:dark_ashes_dust 2"], "techreborn:ashes_dust", "techreborn:industrial_centrifuge")),
        ("build setup: chemical reactor and generator from materials, dye candles black", 180,
         _built(["techreborn:chemical_reactor 1", gen, "minecraft:coal 4",
                 "minecraft:black_dye 1", "minecraft:candle 2"],
                "minecraft:black_candle", "techreborn:chemical_reactor", count=2)),
        ("build setup: rolling machine and generator from materials, roll heating coils", 180,
         _built(["techreborn:rolling_machine 1", gen, "minecraft:coal 4",
                 "techreborn:nickel_ingot 4", "minecraft:copper_ingot 4"],
                "techreborn:cupronickel_heating_coil", "techreborn:rolling_machine", count=3)),
        ("build setup: solid canning machine and generator from materials, can coolant cells", 180,
         _built(["techreborn:solid_canning_machine 1", gen, "minecraft:coal 4",
                 'techreborn:cell 1 "minecraft:water"', "techreborn:tin_ingot 2"],
                "techreborn:water_coolant_cell_10k", "techreborn:solid_canning_machine", count=2)),
        ("build setup: vacuum freezer casing from materials, freeze blue ice", 240,
         _built(["techreborn:vacuum_freezer 1", "techreborn:advanced_machine_casing 18", "techreborn:industrial_machine_casing 8",
                 gen, "minecraft:coal 8", "minecraft:packed_ice 4"],
                "minecraft:blue_ice", "techreborn:vacuum_freezer")),
        ("build setup: industrial grinder casing and water from materials, grind bauxite ore", 300,
         _built(["techreborn:industrial_grinder 1", "techreborn:basic_machine_casing 18", "techreborn:advanced_machine_casing 8",
                 gen, "minecraft:coal 8", "minecraft:water_bucket 2", "techreborn:bauxite_ore 1"],
                "techreborn:bauxite_dust", "techreborn:industrial_grinder", count=4)),
        # Saw dust, not planks: a log hand-crafts into four planks and the planner
        # rightly prefers that, so planks would never prove the sawmill ran.
        ("build setup: industrial sawmill casing and water from materials, saw planks into saw dust", 300,
         _built(["techreborn:industrial_sawmill 1", "techreborn:basic_machine_casing 18", "techreborn:advanced_machine_casing 8",
                 gen, "minecraft:coal 8", "minecraft:water_bucket 2", "minecraft:oak_planks 1"],
                "techreborn:saw_dust", "techreborn:industrial_sawmill", count=8)),
        ("build setup: industrial electrolyzer and generator from materials, electrolyze sapphire dust", 300,
         _built(["techreborn:industrial_electrolyzer 1", gen, "minecraft:coal 8",
                 "techreborn:sapphire_dust 8", "techreborn:cell 3"],
                "techreborn:aluminum_dust", "techreborn:industrial_electrolyzer", count=2)),
        # 30/t for 2000t is 60000E: 16 coal and about 300s of generator supply.
        ("build setup: implosion compressor casing from materials, implode an iridium alloy plate", 540,
         _built(["techreborn:implosion_compressor 1", "techreborn:advanced_machine_casing 26",
                 gen, "minecraft:coal 16", "techreborn:iridium_alloy_ingot 1", "minecraft:tnt 8"],
                "techreborn:iridium_alloy_plate", "techreborn:implosion_compressor")),
        ("build setup: industrial blast furnace casing from materials, fire a pottery sherd", 360,
         _built(["techreborn:industrial_blast_furnace 1", "techreborn:basic_machine_casing 34",
                 gen, "minecraft:coal 8",
                 "minecraft:clay_ball 4", "minecraft:fishing_rod 1", "minecraft:lava_bucket 2", "techreborn:copper_cable 1"],
                "minecraft:angler_pottery_sherd", "techreborn:industrial_blast_furnace")),
        # Heat 3000: standard casing reaches only 1860, industrial 3730.
        ("build setup: industrial blast furnace in industrial casing, fire blackstone at high heat", 420,
         _built(["techreborn:industrial_blast_furnace 1", "techreborn:industrial_machine_casing 34",
                 gen, "minecraft:coal 8",
                 "minecraft:cobblestone 1", "minecraft:lava_bucket 2", "techreborn:copper_cable 1"],
                "minecraft:blackstone", "techreborn:industrial_blast_furnace")),
        # The coil ring is built around the controller and the creative panel inside it
        # charges it before the cells go in: ignition consumes the 80M start energy and
        # closes the input, and the run then draws 2048/t for 1024t, so the buffer must
        # already hold 82.1M when the cells load or the run strands at tick 1 (nightly
        # #115 proof run: energy 80M -> 1024, craftingTickTime stuck at 1). The adapter
        # pre-charges to 85M. On 1.21.1 the creative panel fills the controller outright
        # (~54 s total); on 1.20.1 it outputs 8192/t, so pre-charging is 85M/163840 =
        # 519 s and the whole scenario needs ~575 s.
        ("build setup: fusion coil ring and charge from materials, fuse platinum dust", 660,
         _built(["techreborn:fusion_control_computer 1", "techreborn:fusion_coil 16",
                 "techreborn:creative_solar_panel 1",
                 'techreborn:cell 1 "techreborn:wolframium"', 'techreborn:cell 1 "techreborn:beryllium"'],
                "techreborn:platinum_dust", "techreborn:fusion_control_computer")),
    ]
