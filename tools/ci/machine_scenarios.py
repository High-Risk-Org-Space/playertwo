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
    # Heated mixing: a blaze burner under the basin, fed charcoal (80 s of heat a piece).
    # Charcoal only ever heats; superheated recipes need a blaze cake instead.
    ("build and use a heated create mixer", 300, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 2", "create:large_cogwheel 2", "create:shaft 1",
         "create:gearbox 1", "create:creative_motor 1", "create:blaze_burner 1", "minecraft:charcoal 4",
         "minecraft:copper_ingot 1", "create:zinc_ingot 1"],
        "build a create mixer then refuel then get 1 create:brass_ingot",
        _use("mixer", "Built the create mixer.", "create:brass_ingot", "create:basin"))),
    ("build and use a create compactor", 150, _case(
        ["create:basin 1", "create:mechanical_press 1", "create:cogwheel 1", "create:large_cogwheel 1",
         "create:shaft 1", "create:creative_motor 1",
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
        "build a create mixer then refuel then get 1 minecraft:lava_bucket",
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
    ]
    mod_scenarios["create"] += CREATE
    mod_scenarios["pack"] += pack
