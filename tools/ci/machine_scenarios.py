"""Arena scenarios for machine setups built through the build goal, registered into scenarios.py.

Each gives the companion the setup's materials (creative rotation/power sources stand in for a
player's network, as in the standing-machine fixtures; the Mekanism ones use a real heat
generator and the refuel order), then one chained order: build the setup, then use it. Passing
needs the "Built the ..." line plus the product, and where the executor logs it, the station the
recipe ran on — so a product made some other way does not count.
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
        ["create:depot 1", "create:mechanical_press 1", "create:shaft 1", "create:creative_motor 1",
         "minecraft:iron_ingot 1"],
        "build a create press then get 1 create:iron_sheet",
        _use("press", "Built the create press.", "create:iron_sheet", "create:depot"))),
    ("build and use a create saw", 150, _case(
        ["create:mechanical_saw 1", "create:shaft 1", "create:creative_motor 1", "minecraft:oak_log 1"],
        "build a create saw then get 1 minecraft:stripped_oak_log",
        _use("saw", "Built the create saw.", "minecraft:stripped_oak_log", "create:mechanical_saw"))),
    ("build and use a create mixer", 150, _case(
        ["create:basin 1", "create:mechanical_mixer 1", "create:cogwheel 1", "create:large_cogwheel 1", "create:shaft 2",
         "create:gearbox 1", "create:creative_motor 1", "minecraft:andesite 1", "minecraft:iron_nugget 1"],
        "build a create mixer then get 1 create:andesite_alloy",
        _use("mixer", "Built the create mixer.", "create:andesite_alloy", "create:basin"))),
    ("build and use a create compactor", 150, _case(
        ["create:basin 1", "create:mechanical_press 1", "create:shaft 1", "create:creative_motor 1",
         "minecraft:calcite 1", "minecraft:flint 2", "minecraft:lava_bucket 1"],
        "build a create compactor then get 1 minecraft:diorite",
        _use("compactor", "Built the create compactor.", "minecraft:diorite", "create:basin"))),
    ("build and use create crushing wheels", 150, _case(
        ["create:crushing_wheel 2", "create:shaft 3", "create:gearbox 3", "create:creative_motor 1",
         "minecraft:raw_iron 1"],
        "build create crushing wheels then get 1 create:crushed_raw_iron",
        _use("crusher", "Built the create crushing wheels.", "create:crushed_raw_iron"))),
]


def _me_network(probe):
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
    return _case(
        ["ae2:interface 1", "ae2:drive 1", "ae2:creative_energy_cell 1", "ae2:item_storage_cell_1k 1",
         "minecraft:diamond 1"],
        "build an me network then unload", passed)


def register_machine_scenarios(mod_scenarios, probe):
    pack = CREATE + [
        ("build and use an ae2 inscriber", 150, _case(
            ["ae2:inscriber 1", "ae2:creative_energy_cell 1", "ae2:silicon_press 1", "ae2:silicon 1"],
            "build an ae2 inscriber then get 1 ae2:printed_silicon",
            _use("inscriber", "Built the ae2 inscriber.", "ae2:printed_silicon", "ae2:inscriber"))),
        ("build and use an ae2 charger", 150, _case(
            ["ae2:charger 1", "ae2:creative_energy_cell 1", "ae2:certus_quartz_crystal 1"],
            "build an ae2 charger then get 1 ae2:charged_certus_quartz_crystal",
            _use("charger", "Built the ae2 charger.", "ae2:charged_certus_quartz_crystal", "ae2:charger"))),
        ("build and use an me network", 240, _me_network(probe)),
        ("build and use a mekanism enrichment chamber", 300, _case(
            ["mekanism:enrichment_chamber 1", "mekanism:basic_universal_cable 1", "mekanismgenerators:heat_generator 1", "minecraft:coal 4", "minecraft:iron_ore 1"],
            "build a mekanism enrichment chamber then refuel then get 1 mekanism:dust_iron",
            _use("enrichment", "Built the mekanism enrichment chamber.", "mekanism:dust_iron",
                 "mekanism:enrichment_chamber"))),
        ("build and use a mekanism metallurgic infuser", 180, _case(
            ["mekanism:metallurgic_infuser 1", "mekanism:basic_universal_cable 1", "mekanism:creative_energy_cube 1",
             "minecraft:iron_ingot 1", "minecraft:redstone 2"],
            "build a mekanism metallurgic infuser then get 1 mekanism:alloy_infused",
            _use("infuser", "Built the mekanism metallurgic infuser.", "mekanism:alloy_infused",
                 "mekanism:metallurgic_infuser"))),
    ]
    mod_scenarios["create"] += CREATE
    mod_scenarios["pack"] += pack
