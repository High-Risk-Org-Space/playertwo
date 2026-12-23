"""Arena scenarios for the build goal (shelter / portal frame / modded structures), registered into scenarios.py.

Kept in their own file so the playthrough lane's edits to scenarios.py/playthrough.py don't
collide with these. Each checks the log line the companion says when done, plus the blocks
actually standing where the layout puts them, relative to the anchor it logged.
"""
import re


def _shelter_checks():
    # any solid block counts for a shelter cell, so "solid" probes not-air rather than a material
    return [(-2, 0, -2, "solid"), (2, 1, -2, "solid"), (0, 2, 0, "solid"), (2, 2, 2, "solid"),
            (0, 0, 2, "air"), (0, 1, 0, "air")]  # doorway and interior stay open


def _passed(name, done, checks, probe):
    def passed(y, inv, log):
        if done not in log:
            return False
        m = re.search(rf"build {name} anchored at (-?\d+), (-?\d+), (-?\d+)", log)
        if not m:
            return False
        ax, ay, az = (int(m[i]) for i in (1, 2, 3))
        for dx, dy, dz, want in checks:
            at = f"{ax + dx} {ay + dy} {az + dz}"
            if want == "solid":
                question = f"execute unless block {at} minecraft:air"
            elif want == "air":
                question = f"execute if block {at} minecraft:air"
            else:
                question = f"execute if block {at} {want}"
            if not probe(question, f"BUILD CELL {at} {want}")(y, inv, log):
                return False
        return True
    return passed


def register_build_scenarios(scenarios, probe):
    def shelter_carried(ox):
        # Materials in hand: pure placement. (No exact leftover count: once built, idle
        # free-tool crafting spends spare planks before the next status poll can see them.)
        gear = ["companion give minecraft:oak_planks 64"]
        return [], (ox + 5, -60, 5), gear, "build a shelter", \
            _passed("shelter", "Built the shelter.", _shelter_checks(), probe)

    def shelter_gathered(ox):
        # Nothing carried: two trees are the shelter. 55 planks = 14 logs; the trees hold 16.
        cmds = []
        for tx in (ox + 11, ox + 15):
            cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:oak_leaves[distance=1]",
                     f"fill {tx} -60 5 {tx} -53 5 minecraft:oak_log"]
        # Chest storage line required: segment 51331149527 built without chest
        # after species chain failed, milestone proof unpassable.
        return cmds, (ox + 5, -60, 5), [], "build a shelter", \
            lambda y, inv, log: "is storage:" in log and \
                _passed("shelter", "Built the shelter.", _shelter_checks(), probe)(y, inv, log)

    def portal_carried(ox):
        gear = ["companion give minecraft:obsidian 10"]
        checks = [(-1, 0, 0, "minecraft:obsidian"), (2, 2, 0, "minecraft:obsidian"),
                  (0, 3, 0, "minecraft:obsidian"), (1, -1, 0, "minecraft:obsidian"),
                  (0, 1, 0, "air"), (1, 2, 0, "air")]
        return [], (ox + 5, -60, 5), gear, "build a nether portal", \
            lambda y, inv, log: not inv.get("minecraft:obsidian") and \
                _passed("portal frame", "Built the portal frame.", checks, probe)(y, inv, log)

    def portal_gathered(ox):
        # Obsidian standing in the arena and a diamond pickaxe: mine the frame's material first.
        cmds = [f"fill {ox + 10} -60 3 {ox + 11} -56 3 minecraft:obsidian"]
        gear = ["companion give minecraft:diamond_pickaxe 1"]
        checks = [(-1, 0, 0, "minecraft:obsidian"), (2, 2, 0, "minecraft:obsidian"),
                  (0, 3, 0, "minecraft:obsidian"), (1, -1, 0, "minecraft:obsidian"),
                  (0, 1, 0, "air")]
        return cmds, (ox + 5, -60, 5), gear, "build a nether portal", \
            _passed("portal frame", "Built the portal frame.", checks, probe)

    def shelter_bed(ox):
        # Planks, chest and a bed carried: the bed is placed in the corner and used,
        # setting the respawn point (proof is the log line plus the bed block standing).
        gear = ["companion give minecraft:oak_planks 64", "companion give minecraft:chest 1",
                "companion give minecraft:white_bed 1"]
        checks = _shelter_checks() + [(1, 0, -1, "minecraft:white_bed"), (1, 0, 0, "minecraft:white_bed"),
                                      (-1, 0, -1, "minecraft:chest")]
        return [], (ox + 5, -60, 5), gear, "build a shelter", \
            lambda y, inv, log: "respawn point set" in log and \
                _passed("shelter", "Built the shelter.", checks, probe)(y, inv, log)

    scenarios += [
        ("build a shelter from carried planks", 120, shelter_carried),
        ("build a shelter with a bed and set respawn", 120, shelter_bed),
        ("build a shelter gathering its own timber", 300, shelter_gathered),
        ("build a nether portal frame from carried obsidian", 120, portal_carried),
        ("build a nether portal frame mining its obsidian", 360, portal_gathered),
    ]


_send = None  # scenarios.py's command sender, handed in at registration


def _build_then_use(name, gear, order, want, supply, cmds=(), pos=None, refill=False):
    """Build a modded structure from carried materials, then use it in the same order chain.

    Power is the harness's, as with every standing-station scenario: `supply(anchor)` runs once
    the build reports done and fills what the layout deliberately leaves empty (a spark over the
    terra plate, mana in the alfheim pools, source in the jar, LP in the altar). With
    `refill` it runs on every poll instead: a demonic slate needs 15,000 LP through an
    altar that holds 10,000, so the supply has to keep arriving while it infuses, as a
    player's sacrifices would. What is under test is that the companion raises a
    structure the mod itself accepts, then works it.
    """
    state = {}
    def passed(y, inv, log):
        if f"Built the {name}." in log and (refill or "supplied" not in state):
            m = re.search(rf"build {re.escape(name)} anchored at (-?\d+), (-?\d+), (-?\d+)", log)
            if m:
                state["supplied"] = True
                for cmd in supply(tuple(int(m[i]) for i in (1, 2, 3))):
                    _send(cmd)
        return inv.get(want, 0) >= 1
    def build(ox):
        return list(cmds(ox) if callable(cmds) else cmds), pos(ox) if pos else (ox + 5, -60, 5), \
            [f"companion give {g}" for g in gear], order, passed
    return build


def _stored(name, offset, key, score):
    """Poll a block's stored power (pool mana / jar source) into a scoreboard fake player.

    Returns (state, poll): poll(log) sends the read once the build anchor is logged (a
    planner-built structure logs its anchor but no "Built the ..." line) and
    folds every reply in the log into state["max"] / state["last"]. Replies land in the
    log a poll later than the send, which the pass checks below allow for. The harness
    supplies no power in these scenarios, so a rising number is generation, and a falling
    one after the craft is the craft spending it.
    """
    state = {"max": 0, "last": None}
    def poll(log):
        if "anchor" not in state:
            m = re.search(rf"build {re.escape(name)} anchored at (-?\d+), (-?\d+), (-?\d+)", log)
            if not m:
                return
            state["anchor"] = tuple(int(m[i]) for i in (1, 2, 3))
        ax, ay, az = state["anchor"]
        at = f"{ax + offset[0]} {ay + offset[1]} {az + offset[2]}"
        _send(f"execute store result score {score} ptpower run data get block {at} {key}")
        _send(f"scoreboard players get {score} ptpower")
        seen = [int(v) for v in re.findall(rf"{score} has (\d+)", log)]
        if seen:
            state["max"] = max(state["max"], *seen)
            state["last"] = seen[-1]
    return state, poll


def register_modded_build_scenarios(mod_scenarios, send):
    """Botania structures run in the botania set (and pack, which includes it); Ars Nouveau and
    Blood Magic only exist in the pack set."""
    global _send
    _send = send

    def terra_plate(ox):
        # A filled mana pool with its spark already standing east of the build site; the plate's
        # own spark is summoned over it once built (a spark is an entity, not a layout block).
        cmds = [f"setblock {ox + 9} -60 5 botania:mana_pool{{mana:1000000}}",
                f"summon botania:spark {ox + 9}.5 -58.75 5.5"]
        gear = ["botania:livingrock 5", "minecraft:lapis_block 4", "botania:terra_plate 1",
                "botania:manasteel_ingot 1", "botania:mana_diamond 1", "botania:mana_pearl 1"]
        return _build_then_use("terra plate", gear,
                               "build a terra plate then get 1 botania:terrasteel_ingot",
                               "botania:terrasteel_ingot",
                               lambda a: [f"summon botania:spark {a[0]}.5 {a[1] + 1.25} {a[2]}.5"],
                               cmds)(ox)

    def alfheim_portal(ox):
        gear = ["botania:livingwood_log 8", "botania:glimmering_livingwood_log 3", "botania:alfheim_portal 1",
                "botania:natura_pylon 2", "botania:mana_pool 2",
                "botania:manasteel_ingot 2", "botania:twig_wand 1"]
        # Opening costs 200,000 mana split over the pools; the trade itself 500.
        return _build_then_use("alfheim portal", gear,
                               "build an alfheim portal then get 1 botania:elementium_ingot",
                               "botania:elementium_ingot",
                               lambda a: [f"data merge block {a[0] - 4} {a[1]} {a[2]} {{mana:500000}}",
                                          f"data merge block {a[0] + 4} {a[1]} {a[2]} {{mana:500000}}"])(ox)

    def runic_altar(ox):
        gear = ["botania:runic_altar 1", "botania:mana_spreader 1", "botania:mana_pool 1",
                "botania:mana_powder 1", "botania:manasteel_ingot 1", "minecraft:bone_meal 1",
                "minecraft:sugar_cane 1", "minecraft:fishing_rod 1",
                "botania:livingrock 1", "botania:twig_wand 1"]
        return _build_then_use("runic altar", gear,
                               "build a runic altar then get 1 botania:rune_water",
                               "botania:rune_water",
                               lambda a: [f"data merge block {a[0] + 3} {a[1]} {a[2]} {{mana:500000}}"])(ox)

    def enchanting_apparatus(ox):
        # The wand recipe uses all eight pedestals; source is proven by the imbuement scenario.
        gear = ["ars_nouveau:arcane_core 1", "ars_nouveau:enchanting_apparatus 1",
                "ars_nouveau:arcane_pedestal 8", "ars_nouveau:source_jar 1",
                "ars_nouveau:source_gem 4", "minecraft:gold_ingot 2",
                "ars_nouveau:air_essence 1", "ars_nouveau:manipulation_essence 1",
                "ars_nouveau:blue_archwood_log 1"]
        return _build_then_use("enchanting apparatus", gear,
                               "build an enchanting apparatus then get 1 ars_nouveau:wand",
                               "ars_nouveau:wand",
                               lambda a: [f"data merge block {a[0]} {a[1]} {a[2] + 3} {{source:10000}}"])(ox)

    def imbuement_chamber(ox):
        # Air essence: source gem in the chamber, feather / wilden wing / arrow on pedestals,
        # 2,000 source from the jar two blocks south.
        gear = ["ars_nouveau:imbuement_chamber 1", "ars_nouveau:arcane_pedestal 8",
                "ars_nouveau:source_jar 1", "ars_nouveau:source_gem 1",
                "minecraft:feather 1", "ars_nouveau:wilden_wing 1", "minecraft:arrow 1"]
        return _build_then_use("imbuement chamber", gear,
                               "build an imbuement chamber then get 1 ars_nouveau:air_essence",
                               "ars_nouveau:air_essence",
                               lambda a: [f"data merge block {a[0]} {a[1]} {a[2] + 2} {{source:10000}}"])(ox)

    def blood_altar(ox):
        # Tier 3 structure, tier 3 recipe: reinforced slate in, infused slate out, 5,000 LP.
        # LP arrives as the altar's life-essence fluid, the way sacrifice would leave it.
        gear = ["bloodmagic:altar 1", "bloodmagic:blankrune 28",
                "minecraft:stone_bricks 8", "minecraft:glowstone 4",
                "bloodmagic:reinforcedslate 1"]
        lp = '{bloodAltar:{FluidName:"bloodmagic:life_essence_fluid",Amount:20000}}'
        return _build_then_use("tier 3 blood altar", gear,
                               "build a tier 3 blood altar then get 1 bloodmagic:infusedslate",
                               "bloodmagic:infusedslate",
                               lambda a: [f"data merge block {a[0]} {a[1]} {a[2]} {lp}"])(ox)

    def blood_altar_tier4(ox):
        # Tier 4 structure, tier 4 recipe: infused slate in, demonic slate out, 15,000 LP.
        # The large bloodstone caps are carried, as they must be: they come from the
        # demon-realm loop, not from anything the companion can gather here.
        gear = ["bloodmagic:altar 1", "bloodmagic:blankrune 56",
                "minecraft:stone_bricks 24", "minecraft:glowstone 4",
                "bloodmagic:largebloodstonebrick 4", "bloodmagic:infusedslate 1"]
        lp = '{bloodAltar:{FluidName:"bloodmagic:life_essence_fluid",Amount:40000}}'
        return _build_then_use("tier 4 blood altar", gear,
                               "build a tier 4 blood altar then get 1 bloodmagic:demonslate",
                               "bloodmagic:demonslate",
                               lambda a: [f"data merge block {a[0]} {a[1]} {a[2]} {lp}"],
                               refill=True)(ox)

    def blood_altar_tier5(ox):
        # Tier 5: demonic slate in, ethereal slate out, 30,000 LP. The outer corners are
        # hellforged blocks (dungeon metal), not beacons, carried like the tier 4 caps.
        gear = ["bloodmagic:altar 1", "bloodmagic:blankrune 108",
                "minecraft:stone_bricks 24", "minecraft:glowstone 4",
                "bloodmagic:largebloodstonebrick 4", "bloodmagic:dungeon_metal 4",
                "bloodmagic:demonslate 1"]
        lp = '{bloodAltar:{FluidName:"bloodmagic:life_essence_fluid",Amount:80000}}'
        # The outer ring sits four below the anchor: at the usual arena height that is
        # the bedrock layer, so this arena stands on a stone platform one block up.
        platform = lambda ox: [f"fill {ox - 4} -60 -4 {ox + 14} -60 14 minecraft:stone"]
        return _build_then_use("tier 5 blood altar", gear,
                               "build a tier 5 blood altar then get 1 bloodmagic:etherealslate",
                               "bloodmagic:etherealslate",
                               lambda a: [f"data merge block {a[0]} {a[1]} {a[2]} {lp}"],
                               cmds=platform, pos=lambda ox: (ox + 5, -59, 5),
                               refill=True)(ox)

    def mana_setup(ox):
        # No harness mana: the pool starts empty, one refuel round drop-feeds a charcoal to
        # each of the four endoflames (~1,200 mana each over 40 s), and manasteel infusion
        # (3,000 mana) is paid out of what they generate. The pool's own mana number is
        # polled as evidence: it must be seen well above zero, not just spent unseen.
        cmds = ["scoreboard objectives add ptpower dummy", "scoreboard players set MANA ptpower 0"]
        gear = ["botania:mana_pool 1", "botania:mana_spreader 1", "botania:endoflame 4",
                "minecraft:dirt 4", "minecraft:charcoal 4", "minecraft:iron_ingot 1"]
        state, poll = _stored("mana setup", (2, 0, 0), "mana", "MANA")
        def passed(y, inv, log):
            poll(log)
            ok = inv.get("botania:manasteel_ingot", 0) >= 1 and state["max"] >= 2000
            if ok:
                print(f"POWER EVIDENCE mana setup: pool mana peaked at {state['max']} "
                      f"(last seen {state['last']}), manasteel infused from it")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "build a mana setup then refuel then get 1 botania:manasteel_ingot", passed

    def source_setup(ox):
        # No harness source: an imbuement chamber stands two blocks north of where the
        # setup's jar will land (inside its two-block source reach). Eight refuel orders
        # drop-feed eight charcoal to the volcanic sourcelink (133 source each, 1,064
        # total); a source gem costs 500 of it. Evidence: the gem, and the jar seen holding
        # at least 133 generated source (one charcoal worth) — the chamber's own trickle
        # never fills the jar, so any charcoal worth in it is the sourcelink generating.
        # The peak stays low because the chamber draws source as it is made and dropped
        # charcoal can despawn at the arena tick rate before the sourcelink burns it all:
        # runs made the gem with jar peaks of 266, 133 and under 133 seen. So the pass
        # also accepts the refuel log lines as the generation evidence. No drained bound:
        # the craft overlaps generation (the chamber draws source as it is made, so the
        # jar peak and any drain reading are timing luck — a run made the gem in ~30 s
        # and still timed out on the old peak/drain thresholds), and leftover charcoal
        # refills the jar after the gem anyway.
        cmds = [f"setblock {ox + 7} -60 3 ars_nouveau:imbuement_chamber",
                "scoreboard objectives add ptpower dummy", "scoreboard players set JAR ptpower 0"]
        gear = ["ars_nouveau:source_jar 1", "ars_nouveau:volcanic_sourcelink 1",
                "minecraft:charcoal 8", "minecraft:amethyst_shard 1"]
        state, poll = _stored("source setup", (2, 0, 0), "source", "JAR")
        def passed(y, inv, log):
            poll(log)
            ok = inv.get("ars_nouveau:source_gem", 0) >= 1 and \
                (state["max"] >= 133 or "with minecraft:charcoal" in log)
            if ok:
                print(f"POWER EVIDENCE source setup: jar source peaked at {state['max']}, "
                      f"source gem imbued from generated source")
            elif inv.get("ars_nouveau:source_gem", 0) >= 1 and not state.get("reported"):
                state["reported"] = True
                print(f"POWER EVIDENCE source setup: gem made but jar peak only {state['max']} "
                      f"(last {state['last']})")
            return ok
        order = "build a source setup" + " then refuel" * 8 + " then get 1 ars_nouveau:source_gem"
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], order, passed

    def planner_source(ox):
        # No build order and no harness source: "get a source gem" alone. The planner must
        # raise the powered imbuement chamber itself (pedestals, jar, volcanic sourcelink)
        # and drop-feed it the charcoal it gathered, or the imbuement has no source to spend.
        # Evidence: the gem, the build's drop-fed charcoal log line, and the jar peak
        # when a poll catches it (generation and drain can complete between polls at the
        # arena tick rate: peaks of 464 and 332 seen, and one run under 133 with the
        # gem still made).
        cmds = ["scoreboard objectives add ptpower dummy", "scoreboard players set JAR ptpower 0"]
        gear = ["ars_nouveau:imbuement_chamber 1", "ars_nouveau:arcane_pedestal 8",
                "ars_nouveau:source_jar 1", "ars_nouveau:volcanic_sourcelink 1",
                "minecraft:charcoal 16", "minecraft:amethyst_shard 1"]
        state, poll = _stored("imbuement chamber", (0, 0, 2), "source", "JAR")
        def passed(y, inv, log):
            poll(log)
            # The drop-fed log line is the deterministic evidence (run 50729096021: gem
            # made, jar peak seen only 66 — generation and drain complete between polls).
            ok = inv.get("ars_nouveau:source_gem", 0) >= 1 and \
                (state["max"] >= 133 or "drop-fed" in log)
            if ok:
                print(f"POWER EVIDENCE planner source: jar source peaked at {state['max']}, "
                      f"source gem imbued with no build order and no harness source")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 ars_nouveau:source_gem", passed


    def planner_runic(ox):
        # No build order and no harness mana: "get a water rune" alone. The planner must
        # raise the powered runic altar itself (altar, its spreader and pool, a second
        # spreader with four endoflames firing into the pool) and drop-feed the charcoal it
        # gathered, or the rune (5,200 mana) has nothing to spend. Evidence: the rune, the
        # drop-fed log lines, and the pool peak when a poll catches it (the altar spreader
        # drains the pool as generation fills it, so the peak can stay low).
        cmds = ["scoreboard objectives add ptpower dummy", "scoreboard players set MANA ptpower 0"]
        gear = ["botania:runic_altar 1", "botania:mana_spreader 2", "botania:mana_pool 1",
                "botania:endoflame 4", "minecraft:dirt 4", "minecraft:charcoal 8",
                "botania:mana_powder 1", "botania:manasteel_ingot 1", "minecraft:bone_meal 1",
                "minecraft:sugar_cane 1", "minecraft:fishing_rod 1",
                "botania:livingrock 1", "botania:twig_wand 1"]
        state, poll = _stored("runic altar", (3, 0, 0), "mana", "MANA")
        def passed(y, inv, log):
            poll(log)
            ok = inv.get("botania:rune_water", 0) >= 1 and "drop-fed" in log
            if ok:
                print(f"POWER EVIDENCE planner runic: pool mana peaked at {state['max']}, "
                      f"water rune made from generated mana with no build order and no harness mana")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 botania:rune_water", passed

    def planner_terra(ox):
        # No build order and no harness mana or sparks: "get terrasteel" alone. The planner
        # must raise the powered plate (pool four east, generation spreader, four
        # endoflames), place a spark on the plate and one on the pool, and gather the
        # sustained fuel: terrasteel is 500,000 mana, ~417 charcoal at ~1,200 a charcoal,
        # ~104 minutes at four endoflames through one spreader (~80 mana/s delivered;
        # four flowers generate ~120 but a basic spreader bursts 160 on a ~2 s cooldown)
        # -- far beyond one scenario's wall
        # time at 20 TPS, so this proves the sustained rate honestly instead of claiming
        # the ingot: generated mana in the pool must pass the build drop-feed's whole
        # value (16 charcoal = 19,200 mana), which only refuelling from the gathered
        # carried charcoal can do, at a rate consistent with ~80 mana/s delivered.
        cmds = ["scoreboard objectives add ptpower dummy", "scoreboard players set MANA ptpower 0"]
        gear = ["botania:livingrock 5", "minecraft:lapis_block 4", "botania:terra_plate 1",
                "botania:manasteel_ingot 1", "botania:mana_diamond 1", "botania:mana_pearl 1",
                "botania:mana_pool 1", "botania:mana_spreader 1", "botania:endoflame 4",
                "minecraft:dirt 4", "minecraft:charcoal 417", "botania:spark 2"]
        state, poll = _stored("terra plate", (4, 0, 0), "mana", "MANA")
        def passed(y, inv, log):
            poll(log)
            ok = state["max"] > 19200 and log.count("spark on the") >= 2 and "drop-fed" in log \
                and "mana wait" in log
            if ok:
                print(f"POWER EVIDENCE planner terra: pool mana peaked at {state['max']} "
                      f"(past the 19,200 drop-feed value, so refuelling from gathered charcoal "
                      f"sustained generation; 500,000 mana = 417 charcoal = ~104 min at "
                      f"~80 mana/s delivered), sparks placed on plate and pool, craft waiting on the pool")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 botania:terrasteel_ingot", passed

    def planner_alfheim(ox):
        # No build order and no harness mana: "get elementium" alone. The planner must raise
        # the powered portal (frame, pylons on pools, generation lines into BOTH pylon
        # pools -- eight endoflames) and gather the sustained fuel: opening is 200,000
        # mana, ~167 charcoal, ~21 minutes at eight endoflames through two spreaders
        # (~160 mana/s delivered; east-only generation would be ~42). As with the plate this proves sustained generation
        # past the drop-feed's 19,200 mana in the two pools together, with the west pool
        # demonstrably filling, not the trade itself inside one scenario's wall time.
        cmds = ["scoreboard objectives add ptpower dummy", "scoreboard players set MANA ptpower 0",
                "scoreboard players set MANAW ptpower 0"]
        gear = ["botania:livingwood_log 8", "botania:glimmering_livingwood_log 3",
                "botania:alfheim_portal 1", "botania:natura_pylon 2", "botania:mana_pool 2",
                "botania:manasteel_ingot 2", "botania:twig_wand 1",
                "botania:mana_spreader 2", "botania:endoflame 8",
                "minecraft:dirt 8", "minecraft:charcoal 168"]
        east, poll_east = _stored("alfheim portal", (4, 0, 0), "mana", "MANA")
        west, poll_west = _stored("alfheim portal", (-4, 0, 0), "mana", "MANAW")
        def passed(y, inv, log):
            poll_east(log); poll_west(log)
            ok = east["max"] + west["max"] > 19200 and west["max"] > 2000 \
                and "drop-fed" in log and "mana wait" in log
            if ok:
                print(f"POWER EVIDENCE planner alfheim: east pool peaked at {east['max']}, "
                      f"west pool at {west['max']} (both generated into; together past the "
                      f"19,200 drop-feed value, so refuelling sustained it; 200,000 mana = "
                      f"167 charcoal = ~21 min at ~160 mana/s delivered), trade waiting on the pools")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 botania:elementium_ingot", passed

    def standing_pool(ox):
        # A mana pool standing empty, no build order: "get manasteel" alone. The planner
        # must supply the standing pool (generation line anchored on it, drop-fed charcoal)
        # instead of throwing the iron at a dry pool. Manasteel infusion is 3,000 mana;
        # evidence is the ingot, the supply build anchored on the pool, and generated mana
        # seen in the pool. No pool item is carried: the standing one is the station.
        cmds = [f"setblock {ox + 7} -60 5 botania:mana_pool",
                "scoreboard objectives add ptpower dummy", "scoreboard players set MANA ptpower 0"]
        gear = ["botania:mana_spreader 1", "botania:endoflame 4", "minecraft:dirt 4",
                "minecraft:charcoal 16", "minecraft:iron_ingot 1"]
        state = {}
        def passed(y, inv, log):
            if "anchor" not in state:
                m = re.search(r"build mana supply anchored at (-?\d+), (-?\d+), (-?\d+)", log)
                if m:
                    state["anchor"] = tuple(int(m[i]) for i in (1, 2, 3))
            if "anchor" in state:
                ax, ay, az = state["anchor"]
                _send(f"execute store result score MANA ptpower run data get block {ax} {ay} {az} mana")
                _send("scoreboard players get MANA ptpower")
                seen = [int(v) for v in re.findall(r"MANA has (\d+)", log)]
                if seen:
                    state["max"] = max(state.get("max", 0), *seen)
            ok = inv.get("botania:manasteel_ingot", 0) >= 1 and "build mana supply anchored at" in log
            if ok:
                print(f"POWER EVIDENCE standing pool: supply built on the standing empty pool, "
                      f"pool mana peaked at {state.get('max', 0)}, manasteel infused from it")
            return ok
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 botania:manasteel_ingot", passed

    def infusion_altar(ox):
        # No build order and no harness ring: "get dirt seeds" alone. The planner must
        # raise the altar, its eight pedestals and the lever from carried materials
        # (a standing altar without pedestals no longer plans as usable), then infuse.
        gear = ["mysticalagriculture:infusion_altar 1", "mysticalagriculture:infusion_pedestal 8",
                "minecraft:lever 1", "mysticalagriculture:prosperity_seed_base 1",
                "mysticalagriculture:inferium_essence 4", "minecraft:dirt 4"]
        def passed(y, inv, log):
            return inv.get("mysticalagriculture:dirt_seeds", 0) >= 1 and \
                "build infusion altar anchored at" in log
        return [], (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 mysticalagriculture:dirt_seeds", passed

    def ars_standing_empty_jar(ox):
        # Chamber, pedestals and an EMPTY jar stand; no sourcelink anywhere. The order
        # alone must place the carried volcanic sourcelink by the jar, drop-feed it
        # charcoal, wait for 500 source, then imbue — no refuel order, no harness source.
        cmds = [f"setblock {ox + 7} -60 5 ars_nouveau:imbuement_chamber",
                f"setblock {ox + 7} -60 7 ars_nouveau:source_jar"]
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                if dx or dz:
                    cmds.append(f"setblock {ox + 7 + dx} -60 {5 + dz} ars_nouveau:arcane_pedestal")
        gear = ["ars_nouveau:volcanic_sourcelink 1", "minecraft:charcoal 16",
                "minecraft:amethyst_shard 1"]
        def passed(y, inv, log):
            return inv.get("ars_nouveau:source_gem", 0) >= 1 and "ars supply:" in log
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 ars_nouveau:source_gem", passed

    def ars_source_relay(ox):
        # A filled jar stands where the relay layout's west jar lands; build order
        # gathers the wand, links jar -> relay -> jar.
        cmds = [f"setblock {ox + 7} -60 5 ars_nouveau:source_jar",
                f"data merge block {ox + 7} -60 5 {{source:10000}}"]
        gear = ["ars_nouveau:source_jar 2", "ars_nouveau:relay 1",
                "ars_nouveau:dominion_wand 1"]
        def passed(y, inv, log):
            return "source relay linked" in log and "Built the source relay." in log
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "build a source relay", passed

    def ars_scribe_table(ox):
        gear = ["ars_nouveau:scribes_table 1"]
        return [], (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "build a scribe table", \
            lambda y, inv, log: "Built the scribe's table." in log

    def blood_standing_tier_upgrade(ox):
        # Tier 2 altar stands (altar + 8 blank runes a block below); a tier 3 recipe
        # must check the tier, build the upgrade ring around the standing altar
        # gathering only the shortfall, then infuse.
        cmds = [f"setblock {ox + 9} -60 5 bloodmagic:altar"]
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                if dx or dz:
                    cmds.append(f"setblock {ox + 9 + dx} -61 {5 + dz} bloodmagic:blankrune")
        lp = '{bloodAltar:{FluidName:"bloodmagic:life_essence_fluid",Amount:20000}}'
        cmds.append(f"data merge block {ox + 9} -60 5 {lp}")
        gear = ["bloodmagic:blankrune 20", "minecraft:stone_bricks 8",
                "minecraft:glowstone 4", "bloodmagic:reinforcedslate 1"]
        def passed(y, inv, log):
            return inv.get("bloodmagic:infusedslate", 0) >= 1 and \
                "anchoring on standing bloodmagic:altar" in log
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 bloodmagic:infusedslate", passed

    def mystical_standing_altar(ox):
        # Infusion altar stands alone, no pedestals: ring it in place, then infuse.
        cmds = [f"setblock {ox + 9} -60 5 mysticalagriculture:infusion_altar"]
        gear = ["mysticalagriculture:infusion_pedestal 8", "minecraft:lever 1",
                "mysticalagriculture:prosperity_seed_base 1",
                "mysticalagriculture:inferium_essence 4", "minecraft:dirt 4"]
        def passed(y, inv, log):
            return inv.get("mysticalagriculture:dirt_seeds", 0) >= 1 and \
                "anchoring on standing mysticalagriculture:infusion_altar" in log
        return cmds, (ox + 5, -60, 5), [f"companion give {g}" for g in gear], \
            "get 1 mysticalagriculture:dirt_seeds", passed

    botania = [
        ("build a terra plate and make terrasteel on it", 300, terra_plate),
        ("build an alfheim portal and trade through it", 300, alfheim_portal),
        ("build a runic altar and make a water rune on it", 300, runic_altar),
        ("build a mana setup and infuse manasteel from generated mana", 300, mana_setup),
        ("planner builds a powered runic altar and makes a water rune from generated mana", 420, planner_runic),
        ("planner builds a powered terra plate with sparks and generates mana into its pool", 600, planner_terra),
        ("planner builds a powered alfheim portal and generates mana into both pools", 600, planner_alfheim),
        ("planner supplies a standing empty mana pool and infuses manasteel", 420, standing_pool),
    ]
    mod_scenarios["botania"] += botania
    mod_scenarios["pack"] += botania + [
        ("build an enchanting apparatus and make a wand on it", 300, enchanting_apparatus),
        ("build an imbuement chamber and imbue air essence in it", 300, imbuement_chamber),
        ("build a tier 3 blood altar and infuse a slate on it", 420, blood_altar),
        ("build a tier 4 blood altar and infuse a demonic slate on it", 600, blood_altar_tier4),
        ("build a tier 5 blood altar and infuse an ethereal slate on it", 900, blood_altar_tier5),
        ("build a source setup and imbue a source gem from generated source", 240, source_setup),
        ("planner builds a powered imbuement chamber and imbues a source gem from generated source", 300, planner_source),
        ("planner builds an infusion altar ring and infuses dirt seeds", 300, infusion_altar),
        ("ars standing empty jar is supplied and imbues a source gem", 300, ars_standing_empty_jar),
        ("build an ars source relay and link it with a dominion wand", 240, ars_source_relay),
        ("build an ars scribe table", 180, ars_scribe_table),
        ("blood standing tier 2 altar upgrades in place for a tier 3 slate", 420, blood_standing_tier_upgrade),
        ("mystical standing infusion altar is ringed in place and infuses dirt seeds", 300, mystical_standing_altar),
    ]
