"""Arena scenarios for machine setups built through the build goal, registered into scenarios.py.

Each gives the companion the setup's materials, then one chained order: build the setup, then
use it. Passing needs the "Built the ..." line plus the product, and where the executor logs
it, the station the recipe ran on — so a product made some other way does not count.

Two families per machine: a carried creative source (the shortcut a player with a creative
cell/motor would get), and generated power — a heat generator, vibration chamber or water
wheel with its channel, fed charcoal through the refuel order. The generated-power cases are
the survival proof: no creative block stands anywhere in them.
"""
import re


def _use(name, built, want, via=None):
    def passed(y, inv, log):
        if built not in log or inv.get(want, 0) < 1:
            return False
        return via is None or f"station={via}" in log
    return passed


def _side_config(name, built, want, via, *sides):
    """Built, product made on the station, and the build log shows the assigned sides the
    machines were configured with — the chain ran on the six-side model, not on whichever
    faces the machines' default configurations happen to use."""
    base = _use(name, built, want, via)
    def passed(y, inv, log):
        return base(y, inv, log) and all(side in log for side in sides)
    return passed


def _case(gear, order, passed):
    def build(ox):
        return [], (ox + 2, -60, 5), [f"companion give {g}" for g in gear], order, passed
    return build


CREATE = [
    ("build and use a create press", 150, _case(
        ["create:depot 1", "create:mechanical_press 1", "create:cogwheel 1", "create:large_cogwheel 1",
         "create:shaft 1", "create:creative_motor 1", "minecraft:iron_ingot 1"],
        "build a create press then get 1 create:iron_sheet",
        _use("press", "Built the create press.", "create:iron_sheet", "create:depot"))),
    ("build and use a create press on generated power", 300, _case(
        ["create:depot 1", "create:mechanical_press 1", "create:cogwheel 1", "create:large_cogwheel 1",
         "create:shaft 1", "create:water_wheel 1", "minecraft:cobblestone 16", "minecraft:water_bucket 1",
         "minecraft:iron_ingot 1"],
        "build a create press then get 1 create:iron_sheet",
        _use("press", "Built the create press.", "create:iron_sheet", "create:depot"))),
    ("build and use a create saw", 150, _case(
        ["create:mechanical_saw 1", "create:cogwheel 1", "create:large_cogwheel 1", "create:shaft 1",
         "create:creative_motor 1", "create:andesite_alloy 1"],
        "build a create saw then get 6 create:shaft",
        _use("saw", "Built the create saw.", "create:shaft", "create:mechanical_saw"))),
    ("build and use a create saw on generated power", 300, _case(
        ["create:mechanical_saw 1", "create:cogwheel 1", "create:large_cogwheel 1", "create:shaft 1",
         "create:water_wheel 1", "minecraft:cobblestone 7", "minecraft:water_bucket 1",
         "create:andesite_alloy 1"],
        "build a create saw then get 6 create:shaft",
        _use("saw", "Built the create saw.", "create:shaft", "create:mechanical_saw"))),
    ("build and use a create mixer", 150, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 2", "create:large_cogwheel 2", "create:shaft 1",
         "create:gearbox 1", "create:creative_motor 1", "minecraft:cobblestone 1",
         "minecraft:andesite 1", "minecraft:iron_nugget 1"],
        "build a create mixer then get 1 create:andesite_alloy",
        _use("mixer", "Built the create mixer.", "create:andesite_alloy", "create:basin"))),
    ("build and use a create mixer on generated power", 300, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 2", "create:large_cogwheel 2", "create:shaft 1",
         "create:gearbox 1", "create:water_wheel 1", "minecraft:cobblestone 11", "minecraft:water_bucket 1",
         "minecraft:andesite 1", "minecraft:iron_nugget 1"],
        "build a create mixer then get 1 create:andesite_alloy",
        _use("mixer", "Built the create mixer.", "create:andesite_alloy", "create:basin"))),
    # Heated mixing: a blaze burner under the basin, auto-fed charcoal by the craft itself
    # (no refuel order in the chain: heat is modelled and fed before inputs go in).
    # Charcoal only ever heats; superheated recipes need a blaze cake instead.
    ("build and use a heated create mixer", 300, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 2", "create:large_cogwheel 2", "create:shaft 1",
         "create:gearbox 1", "create:creative_motor 1", "create:blaze_burner 1", "minecraft:charcoal 4",
         "minecraft:copper_ingot 1", "create:zinc_ingot 1"],
        "build a create mixer then get 1 create:brass_ingot",
        _use("mixer", "Built the create mixer.", "create:brass_ingot", "create:basin"))),
    ("build and use a create millstone", 150, _case(
        ["create:millstone 1", "create:gearbox 1", "create:shaft 2", "create:creative_motor 1",
         "minecraft:wheat 4"],
        "build a create millstone then get 1 create:wheat_flour",
        _use("millstone", "Built the create millstone.", "create:wheat_flour", "create:millstone"))),
    ("build and use a create millstone on generated power", 300, _case(
        ["create:millstone 1", "create:gearbox 1", "create:shaft 2", "create:water_wheel 1",
         "minecraft:cobblestone 16", "minecraft:water_bucket 1", "minecraft:wheat 4"],
        "build a create millstone then get 1 create:wheat_flour",
        _use("millstone", "Built the create millstone.", "create:wheat_flour", "create:millstone"))),
    ("build and use a create compactor", 150, _case(
        ["create:basin 1", "create:mechanical_press 1", "create:cogwheel 1", "create:large_cogwheel 1",
         "create:shaft 1", "create:creative_motor 1", "create:blaze_burner 1",
         "minecraft:calcite 1", "minecraft:flint 2", "minecraft:lava_bucket 1"],
        "build a create compactor then get 1 minecraft:diorite",
        _use("compactor", "Built the create compactor.", "minecraft:diorite", "create:basin"))),
    ("build and use create crushing wheels", 150, _case(
        ["create:crushing_wheel 2", "create:shaft 6", "create:gearbox 5", "create:cogwheel 3", "create:large_cogwheel 1", "create:creative_motor 1",
         "minecraft:raw_iron 1"],
        "build create crushing wheels then get 1 create:crushed_raw_iron",
        _use("crusher", "Built the create crushing wheels.", "create:crushed_raw_iron"))),
    # The source sits on a horizontal shaft line (a water wheel cannot face down), with the
    # same contained east channel as the press: no creative block anywhere in this case.
    ("build and use create crushing wheels on generated power", 300, _case(
        ["create:crushing_wheel 2", "create:shaft 6", "create:gearbox 5", "create:cogwheel 3", "create:large_cogwheel 1",
         "create:water_wheel 1", "minecraft:cobblestone 16", "minecraft:water_bucket 1",
         "minecraft:raw_iron 1"],
        "build create crushing wheels then get 1 create:crushed_raw_iron",
        _use("crusher", "Built the create crushing wheels.", "create:crushed_raw_iron"))),
    # Superheated mixing: only a blaze cake superheats the burner (charcoal merely heats),
    # and Create's superheated recipe is fluid out — 20 cobblestone at 50 mB a piece fill a
    # bucket of lava, taken from the basin's tank with the carried empty bucket.
    ("superheat a create mixer with a blaze cake and bucket the lava", 300, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 2", "create:large_cogwheel 2", "create:shaft 1",
         "create:gearbox 1", "create:creative_motor 1", "create:blaze_burner 1", "create:blaze_cake 1",
         "minecraft:cobblestone 20", "minecraft:bucket 1"],
        "build a create mixer then get 1 minecraft:lava_bucket",
        _use("mixer", "Built the create mixer.", "minecraft:lava_bucket", "create:basin"))),
]


def _me_network(probe, gear, order):
    def passed(y, inv, log):
        if "Built the me network." not in log or "Unloaded." not in log:
            return False
        m = re.search(r"build me network anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        # The diamond went into the fitted storage cell in the drive, through the interface.
        drive = f"{ax + 3} {ay} {az}"
        return probe(f'execute if data block {drive} inv.item0.tag.keys[{{id:"minecraft:diamond"}}]',
                     f"ME CELL {drive}")(y, inv, log)
    return _case(gear, order, passed)


def _me_controller_network(probe, gear, order):
    """Controller network: the drive touches only the cable over the controller, so the diamond
    reaching the fitted cell proves the cable part connected it to the controller."""
    def passed(y, inv, log):
        if "Built the me controller network." not in log or "Unloaded." not in log:
            return False
        m = re.search(r"build me controller network anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        drive = f"{ax + 3} {ay + 2} {az}"
        checks = [
            (f"execute if block {ax + 3} {ay} {az} ae2:controller", "ME CONTROLLER"),
            (f"execute if block {ax + 3} {ay + 1} {az} ae2:cable_bus", "ME CABLE"),
            (f"execute if block {ax + 3} {ay} {az - 1} ae2:pattern_provider", "ME PROVIDER"),
            (f'execute if data block {drive} inv.item0.tag.keys[{{id:"minecraft:diamond"}}]', "ME CELL"),
        ]
        return all(probe(cmd, f"{tag} {drive}")(y, inv, log) for cmd, tag in checks)
    return _case(gear, order, passed)


def _me_large_network(probe, gear, order):
    """Large network: a two-cable dense spine with terminals as parts on it, two drives,
    providers, assemblers and interfaces branching off. The diamond unloaded into a fitted
    cell and the oak-planks pattern the companion encoded from a blank and fitted into a
    provider are the proof — both only work if the spine really connects every device."""
    def passed(y, inv, log):
        if "Built the large me network." not in log or "Unloaded." not in log:
            return False
        if "Encoded a pattern for minecraft:oak_planks" not in log:
            return False
        m = re.search(r"build large me network anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        checks = [
            (f"execute if block {ax + 3} {ay} {az} ae2:controller", "ME LARGE CONTROLLER"),
            (f'execute if data block {ax + 3} {ay + 1} {az} {{cable:{{id:"ae2:fluix_smart_dense_cable"}}}}',
             "ME LARGE SPINE LOW"),
            (f'execute if data block {ax + 3} {ay + 2} {az} {{cable:{{id:"ae2:fluix_smart_dense_cable"}}}}',
             "ME LARGE SPINE HIGH"),
            (f'execute if data block {ax + 3} {ay + 2} {az + 1} {{south:{{id:"ae2:pattern_encoding_terminal"}}}}',
             "ME LARGE ENCODING TERMINAL"),
            (f'execute if data block {ax + 3} {ay + 1} {az + 1} {{south:{{id:"ae2:terminal"}}}}',
             "ME LARGE TERMINAL"),
        ]
        if not all(probe(cmd, f"{tag} {ax} {ay} {az}")(y, inv, log) for cmd, tag in checks):
            return False
        pattern = 'patterns[{id:"ae2:crafting_pattern",tag:{recipe:"minecraft:oak_planks"}}]'
        providers = [f"{ax + 3} {ay} {az - 1}", f"{ax + 3} {ay + 2} {az - 1}"]
        if not any(probe(f"execute if data block {pos} {pattern}", f"ME LARGE PATTERN {pos}")(y, inv, log)
                   for pos in providers):
            return False
        drives = [f"{ax + 3} {ay + 3} {az}", f"{ax + 4} {ay + 2} {az}"]
        return any(probe(f'execute if data block {pos} inv.item0.tag.keys[{{id:"minecraft:diamond"}}]',
                         f"ME LARGE CELL {pos}")(y, inv, log) for pos in drives)
    return _case(gear, order, passed)


def _encode_autocraft(probe):
    """A standing network with logs in its cell and an empty provider: the companion encodes
    the planks pattern from a blank, fits it, then a keep order has the network autocraft
    planks it was short of. No pattern is seeded by the fixture."""
    def build(ox):
        drive = f"{ox+7} -60 4"
        cell = 'id:"ae2:item_storage_cell_1k",Count:1b,tag:{keys:[{"#c":"ae2:i",id:"minecraft:oak_log"}],amts:[L;4L],ic:4L}'
        cmds = [f"setblock {ox+7} -60 6 ae2:creative_energy_cell",
                f"setblock {drive} ae2:drive{{inv:{{item0:{{{cell}}}}}}}",
                f"setblock {ox+7} -60 5 ae2:interface",
                f"setblock {ox+7} -59 5 ae2:pattern_provider",
                f"setblock {ox+7} -58 5 ae2:molecular_assembler",
                f"setblock {ox+7} -59 6 ae2:1k_crafting_storage"]
        gear = ["companion give ae2:blank_pattern 1",
                "tp @e[type=playertwo:companion,distance=..24] " + f"{ox+5} -60 5",
                "companion tell order keep 2", "companion tell order only oak planks",
                "companion tell order count 4", "companion tell order priority 10"]
        def passed(y, inv, log):
            if "Encoded a pattern for minecraft:oak_planks" not in log:
                return False
            return probe(f'execute if data block {drive} inv.item0.tag.keys[{{id:"minecraft:oak_planks"}}]',
                         f"ME ENCODED AUTOCRAFT {ox}")(y, inv, log)
        return cmds, (ox + 5, -60, 5), gear, "encode a pattern for oak planks then work", passed
    return build


def _standing_purification():
    gear = ["mekanism:purification_chamber 1", "mekanism:electrolytic_separator 1",
            "mekanism:basic_pressurized_tube 32", "mekanism:basic_chemical_tank 1",
            "mekanism:basic_universal_cable 16", "powah:energy_cell_creative 1",
            "minecraft:water_bucket 1", "minecraft:iron_ore 1"]
    def build(ox):
        # A bare chamber stands south-east of the companion, powered by nothing and fed
        # no oxygen. The clump order must build the supply chain, not use this chamber.
        cmds = [f"setblock {ox + 8} -60 10 mekanism:purification_chamber[facing=north]"]
        return cmds, (ox + 2, -60, 5), [f"companion give {g}" for g in gear], \
            "get 3 mekanism:clump_iron", \
            _use("purification", "Built the mekanism purification chamber.", "mekanism:clump_iron",
                 "mekanism:purification_chamber")
    return build


def register_machine_scenarios(mod_scenarios, probe):
    pack = CREATE + [
        ("build and use an ae2 inscriber", 150, _case(
            ["ae2:inscriber 1", "ae2:creative_energy_cell 1", "ae2:silicon_press 1", "ae2:silicon 1"],
            "build an ae2 inscriber then get 1 ae2:printed_silicon",
            _use("inscriber", "Built the ae2 inscriber.", "ae2:printed_silicon", "ae2:inscriber"))),
        ("build and use an ae2 inscriber on generated power", 300, _case(
            ["ae2:inscriber 1", "ae2:vibration_chamber 1", "minecraft:charcoal 16",
             "ae2:silicon_press 1", "ae2:silicon 1"],
            "build an ae2 inscriber then refuel then get 1 ae2:printed_silicon",
            _use("inscriber", "Built the ae2 inscriber.", "ae2:printed_silicon", "ae2:inscriber"))),
        ("build and use an ae2 charger", 150, _case(
            ["ae2:charger 1", "ae2:creative_energy_cell 1", "ae2:certus_quartz_crystal 1"],
            "build an ae2 charger then get 1 ae2:charged_certus_quartz_crystal",
            _use("charger", "Built the ae2 charger.", "ae2:charged_certus_quartz_crystal", "ae2:charger"))),
        ("build and use an ae2 charger on generated power", 300, _case(
            ["ae2:charger 1", "ae2:vibration_chamber 1", "minecraft:charcoal 16",
             "ae2:certus_quartz_crystal 1"],
            "build an ae2 charger then refuel then get 1 ae2:charged_certus_quartz_crystal",
            _use("charger", "Built the ae2 charger.", "ae2:charged_certus_quartz_crystal", "ae2:charger"))),
        ("build and use an me network", 240, _me_network(probe,
            ["ae2:interface 1", "ae2:drive 1", "ae2:creative_energy_cell 1", "ae2:item_storage_cell_1k 1",
             "minecraft:diamond 1"],
            "build an me network then unload")),
        ("build and use an me network on generated power", 300, _me_network(probe,
            ["ae2:interface 1", "ae2:drive 1", "ae2:vibration_chamber 1", "ae2:item_storage_cell_1k 1",
             "minecraft:charcoal 16", "minecraft:diamond 1"],
            "build an me network then refuel then unload")),
        ("build and use an me controller network", 300, _me_controller_network(probe,
            ["ae2:controller 1", "ae2:fluix_glass_cable 1", "ae2:interface 1", "ae2:drive 1",
             "ae2:pattern_provider 1", "ae2:molecular_assembler 1", "ae2:1k_crafting_storage 1",
             "ae2:creative_energy_cell 1", "ae2:item_storage_cell_1k 1", "minecraft:diamond 1"],
            "build an me controller network then unload")),
        ("build and use an me controller network on generated power", 300, _me_controller_network(probe,
            ["ae2:controller 1", "ae2:fluix_glass_cable 1", "ae2:interface 1", "ae2:drive 1",
             "ae2:pattern_provider 1", "ae2:molecular_assembler 1", "ae2:1k_crafting_storage 1",
             "ae2:vibration_chamber 1", "ae2:item_storage_cell_1k 1", "minecraft:charcoal 16",
             "minecraft:diamond 1"],
            "build an me controller network then refuel then unload")),
        ("build a large me network and encode a pattern into it", 360, _me_large_network(probe,
            ["ae2:controller 1", "ae2:fluix_smart_dense_cable 2", "ae2:fluix_glass_cable 2", "ae2:terminal 1",
             "ae2:pattern_encoding_terminal 1", "ae2:interface 2", "ae2:pattern_provider 2",
             "ae2:molecular_assembler 2", "ae2:1k_crafting_storage 1", "ae2:4k_crafting_storage 1",
             "ae2:drive 2", "ae2:creative_energy_cell 1", "ae2:item_storage_cell_1k 2",
             "ae2:blank_pattern 1", "minecraft:oak_log 4", "minecraft:diamond 1"],
            "build a large me network then encode a pattern for oak planks then unload")),
        ("build a large me network on generated power and encode a pattern into it", 360, _me_large_network(probe,
            ["ae2:controller 1", "ae2:fluix_smart_dense_cable 2", "ae2:fluix_glass_cable 2", "ae2:terminal 1",
             "ae2:pattern_encoding_terminal 1", "ae2:interface 2", "ae2:pattern_provider 2",
             "ae2:molecular_assembler 2", "ae2:1k_crafting_storage 1", "ae2:4k_crafting_storage 1",
             "ae2:drive 2", "ae2:vibration_chamber 1", "ae2:item_storage_cell_1k 2",
             "ae2:blank_pattern 1", "minecraft:charcoal 16", "minecraft:oak_log 4", "minecraft:diamond 1"],
            "build a large me network then refuel then encode a pattern for oak planks then unload")),
        ("encode a blank pattern and have the network autocraft from it", 240, _encode_autocraft(probe)),
        ("build and use a mekanism enrichment chamber", 180, _case(
            ["mekanism:enrichment_chamber 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1", "minecraft:iron_ore 1"],
            "build a mekanism enrichment chamber then get 1 mekanism:dust_iron",
            _use("enrichment", "Built the mekanism enrichment chamber.", "mekanism:dust_iron",
                 "mekanism:enrichment_chamber"))),
        # One heat generator, fed a full refuel load: about 900 J a charcoal against a 10 kJ
        # run, so the dozen-plus charcoal are the point — four coal starved this before.
        ("build and use a mekanism enrichment chamber on generated power", 300, _case(
            ["mekanism:enrichment_chamber 1", "mekanism:basic_universal_cable 1",
             "mekanismgenerators:heat_generator 1", "minecraft:charcoal 16", "minecraft:iron_ore 1"],
            "build a mekanism enrichment chamber then refuel then get 1 mekanism:dust_iron",
            _use("enrichment", "Built the mekanism enrichment chamber.", "mekanism:dust_iron",
                 "mekanism:enrichment_chamber"))),
        ("build and use a mekanism metallurgic infuser", 180, _case(
            ["mekanism:metallurgic_infuser 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1",
             "minecraft:iron_ingot 1", "minecraft:redstone 2"],
            "build a mekanism metallurgic infuser then get 1 mekanism:alloy_infused",
            _use("infuser", "Built the mekanism metallurgic infuser.", "mekanism:alloy_infused",
                 "mekanism:metallurgic_infuser"))),
        ("build and use a mekanism metallurgic infuser on generated power", 300, _case(
            ["mekanism:metallurgic_infuser 1", "mekanism:basic_universal_cable 1",
             "mekanismgenerators:heat_generator 1", "minecraft:charcoal 16",
             "minecraft:iron_ingot 1", "minecraft:redstone 2"],
            "build a mekanism metallurgic infuser then refuel then get 1 mekanism:alloy_infused",
            _use("infuser", "Built the mekanism metallurgic infuser.", "mekanism:alloy_infused",
                 "mekanism:metallurgic_infuser"))),
        # The remaining single machines share the proven machine/cable/power layout; what is
        # machine-specific is the recipe slots, so these run on creative power only.
        ("build and use a mekanism crusher", 180, _case(
            ["mekanism:crusher 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1",
             "minecraft:cobblestone 1"],
            "build a mekanism crusher then get 1 minecraft:gravel",
            _use("crusher", "Built the mekanism crusher.", "minecraft:gravel", "mekanism:crusher"))),
        ("build and use a mekanism combiner", 180, _case(
            ["mekanism:combiner 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1",
             "minecraft:blue_dye 1", "minecraft:green_dye 1"],
            "build a mekanism combiner then get 4 minecraft:cyan_dye",
            _use("combiner", "Built the mekanism combiner.", "minecraft:cyan_dye", "mekanism:combiner"))),
        ("build and use a mekanism precision sawmill", 180, _case(
            ["mekanism:precision_sawmill 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1",
             "minecraft:oak_log 1"],
            "build a mekanism precision sawmill then get 6 minecraft:oak_planks",
            _use("sawmill", "Built the mekanism precision sawmill.", "minecraft:oak_planks",
                 "mekanism:precision_sawmill"))),
        ("build and use a mekanism osmium compressor", 180, _case(
            ["mekanism:osmium_compressor 1", "mekanism:basic_universal_cable 1", "powah:energy_cell_creative 1",
             "mekanism:dust_refined_obsidian 1", "mekanism:ingot_osmium 1"],
            "build a mekanism osmium compressor then get 1 mekanism:ingot_refined_obsidian",
            _use("compressor", "Built the mekanism osmium compressor.", "mekanism:ingot_refined_obsidian",
                 "mekanism:osmium_compressor"))),
        # The gas chain: separator splits the poured water, oxygen runs through the tube into
        # the chamber on its assigned west side, iron ore purifies to clumps. No flint carried.
        ("build and use a mekanism purification chamber", 240, _case(
            ["mekanism:purification_chamber 1", "mekanism:electrolytic_separator 1",
             "mekanism:basic_pressurized_tube 32", "mekanism:basic_chemical_tank 1",
             "mekanism:basic_universal_cable 16",
             "powah:energy_cell_creative 1", "minecraft:water_bucket 1", "minecraft:iron_ore 1"],
            "build a mekanism purification chamber then get 3 mekanism:clump_iron",
            _side_config("purification", "Built the mekanism purification chamber.", "mekanism:clump_iron",
                 "mekanism:purification_chamber",
                 "side config mekanism:purification_chamber", "power=south gas_in=west",
                 "side config mekanism:electrolytic_separator",
                 "power=south fluid_in=up gas_out_1=west gas_out_2=east"))),
        # Thirteen ores spend about 2,600 mB of oxygen: more than the first bucket's
        # 500, so the separator must be topped up from carried buckets while the batch
        # waits, and the 5,200 mB of hydrogen made alongside must go into the chemical
        # tank instead of filling the separator and stopping it.
        ("build and use a mekanism purification chamber on refills", 600, _case(
            ["mekanism:purification_chamber 1", "mekanism:electrolytic_separator 1",
             "mekanism:basic_pressurized_tube 32", "mekanism:basic_chemical_tank 1",
             "mekanism:basic_universal_cable 16",
             "powah:energy_cell_creative 1", "minecraft:water_bucket 6", "minecraft:iron_ore 13"],
            "build a mekanism purification chamber then get 39 mekanism:clump_iron",
            _use("purification", "Built the mekanism purification chamber.", "mekanism:clump_iron",
                 "mekanism:purification_chamber"))),
        # A purification chamber standing alone has no oxygen: the order must build the
        # supply chain instead of planning against the bare chamber and failing at use.
        ("purify beside a standing chamber with no oxygen supply", 300, _standing_purification()),
        # Hydrogen chloride: salt through the oxidizer and condensentrator to brine, a
        # separator's chlorine and another's hydrogen into the chemical infuser, acid
        # gas into the injection chamber. 140 salt is one run's worth with margin.
        ("build and use a mekanism chemical injection chamber", 600, _case(
            ["mekanism:chemical_injection_chamber 1", "mekanism:chemical_infuser 1",
             "mekanism:electrolytic_separator 2", "mekanism:rotary_condensentrator 1",
             "mekanism:chemical_oxidizer 2", "mekanism:basic_pressurized_tube 64",
             "mekanism:basic_mechanical_pipe 16", "mekanism:basic_universal_cable 64",
             "powah:energy_cell_creative 2", "minecraft:water_bucket 1",
             "mekanism:salt 140", "minecraft:iron_ore 1"],
            "build a mekanism chemical injection chamber then get 4 mekanism:shard_iron",
            _side_config("injection", "Built the mekanism chemical injection chamber.", "mekanism:shard_iron",
                 "mekanism:chemical_injection_chamber",
                 "side config mekanism:chemical_injection_chamber", "power=south gas_in=west",
                 "side config mekanism:chemical_infuser",
                 "power=south gas_in_1=west gas_in_2=east gas_out=north",
                 "gas_out_2=east(none)", "gas_out_1=west(none)"))),
        # The slurry chain: sulfuric acid from one sulfur dust (oxidizer, two infusers,
        # separator oxygen, condensentrator water vapour) dissolves the ore, the washer
        # rinses it in five buckets of water, the crystallizer makes five crystals.
        ("build and use a mekanism chemical dissolution chamber", 600, _case(
            ["mekanism:chemical_dissolution_chamber 1", "mekanism:chemical_washer 1",
             "mekanism:chemical_crystallizer 1", "mekanism:chemical_infuser 2",
             "mekanism:rotary_condensentrator 1", "mekanism:chemical_oxidizer 1",
             "mekanism:electrolytic_separator 1", "mekanism:basic_pressurized_tube 64",
             "mekanism:basic_universal_cable 64",
             "powah:energy_cell_creative 2", "minecraft:water_bucket 7",
             "mekanism:dust_sulfur 1", "minecraft:iron_ore 1"],
            "build a mekanism chemical dissolution chamber then get 5 mekanism:crystal_iron",
            _side_config("slurry", "Built the mekanism chemical dissolution chamber.", "mekanism:crystal_iron",
                 "mekanism:chemical_dissolution_chamber",
                 "side config mekanism:chemical_dissolution_chamber",
                 "power=south gas_in=west slurry_out=east",
                 "side config mekanism:chemical_washer",
                 "power=south fluid_in=up slurry_in=west slurry_out=east",
                 "side config mekanism:chemical_crystallizer", "power=south slurry_in=west"))),
        # Industrial Foregoing layouts standing: the build fits the lens / pours the
        # buckets, then the chained order uses the standing plant. No latex bucket is
        # carried for the latex line, so dry rubber proves the pipes carried it.
        ("build and use a latex line", 600, _case(
            ["industrialforegoing:fluid_extractor 1", "minecraft:oak_log 3",
             "mekanism:basic_mechanical_pipe 2", "industrialforegoing:latex_processing_unit 1",
             "industrialforegoing:pitiful_generator 2", "minecraft:charcoal 8",
             "minecraft:water_bucket 2"],
            "build a latex line then get 1 industrialforegoing:dryrubber",
            _use("latex line", "Built the latex line.", "industrialforegoing:dryrubber"))),
        ("build and use a stonework factory", 300, _case(
            ["industrialforegoing:material_stonework_factory 1",
             "industrialforegoing:pitiful_generator 2", "minecraft:charcoal 8",
             "minecraft:water_bucket 2", "minecraft:lava_bucket 2"],
            "build a stonework factory then get 1 minecraft:obsidian",
            _use("stonework", "Built the stonework factory.", "minecraft:obsidian"))),
        ("build and use a laser drill", 600, _case(
            ["industrialforegoing:ore_laser_base 1", "industrialforegoing:laser_drill 1",
             "industrialforegoing:pitiful_generator 4", "minecraft:charcoal 16",
             "industrialforegoing:laser_lens15 6"],
            "build a laser drill then get 1 minecraft:coal_ore",
            _use("laser drill", "Built the laser drill.", "minecraft:coal_ore"))),
        ("build a fluid laser drill", 180, _case(
            ["industrialforegoing:fluid_laser_base 1", "industrialforegoing:laser_drill 1",
             "industrialforegoing:pitiful_generator 2", "minecraft:charcoal 8"],
            "build a fluid laser drill",
            lambda y, inv, log: "Built the fluid laser drill." in log
            and inv.get("industrialforegoing:fluid_laser_base", 0) == 0)),
    ]
    mod_scenarios["create"] += CREATE
    mod_scenarios["pack"] += pack
