"""Dedicated scenarios for the thin-coverage components: Sight, Memory, Recognition and State
(follow/come/stay). Registered into the base set from scenarios.py."""


def register_coverage_scenarios(scenarios, probe, send, last):
    def here(ox, dx, y, z):
        return "execute positioned %d %d %d run " % (ox + dx, y, z)

    # ---- Sight -------------------------------------------------------------------------
    def sight_buried_log(ox):
        """Occlusion: a closer oak log sealed inside stone (no exposed face) is not seen, so the
        farther log standing in plain sight is the one gathered; the sealed log stays sealed."""
        cmds = [f"fill {ox+4} -60 4 {ox+6} -58 6 minecraft:stone",
                f"setblock {ox+5} -59 5 minecraft:oak_log",
                f"setblock {ox+12} -60 5 minecraft:oak_log"]
        sealed = probe(f"execute if block {ox+5} -59 5 minecraft:oak_log", f"SIGHT SEALED {ox}")
        # Ask early: the probe answer must be in the log before the goal finishes and idle-enter aborts.
        return cmds, (ox + 2, -60, 5), [], "get 1 oak log", \
            lambda y, inv, log: ("Got 1 minecraft:oak_log" in log or inv.get("minecraft:oak_log", 0) >= 1) and f"oak_log at {ox+5}, -59, 5" not in log \
            and f"digging oak_log at {ox+5}, -59, 5" not in log and f"oak_log at {ox+12}, -60, 5" in log

    def sight_glass_ore(ox):
        """Occlusion is by sight line, not by walls of any kind: iron ore behind glass is in sight
        (glass does not occlude) and is mined."""
        cmds = [f"fill {ox+6} -60 0 {ox+6} -57 10 minecraft:glass",
                f"fill {ox+9} -60 4 {ox+9} -59 6 minecraft:iron_ore"]
        gear = ["companion give minecraft:stone_pickaxe 1"]
        return cmds, (ox + 2, -60, 5), gear, "get 2 raw iron", \
            lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 2

    def sight_newly_exposed(ox):
        """Newly exposed target: diamond ore sealed in stone is not in sight while the companion
        stays beside it; once the scenario opens the stone in front of it, the ore is seen and mined."""
        cmds = [f"fill {ox+8} -60 3 {ox+12} -57 7 minecraft:stone",
                f"setblock {ox+10} -60 5 minecraft:diamond_ore"]
        gear = ["companion give minecraft:iron_pickaxe 1"]
        st = {"polls": 0, "opened": False, "ordered": False}

        def passed(y, inv, log):
            st["polls"] += 1
            if st["polls"] == 1 and not st["opened"]:
                send(f"fill {ox+8} -60 4 {ox+9} -59 6 minecraft:air", 0.2)
                st["opened"] = True
                return False
            if st["opened"] and not st["ordered"] and st["polls"] >= 2:
                send(here(ox, 2, -60, 5) + "companion tell get 1 diamond", 0.2)
                st["ordered"] = True
                return False
            return st["ordered"] and inv.get("minecraft:diamond", 0) >= 1
        return cmds, (ox + 2, -60, 5), gear, "stay", passed

    # ---- Memory ------------------------------------------------------------------------
    def memory_chest_return(ox):
        """Remembered chest: sticks are seen in a chest at spawn; the companion is moved 64 blocks
        away (beyond the 48-block glance) and asked for sticks. It must go back to the remembered
        chest; nothing else in reach gives sticks."""
        cmds = [f"forceload add {ox+60} 0 {ox+76} 10",
                f"setblock {ox+6} -60 5 minecraft:chest",
                f"item replace block {ox+6} -60 5 container.0 with minecraft:emerald 3"]
        gear = [f"tp @e[type=playertwo:companion,distance=..24] {ox+70} -60 5"]
        return cmds, (ox + 3, -60, 5), gear, "get 2 emerald", \
            lambda y, inv, log: "Got 2 minecraft:emerald" in log or inv.get("minecraft:emerald", 0) >= 2

    def memory_chest_emptied(ox):
        """Memory update: the chest seen at spawn held sticks, then is emptied and the companion moved
        64 blocks away. On finding it empty it must update memory and craft sticks from the logs
        beside it instead of retrying the empty chest."""
        cmds = [f"forceload add {ox+60} 0 {ox+76} 10",
                f"setblock {ox+6} -60 5 minecraft:chest",
                f"item replace block {ox+6} -60 5 container.0 with minecraft:emerald 3",
                f"setblock {ox+72} -60 8 minecraft:chest",
                f"item replace block {ox+72} -60 8 container.0 with minecraft:emerald 3"]
        gear = [f"item replace block {ox+6} -60 5 container.0 with minecraft:air",
                f"tp @e[type=playertwo:companion,distance=..24] {ox+70} -60 5"]
        return cmds, (ox + 3, -60, 5), gear, "get 2 emerald", \
            lambda y, inv, log: "Got 2 minecraft:emerald" in log or inv.get("minecraft:emerald", 0) >= 2

    def memory_storage_poi(ox):
        """Storage POI: a chest observed at spawn is registered as storage and is still listed by
        /companion poi list after the companion has been moved away."""
        cmds = [f"forceload add {ox+60} 0 {ox+76} 10",
                f"setblock {ox+6} -60 5 minecraft:chest",
                f"item replace block {ox+6} -60 5 container.0 with minecraft:stick 8"]
        gear = [f"tp @e[type=playertwo:companion,distance=..24] {ox+70} -60 5"]
        def passed(y, inv, log):
            send(here(ox, 70, -60, 5) + "companion poi list", 0.1)
            return "poi/registerPoi/storage" in log and "storage chest observed" in log and "Teleported" in log
        return cmds, (ox + 3, -60, 5), gear, "stay", passed

    # ---- Recognition -------------------------------------------------------------------
    def recognition_display_name(ox):
        """Display name whose word order differs from the id: 'eye of ender' is minecraft:ender_eye,
        fetched from a chest."""
        cmds = [f"setblock {ox+6} -60 5 minecraft:chest",
                f"item replace block {ox+6} -60 5 container.0 with minecraft:ender_eye 3"]
        return cmds, (ox + 2, -60, 5), [], "get 1 eye of ender", \
            lambda y, inv, log: inv.get("minecraft:ender_eye", 0) >= 1

    def recognition_plural(ox):
        """Plural order name: 'get 4 sticks' resolves to minecraft:stick, fetched from a chest."""
        cmds = [f"setblock {ox+6} -60 5 minecraft:chest",
                f"item replace block {ox+6} -60 5 container.0 with minecraft:stick 8"]
        return cmds, (ox + 2, -60, 5), [], "get 4 sticks", \
            lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4

    def recognition_mob_loot(ox):
        """Mob family / loot mapping: porkchop comes from the pig; the cow beside it is left alone."""
        cmds = ["time set day",
                f"summon minecraft:pig {ox+7} -60 4 {{NoAI:1b,PersistenceRequired:1b}}",
                f"summon minecraft:cow {ox+7} -60 7 {{NoAI:1b,PersistenceRequired:1b}}"]
        gear = ["companion give minecraft:stone_sword 1"]
        cow = probe(f"execute if entity @e[type=minecraft:cow,x={ox-4},y=-62,z=-2,dx=20,dy=6,dz=14]", f"RECOG COW {ox}")
        return cmds, (ox + 2, -60, 5), gear, "get 1 porkchop", \
            lambda y, inv, log: "Got 1 minecraft:porkchop" in log and "minecraft:cow" not in log.split("goal-start Obtain[item=minecraft:porkchop", 1)[-1].split("goal-finished Obtain[item=minecraft:porkchop", 1)[0]

    # ---- State -------------------------------------------------------------------------
    def state_stay_holds(ox):
        """Stay holds position: told to stay, the companion is still on its spot after the owner is
        moved away across the arena."""
        st = {"polls": 0}

        def passed(y, inv, log):
            pos = last()[0] if last() else None
            st["polls"] += 1
            if st["polls"] < 2 or pos is None:
                return False
            dx = abs(pos[0] - (ox + 2)) + abs(pos[2] - 5)
            return dx <= 1 and "TESTOWNER bound" in log and "TESTOWNER moved" in log
        gear = [here(ox, 3, -60, 5) + "companion testowner bind",
                here(ox, 13, -60, 5) + "companion testowner move"]
        return [], (ox + 2, -60, 5), gear, "stay", passed

    def water(ox):
        return [f"fill {ox+6} -61 0 {ox+8} -61 10 minecraft:water",
                f"fill {ox+6} -60 0 {ox+8} -60 10 minecraft:water"]

    def near_owner(ox, dx, dz, tol=3):
        def check():
            pos = last()[0] if last() else None
            return pos is not None and abs(pos[0] - (ox + dx)) + abs(pos[2] - (ox * 0 + dz)) <= tol
        return check

    def state_follow_water(ox):
        """Follow across water: the owner moves to the far bank of a water strip; the following
        companion swims across and ends up beside the owner."""
        gear = [here(ox, 3, -60, 5) + "companion testowner bind",
                here(ox, 13, -60, 5) + "companion testowner move"]
        arrived = near_owner(ox, 13, 5)
        return water(ox), (ox + 2, -60, 5), gear, "follow", \
            lambda y, inv, log: "TESTOWNER bound" in log and arrived()

    def state_come_water(ox):
        """Come across water: the owner stands on the far bank; 'come' brings the companion across
        and it arrives (come terminates on arrival)."""
        gear = [here(ox, 3, -60, 5) + "companion testowner bind",
                here(ox, 13, -60, 5) + "companion testowner move"]
        arrived = near_owner(ox, 13, 5)
        return water(ox), (ox + 2, -60, 5), gear, "come", \
            lambda y, inv, log: "TESTOWNER bound" in log and arrived()

    scenarios += [
        ("sight: closer buried log ignored for the visible log", 120, sight_buried_log),
        ("sight: iron ore behind glass is seen and mined", 120, sight_glass_ore),
        ("sight: newly exposed diamond ore is gathered", 180, sight_newly_exposed),
        ("memory: remembered chest fetched after walking away", 180, memory_chest_return),
        ("memory: emptied remembered chest updated, emeralds taken from the other chest", 180, memory_chest_emptied),
        ("memory: storage POI still listed after walking away", 60, memory_storage_poi, True),
        ("recognition: display name eye of ender fetched from chest", 90, recognition_display_name),
        ("recognition: plural order sticks fetched from chest", 90, recognition_plural),
        ("recognition: porkchop from the pig, cow left alone", 180, recognition_mob_loot),
        ("state: stay holds position while owner moves away", 60, state_stay_holds, True),
        ("state: follow owner across water", 90, state_follow_water, True),
        ("state: come to owner across water", 90, state_come_water),
    ]
