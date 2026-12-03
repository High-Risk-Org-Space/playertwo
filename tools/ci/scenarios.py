#!/usr/bin/env python3
"""Targeted in-game scenarios on a superflat world: each builds a small arena, spawns a companion in it and checks one behaviour.
Pass/fail and time-to-pass double as benchmarks.   usage: scenarios.py <gradle-module> [gradle flags...]"""
import os, re, subprocess, sys, threading, time, pathlib

MOD, FLAGS = sys.argv[1], sys.argv[2:]
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / MOD / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text("level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=peaceful\ngenerate-structures=false\nserver-port=" + os.environ.get("MC_PORT", "25565") + "\n")

lines = []
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", *FLAGS, f":{MOD}:runServer"],
                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
def pump():
    with open(OUT / f"scenarios-{MOD}{os.environ.get('SCENARIO_SET', '')}.log", "w") as f:
        for line in proc.stdout:
            lines.append(line); f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.5):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def wait_for(pattern, secs, start=0):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in lines[start:]): return True
        time.sleep(1)
    return False

def status(pos):
    """The companion nearest this arena: strays from earlier scenarios may still be alive in chunks that weren't ticking."""
    send("time query gametime", 0)  # for tps.py
    mark = len(lines); send("companion status", 1.5)
    found = []
    for l in lines[mark:]:
        m = re.search(r"@ (-?\d+), (-?\d+), (-?\d+) goal=.*? inv=\{([^}]*)\}", l)
        if m:
            inv = dict((k, int(v)) for k, v in (p.split("=") for p in m[4].split(", ") if p))
            found.append(((int(m[1]) - pos[0]) ** 2 + (int(m[3]) - pos[2]) ** 2, int(m[2]), inv))
    if not found: return None, {}
    _, y, inv = min(found, key=lambda f: f[0])
    return y, inv

# Each arena starts at x=ox. Flat ground: the top block is y=-61, so a companion on it stands at y=-60.
def shaft(ox, blocks):
    cmds = [f"fill {ox} -60 0 {ox+10} -53 10 minecraft:dirt", f"fill {ox+5} -59 5 {ox+5} -53 5 minecraft:air"]
    gear = ["companion give minecraft:dirt 12"] if blocks else []
    return cmds, (ox + 5, -59, 5), gear, "get 1 oak log", lambda y, inv, log: y is not None and y >= -52

def tree(ox):
    cmds = [f"fill {ox+4} -55 4 {ox+6} -53 6 minecraft:oak_leaves[persistent=true]", f"fill {ox+5} -60 5 {ox+5} -54 5 minecraft:oak_log"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:dirt 12"], "get 7 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 7

def stone(ox):
    cmds = [f"fill {ox} -60 0 {ox+12} -55 12 minecraft:stone", f"fill {ox} -54 0 {ox+12} -53 12 minecraft:dirt"]
    return cmds, (ox + 6, -52, 6), ["companion give minecraft:wooden_pickaxe 1"], "get 8 cobblestone", lambda y, inv, log: inv.get("minecraft:cobblestone", 0) >= 8

def iron(ox):
    cmds = [f"fill {ox+7} -60 4 {ox+7} -59 6 minecraft:iron_ore"]
    gear = ["companion give minecraft:stone_pickaxe 1", "companion give minecraft:cobblestone 8", "companion give minecraft:coal 2",
            "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 iron ingot", lambda y, inv, log: inv.get("minecraft:iron_ingot", 0) >= 1

def tree_bare(ox):
    cmds, pos, gear, order, passed = tree(ox)
    return cmds, pos, [], order, passed

def early_tool(ox):
    return [], (ox + 5, -60, 5), ["companion give minecraft:oak_log 4"], "follow", lambda y, inv, log: inv.get("minecraft:wooden_pickaxe", 0) >= 1

def standing_table(ox):
    cmds = [f"setblock {ox+8} -60 5 minecraft:crafting_table"]
    gear = ["companion give minecraft:oak_planks 3", "companion give minecraft:stick 2"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 wooden pickaxe", lambda y, inv, log: inv.get("minecraft:wooden_pickaxe", 0) >= 1 and not inv.get("minecraft:crafting_table")

def floating_tree(ox):
    cmds, pos, gear, order, _ = tree(ox)
    cmds = cmds + [f"fill {ox+5} -60 5 {ox+5} -58 5 minecraft:air"]  # bottom three logs knocked out
    return cmds, pos, [], "get 4 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 4

def dirt_stack(ox):
    return [], (ox + 5, -60, 5), [], "get 64 dirt", lambda y, inv, log: inv.get("minecraft:dirt", 0) >= 64

def flatten(ox):
    cmds = [f"fill {ox+3} -60 3 {ox+7} -59 7 minecraft:dirt", f"setblock {ox+5} -58 5 minecraft:oak_planks"]
    gear = [f"companion flatten {ox+5} -61 5"]
    return cmds, (ox + 1, -60, 5), gear, None, lambda y, inv, log: "Flattened." in log

def unload(ox):
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:cobblestone 100", "companion give minecraft:oak_log 10"], "unload", lambda y, inv, log: "Unloaded." in log

SCENARIOS = [("craft a pickaxe from starting logs", 90, early_tool),
             ("use a crafting table already standing", 90, standing_table),
             ("climb out of a shaft with blocks", 150, lambda ox: shaft(ox, True)),
             ("dig out of a shaft empty-handed", 240, lambda ox: shaft(ox, False)),
             ("fell a 7-log tree", 240, tree),
             ("fell a 7-log tree carrying no blocks", 300, tree_bare),
             ("dig down to 8 cobblestone", 270, stone),
             ("mine ore and smelt an iron ingot", 360, iron),
             ("unload into a chest", 150, unload),
             ("take down a tree with its bottom knocked out", 240, floating_tree),
             ("dig 64 dirt", 300, dirt_stack),
             ("flatten an area to a marked block", 300, flatten)]

# Third-party mods (see mods_test.sh): one end-to-end check per way of working a recipe. Creative power sources stand in for a player's setup.
def make(blocks, gear, want):
    def build(ox):
        cmds = [f"setblock {ox+5} {y} 5 {b}" for y, b in blocks]
        return cmds, (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get 1 {want}", lambda y, inv, log: inv.get(want, 0) >= 1
    return build

MOD_SCENARIOS = {
    "create": [("mill wheat in a driven millstone", 120, make([(-60, "create:creative_motor[facing=up]"), (-59, "create:millstone")], ["minecraft:wheat 4"], "create:wheat_flour")),
               ("polish rose quartz with sandpaper", 90, make([], ["create:sand_paper 1", "create:rose_quartz 1"], "create:polished_rose_quartz")),
               ("apply andesite alloy to a stripped log", 90, make([], ["minecraft:stripped_oak_log 1", "create:andesite_alloy 1"], "create:andesite_casing"))],
    "botania": [("turn stone into livingrock beside a pure daisy", 300, make([(-60, "botania:pure_daisy")], ["minecraft:stone 1"], "botania:livingrock")),
               ("infuse iron in a filled mana pool", 120, make([(-60, "botania:mana_pool{mana:500000}")], ["minecraft:iron_ingot 1"], "botania:manasteel_ingot"))],
    "techreborn": [("refuel a solid fuel generator", 90, lambda ox: ([f"setblock {ox+5} -60 5 techreborn:solid_fuel_generator"], (ox + 2, -60, 5), ["companion give minecraft:coal 4"], "refuel", lambda y, inv, log: "Refuelled." in log)),
                   ("alloy bronze in an iron alloy furnace", 180, make([(-60, "techreborn:iron_alloy_furnace")], ["minecraft:copper_ingot 3", "techreborn:tin_ingot 1", "minecraft:coal 4"], "techreborn:bronze_ingot")),
                   ("compress iron in a powered compressor", 180, make([(-60, "techreborn:compressor"), (-59, "techreborn:creative_solar_panel")], ["minecraft:iron_ingot 1"], "techreborn:iron_plate"))],
}
SUFFIX = os.environ.get("SCENARIO_SET", "")
if SUFFIX: SCENARIOS = MOD_SCENARIOS[SUFFIX]

def wait_generated(xs, zs):
    """Block until the forceloaded chunks exist, so world generation never counts against a time limit."""
    cmd = "execute " + " ".join(f"if loaded {x} -60 {z}" for x in xs for z in zs) + " run say WORLD READY"
    mark, end = len(lines), time.time() + 900
    while time.time() < end and proc.poll() is None:
        send(cmd, 2)
        if any("WORLD READY" in l for l in lines[mark:]): return
    print("world still not generated after 900 s", flush=True)

results = []
try:
    if not wait_for(r"Done \(", 1500): sys.exit("server never started")
    for c in ("gamerule doDaylightCycle false", "gamerule doMobSpawning false", "companion debug on"): send(c)
    for i, (name, limit, build) in enumerate(SCENARIOS):
        ox = i * 64
        cmds, pos, gear, order, passed = build(ox)
        send("kill @e[type=playertwo:companion]", 2); send(f"forceload add {ox-16} -16 {ox+31} 31", 1)
        wait_generated((ox - 16, ox, ox + 16, ox + 31), (-16, 0, 16, 31))
        for c in cmds: send(c)
        mark = len(lines)
        here = "execute positioned %d %d %d run " % pos  # companion commands act on the one nearest this arena
        send(here + "companion spawn", 0.2)
        send(here + "companion tell stay")  # or idle chores walk it out of the arena before the order arrives
        for c in gear: send(here + c)
        if order: send(here + "companion tell " + order)
        t0, ok, y, inv = time.time(), False, None, {}
        while time.time() - t0 < limit and proc.poll() is None and not ok:
            time.sleep(3)
            y, inv = status(pos)
            ok = passed(y, inv, "".join(lines[mark:]))
        results.append((name, ok, int(time.time() - t0), limit, f"y={y} inv={inv}"))
        print("SCENARIO", name, "PASS" if ok else "FAIL", results[-1][2], "s", flush=True)
    send("stop")
    proc.wait(timeout=120)
finally:
    if proc.poll() is None: proc.kill()
    table = [f"### {MOD}", "", "| scenario | result | seconds | limit | end state |", "|---|---|---|---|---|"]
    table += [f"| {n} | {'pass' if ok else 'FAIL'} | {s} | {l} | {'' if ok else st} |" for n, ok, s, l, st in results]
    text = "\n".join(table) + "\n"
    (OUT / f"scenarios-{MOD}{SUFFIX}.md").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(text)
    print(text)
sys.exit(0 if len(results) == len(SCENARIOS) and all(r[1] for r in results) else 1)
