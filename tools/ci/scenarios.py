#!/usr/bin/env python3
"""Targeted in-game scenarios on a superflat world: each builds a small arena, spawns a companion in it and checks one behaviour.
Pass/fail and time-to-pass double as benchmarks.   usage: scenarios.py <gradle-module> [gradle flags...]"""
import pathlib as _pathlib, sys as _sys
_sys.path.insert(0, str(_pathlib.Path(__file__).parent))
from dump_format import clean_section, collapse, meaningful_debug
from stall import StallDetector, GoalFailureDetector, scenario_allow_idle, chain_link_count
import os, random, re, subprocess, sys, threading, time, pathlib

from harness_parallel import (parse_args, tick_budget, wall_safety, plot_origin, instance_layout, global_reason,
                              MAX_PROGRESS_TICK_FACTOR,
                               isolate_log, status_name_near, partition_instances, benchmark_record, write_benchmark,
                               git_sha, PLOT_SPACING)
INSTANCES, COMPANIONS, BENCH_OUT, _ARGV = parse_args(sys.argv[1:])
MOD, FLAGS = _ARGV[0], _ARGV[1:]
SERVER_DIR = os.environ.get("SERVER_DIR")  # an installed production server (mods already in place) instead of a Gradle dev run
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
INST_INDEX = int(os.environ.get("P2_INSTANCE_INDEX", "0"))
INST_COUNT = int(os.environ.get("P2_INSTANCE_COUNT", "1"))
LAYOUT = instance_layout(INST_INDEX, str(ROOT), MOD)
if INST_COUNT > 1 and not SERVER_DIR:
    os.environ["MC_PORT"] = str(LAYOUT["port"])
RUN = pathlib.Path(SERVER_DIR) if SERVER_DIR else pathlib.Path(LAYOUT["run_dir"]); RUN.mkdir(parents=True, exist_ok=True)
LOG_TAG = ("-" + LAYOUT["tag"]) if INST_COUNT > 1 else ""
RUN_STARTED = time.time()
STARTED_AT = time.strftime("%Y-%m-%dT%H:%M:%S%z")

def orchestrate():
    """--instances N: N headless servers on this VM, each with its own run dir, ports and log, each running
    its share of the scenarios (and --companions-per-instance of them at once)."""
    import json
    kids = []
    for k in range(INSTANCES):
        lay = instance_layout(k, str(ROOT), MOD)
        env = dict(os.environ, P2_INSTANCE_INDEX=str(k), P2_INSTANCE_COUNT=str(INSTANCES), MC_PORT=str(lay["port"]))
        cmd = [sys.executable, os.path.abspath(__file__), MOD, *FLAGS, "--companions-per-instance", str(COMPANIONS)]
        if BENCH_OUT: cmd += ["--benchmark-out", BENCH_OUT]
        kids.append(subprocess.Popen(cmd, env=env))
    codes = [k.wait() for k in kids]
    merged, benches = [], []
    for k in range(INSTANCES):
        tag = instance_layout(k, str(ROOT), MOD)["tag"]
        bp = OUT / ("benchmark-%s-%s%s.json" % (MOD, os.environ.get("SCENARIO_SET", ""), tag))
        if bp.exists(): benches.append(json.loads(bp.read_text()))
        rp = OUT / ("results-%s-%s%s.json" % (MOD, os.environ.get("SCENARIO_SET", ""), tag))
        if rp.exists(): merged += json.loads(rp.read_text())
    wall = time.time() - RUN_STARTED
    span = max([b.get("server_ticks_span") or 0 for b in benches] or [0])
    b = benchmark_record(merged, module=MOD, scenario_set=os.environ.get("SCENARIO_SET", ""), instances=INSTANCES,
                         companions=COMPANIONS, wall_seconds=wall, sha=git_sha(ROOT),
                         tick_mode=(benches[0]["tick_mode"] if benches else "?"), started_at=STARTED_AT)
    b["server_ticks_span"] = span
    b["effective_tps"] = round(span / wall, 2) if wall and span else None
    b["per_instance"] = [{k: v for k, v in x.items() if k != "scenarios"} for x in benches]
    md = write_benchmark(b, BENCH_OUT or str(OUT / "benchmark.json"), history=str(OUT / "benchmark-history.jsonl"))
    print(md)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f: f.write(md + "\n")
    ok = all(c == 0 for c in codes) and merged and all(r["ok"] for r in merged)
    sys.exit(0 if ok else 1)

if INSTANCES > 1 and INST_COUNT == 1:
    orchestrate()
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text("level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\ngenerate-structures=false\nmax-tick-time=-1\nserver-port=" + os.environ.get("MC_PORT", "25565") + "\n"
                                      + ("enable-rcon=true\nrcon.port=%d\nrcon.password=playertwo-test\n" % LAYOUT["rcon_port"] if INST_COUNT > 1 else ""))

# Declared locator item for find-compass scenarios: vanilla compass stands in
# for Nature's Compass (adapter data, same mechanism any locator mod uses).
_pack = RUN / "world" / "datapacks" / "locator"; (_pack / "data" / "pt" / "playertwo_adapters").mkdir(parents=True, exist_ok=True)
(_pack / "pack.mcmeta").write_text('{"pack":{"pack_format":48,"description":"locator"}}')
(_pack / "data" / "pt" / "playertwo_adapters" / "locator.json").write_text(
    '{"mod":"pt","locators":{"minecraft:compass":"biome"}}')

if os.environ.get("SCENARIO_SET") == "polymorph":  # two things out of one input, for the station to be told which
    pack = RUN / "world" / "datapacks" / "conflict"; (pack / "data" / "pt" / "recipe").mkdir(parents=True)
    (pack / "pack.mcmeta").write_text('{"pack":{"pack_format":48,"description":"conflicting recipes"}}')
    (pack / "data" / "pt" / "recipe" / "brick_from_cobblestone.json").write_text(
        '{"type":"minecraft:smelting","ingredient":{"item":"minecraft:cobblestone"},"result":{"id":"minecraft:brick"},"experience":0.1,"cookingtime":200}')

lines = []
# 1.20.1 has no vanilla /tick rate: the test-only /p2tick hook is enabled by system property for test servers only.
SPRINT_ENV = dict(os.environ)
if True:  # test servers only: enables /p2tick (1.20.1) and /companion dismissnearest (parallel plots)
    SPRINT_ENV["PLAYERTWO_TEST_TICK_SPRINT"] = "true"
    SPRINT_ENV["JAVA_TOOL_OPTIONS"] = (os.environ.get("JAVA_TOOL_OPTIONS", "") + " -Dplayertwo.test.tickSprint=true").strip()
GRADLE_FLAGS = list(FLAGS)
if INST_COUNT > 1 and not SERVER_DIR:
    GRADLE_FLAGS.append("-Dplayertwo.testRunDir=" + str(RUN))
proc = subprocess.Popen(["bash", "run.sh", "nogui"] if SERVER_DIR else ["sh", "./gradlew", "--no-daemon", "--console=plain", *GRADLE_FLAGS, f":{MOD}:runServer"],
                        cwd=RUN if SERVER_DIR else ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace", env=SPRINT_ENV)
def pump():
    with open(OUT / f"scenarios-{MOD}{os.environ.get('SCENARIO_SET', '')}{LOG_TAG}.log", "w") as f:
        for line in proc.stdout:
            lines.append(line); f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

SEND_LOCK = threading.RLock()
SETUP_LOCK = threading.RLock()  # parallel plots: one arena setup (clear, build, spawn, stay, gear, order) at a time
class ServerExitedError(RuntimeError):
    """Raised when the Minecraft server exits unexpectedly while sending a console command."""

def server_exit_summary(tail_lines=25):
    code = proc.poll()
    tail = "".join(lines[-tail_lines:]).rstrip()
    return f"exit_code={code}\nserver output tail (last {min(len(lines), tail_lines)} lines):\n{tail}"

def send(cmd, pause=0.5):
    with SEND_LOCK:
        code = proc.poll()
        if code is not None:
            raise ServerExitedError(f"server exited with code {code} before command {cmd!r}")
        try:
            proc.stdin.write(cmd + "\n"); proc.stdin.flush()
        except (BrokenPipeError, OSError) as e:
            time.sleep(0.2)
            raise ServerExitedError(f"server pipe closed ({e}) sending {cmd!r}; exit_code={proc.poll()}") from e
    if pause:
        time.sleep(pause)

LEGACY_1201 = "1.20.1" in MOD
def set_tick_rate(rate):
    """Unlimited TPS on every loader: vanilla /tick rate on 1.21.1+, the test-only /p2tick hook on 1.20.1."""
    if LEGACY_1201:
        send("p2tick " + ("normal" if str(rate) == "20" else "sprint"), 0.2)
    else:
        send("tick rate " + str(rate), 0.2)

def wait_for(pattern, secs, start=0):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in lines[start:]): return True
        time.sleep(1)
    return False

class _PerScenario(threading.local):
    gametime = None
    last = None
    time_fresh = False  # did the latest status() see its own "time query gametime" reply?
_STATE = _PerScenario()
class _Slot:
    """Per-scenario-thread view of a shared slot (concurrent scenarios must not overwrite each other)."""
    def __init__(self, attr): self.attr = attr
    def __getitem__(self, i): return getattr(_STATE, self.attr)
    def __setitem__(self, i, v): setattr(_STATE, self.attr, v)
GAMETIME = _Slot("gametime")
LAST = _Slot("last")  # (xyz, goal) of nearest companion, for stall signature
TIME_FRESH = _Slot("time_fresh")
PROBE_SEQ = [0]  # sequence for probe end markers
PROBE_REPLY_WAIT = 15.0  # bounded wait for a probe reply when the server thread lags
FINAL_PROOF_POLLS = 12  # probe proofs need one poll per probed cell
CAP_GRACE_POLLS = 2  # extra proof polls after the game-tick cap is crossed
STATUS_REPLY_WAIT = 1.5  # normal wait for the time + status replies
LATE_REPLY_WAIT = 15.0  # extra bounded wait when the server thread lags behind the console
def status(pos, dimension=None, plot_radius=None, name=None):
    """The companion for this arena: match by exact companion name once known, else nearest within plot_radius."""
    mark = len(lines)  # before the time query, so a fast reply is never missed (stale g0 = bogus game-tick counts)
    send("time query gametime", 0)  # caps/stall judged in game ticks, wall is CI safety only
    send((f"execute in {dimension} run " if dimension else "") + "companion status", 0 if TARGET_RATE else 1.5)
    if TARGET_RATE:
        # wait for the reply itself (up to 1.5 s) instead of a fixed 1.5 s pause
        end = time.time() + STATUS_REPLY_WAIT
        while time.time() < end and proc.poll() is None:
            seen_now = lines[mark:]
            # debug lines also contain " goal=": wait for the status reply itself and the time reply
            if (any(" @ " in l and " goal=" in l or "No companions" in l for l in seen_now)
                    and any("The time is " in l for l in seen_now)): break
            time.sleep(0.02)
        time.sleep(0.05)
    # Console commands can lag seconds behind at unlimited TPS ("Can't keep up": 2-8 s seen on
    # CI). A reply that lands after the wait above must not be lost: keep waiting (bounded) for
    # this query's own time reply, otherwise GAMETIME keeps the previous scenario's value and the
    # next scenario starts with a stale g0 (bogus game-tick cap on its first poll).
    end = time.time() + LATE_REPLY_WAIT
    while (TARGET_RATE and time.time() < end and proc.poll() is None
           and not any("The time is " in l for l in lines[mark:])):
        time.sleep(0.02)
    TIME_FRESH[0] = False
    found = []
    for l in lines[mark:]:
        gm = re.search(r"The time is (\d+)", l)
        if gm:
            GAMETIME[0] = int(gm[1]); TIME_FRESH[0] = True
        m = re.search(r"(Player (?:Two|\d+)) @ (-?\d+), (-?\d+), (-?\d+) goal=(.*?) inv=\{([^}]*)\}", l)
        if m:
            inv = dict((k, int(v)) for k, v in (p.split("=") for p in m[6].split(", ") if p))
            found.append(((int(m[2]) - pos[0]) ** 2 + (int(m[4]) - pos[2]) ** 2, int(m[3]), inv,
                          (int(m[2]), int(m[3]), int(m[4])), m[5], m[1]))
    if name is not None:
        found = [f for f in found if f[5] == name]
    elif plot_radius is not None:
        found = [f for f in found if f[0] <= plot_radius * plot_radius]
    if not found: return None, {}
    _, y, inv, xyz, goal, _ = min(found, key=lambda f: f[0])
    LAST[0] = (xyz, goal)
    return y, inv

dumps = []
def failure_dump(name, limit, secs, pos, order, mark, plot_radius=None):
    """Evidence for a failed/timed-out scenario, captured before the next arena kills the companion:
    position/goal/inventory (status, every dimension), the companion's own "why" (goal, current plan
    step, what comes next, the trouble), the bounded in-game failure dump (final state, block
    map, last few snapshots, movement waypoints, decision/action timeline), and this scenario's
    meaningful plan/step/problem debug lines. Printed, appended to the summary, saved in ci-out/.
    The full raw log remains in the artifact."""
    import os as _os
    out = [f"FAILURE DUMP: {name} ({secs}s of {limit}s limit, order={order!r}, arena={pos}, server={'alive' if proc.poll() is None else f'EXITED(code={proc.returncode})'})",
           f"inputs: module={_os.environ.get('MODULE', '?')} set={_os.environ.get('SCENARIO_SET', '?')} seed={_os.environ.get('SEED', 'flat-arena')} "
           f"sha={_os.environ.get('GITHUB_SHA', '?')} run={_os.environ.get('GITHUB_RUN_ID', '?')} difficulty=easy level=flat tick=unlimited"]
    nearest = None  # (dist2, dim, x, y, z)
    if proc.poll() is None:
        for dim in ("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"):
            m0 = len(lines)
            try: send(f"execute in {dim} run companion status", 0.8)
            except (ServerExitedError, BrokenPipeError, OSError): break
            seg = [l.rstrip() for l in lines[m0:] if " goal=" in l or "No companions" in l]
            out += [f"status[{dim}]:"] + (seg[-6:] or ["  (no reply)"])
            for l in seg:
                mm = re.search(r"@ (-?\d+), (-?\d+), (-?\d+) goal=", l)
                if mm:
                    d = (int(mm[1]) - pos[0]) ** 2 + (int(mm[3]) - pos[2]) ** 2
                    if plot_radius is not None and d > plot_radius * plot_radius:
                        continue
                    if nearest is None or d < nearest[0]: nearest = (d, dim, int(mm[1]), int(mm[2]), int(mm[3]))
        dim, x, y, z = (nearest[1], nearest[2], nearest[3], nearest[4]) if nearest else ("minecraft:overworld", *pos)
        out.append(f"nearest companion: {'none in any dimension' if nearest is None else f'{x}, {y}, {z} in {dim} ({int(nearest[0] ** 0.5)} blocks from arena)'}")
        for label, cmd in (("why (goal, plan step, next, trouble)", f"execute in {dim} positioned {x} {y} {z} run companion tell why"),
                           ("failure dump (state/plan context/inventory/tools/POIs/directions/block map/"
                            "last snapshots/movement timeline/decisions)",
                            f"execute in {dim} positioned {x} {y} {z} run companion debug dump")):
            m0 = len(lines)
            try: send(cmd, 1.0)
            except (ServerExitedError, BrokenPipeError, OSError): break
            seg = [l.rstrip() for l in lines[m0:] if "The time is" not in l]
            out += [f"{label}:"] + (clean_section(seg) or ["  (no reply)"])
    else:
        out.append(server_exit_summary())
    keys = ("goal ", "plan for", "step ", "problem:", "instinct", "STUCK", "diag died", "farming", "farmed",
            "breaking off", "healed", "no reachable", "portal", "dragon", "scaffold", "lost track", "sacrifice", "smeltery fuel", "campfire", "ejected", "snapshot pos", "refuel", "if-wait", "if facing", "build ", "pipe configured", "ore laser", "be fields", "put into", "component")
    recent, recent_total = meaningful_debug(lines[mark:], keys, limit=40)
    out += [f"meaningful debug lines for this scenario (last {len(recent)} distinct of {recent_total}, repeats collapsed):"] + recent
    dragon_log = [l.rstrip()[:400] for l in lines[mark:] if any(k in l for k in ("dragon:", "The dragon", "I couldn't", "exit portal is open"))]
    if dragon_log:
        dragon_log = collapse(dragon_log, 20)
        out += [f"dragon lines for this scenario (last {len(dragon_log)} distinct, repeats collapsed):"] + dragon_log
    text = "\n".join(out) + "\n"
    dumps.append(text)
    slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")[:80]
    (OUT / f"failure-{slug}.txt").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f: f.write("\n```\n" + text + "```\n")
    print(text, flush=True)

# Each arena starts at x=ox. Flat ground: the top block is y=-61, so a companion on it stands at y=-60.
def shaft(ox, blocks):
    # Surface oak log on the rim (diagonal from the shaft, off all cardinal staircase lines)
    # serves as the follow-up surface goal; "then stay" prevents post-goal idle chores from
    # walking off the dirt platform before the live position poll.
    cmds = [f"fill {ox} -60 0 {ox+10} -53 10 minecraft:dirt",
            f"fill {ox+5} -59 5 {ox+5} -53 5 minecraft:air",
            f"setblock {ox+8} -52 8 minecraft:oak_log"]
    gear = ["companion give minecraft:dirt 12"] if blocks else []
    def passed(y, inv, log):
        return y is not None and y >= -52 and inv.get("minecraft:oak_log", 0) >= 1
    return cmds, (ox + 5, -59, 5), gear, "get 1 oak log then stay", passed

def tree(ox):
    cmds = [f"fill {ox+4} -55 4 {ox+6} -53 6 minecraft:oak_leaves[persistent=true]", f"fill {ox+5} -60 5 {ox+5} -54 5 minecraft:oak_log"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:dirt 12"], "get 7 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 7

def two_tall_trees(ox):
    """Pillar up a tall tree, then climb back down the pillar to reach a second tree in the same gather job."""
    cmds = [f"fill {ox+4} -54 4 {ox+6} -52 6 minecraft:oak_leaves[distance=1]", f"fill {ox+5} -60 5 {ox+5} -52 5 minecraft:oak_log",
            f"fill {ox+17} -57 4 {ox+19} -55 6 minecraft:oak_leaves[distance=1]", f"fill {ox+18} -60 5 {ox+18} -56 5 minecraft:oak_log"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:cobblestone 16"], "get 12 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 12

def stone(ox):
    cmds = [f"fill {ox} -60 0 {ox+12} -55 12 minecraft:stone", f"fill {ox} -54 0 {ox+12} -53 12 minecraft:dirt"]
    return cmds, (ox + 6, -52, 6), ["companion give minecraft:wooden_pickaxe 1"], "get 8 cobblestone", lambda y, inv, log: inv.get("minecraft:cobblestone", 0) >= 8

def cave_stone(ox):
    """Stone exposed in a nearby cave wall across a low ridge: walk in and mine it instead of digging down."""
    cmds = [f"fill {ox} -60 0 {ox+14} -57 12 minecraft:stone", f"fill {ox} -56 0 {ox+14} -55 12 minecraft:dirt",
            f"fill {ox+6} -54 3 {ox+7} -54 9 minecraft:dirt",
            f"fill {ox+10} -54 2 {ox+14} -50 10 minecraft:stone",
            f"fill {ox+10} -54 4 {ox+12} -52 8 minecraft:air"]
    return cmds, (ox + 2, -54, 6), ["companion give minecraft:wooden_pickaxe 1"], "get 8 cobblestone", \
        lambda y, inv, log: inv.get("minecraft:cobblestone", 0) >= 8 and "prospecting minecraft:stone" not in log

def stone_after_tree(ox):
    """Pillar up a tall tree with an unreachable drop nearby, then craft a pickaxe and mine stone for two stone swords."""
    cmds = [f"fill {ox+4} -55 4 {ox+6} -52 6 minecraft:oak_leaves[distance=1]", f"fill {ox+5} -60 5 {ox+5} -52 5 minecraft:oak_log",
            f"fill {ox+7} -59 1 {ox+9} -57 3 minecraft:glass", f"setblock {ox+8} -58 2 minecraft:air",
            f'summon minecraft:item {ox+8} -58 2 {{Item:{{id:"minecraft:stick",Count:1b,count:1}},Age:-32768}}',
            f"fill {ox+11} -60 4 {ox+12} -58 7 minecraft:stone"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:dirt 12"], "get 2 stone sword", \
        lambda y, inv, log: inv.get("minecraft:stone_sword", 0) >= 2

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

def across_a_gap(ox):
    """Standing on a platform, the log level with it across a gap with nothing underneath."""
    cmds = [f"fill {ox} -55 3 {ox+3} -55 7 minecraft:stone", f"setblock {ox+9} -54 5 minecraft:oak_log"]
    return cmds, (ox + 2, -54, 5), ["companion give minecraft:dirt 16"], "get 1 oak log", lambda y, inv, log: y > -55 and inv.get("minecraft:oak_log", 0) >= 1  # without falling off

def planks_to_climb(ox):
    """Nothing to dig (a bedrock floor) and a log high up: the spare birch logs have to become planks to stand on."""
    cmds = [f"fill {ox-8} -61 -6 {ox+16} -61 16 minecraft:bedrock", f"setblock {ox+5} -53 5 minecraft:oak_log"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:birch_log 3"], "get 1 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 1

def dirt_stack(ox):
    return [], (ox + 5, -60, 5), [], "get 64 dirt", lambda y, inv, log: inv.get("minecraft:dirt", 0) >= 64

def flatten(ox):
    cmds = [f"fill {ox+3} -60 3 {ox+7} -59 7 minecraft:dirt", f"setblock {ox+5} -58 5 minecraft:oak_planks"]
    gear = [f"companion flatten {ox+5} -61 5"]
    return cmds, (ox + 1, -60, 5), gear, None, lambda y, inv, log: "Flattened." in log

def unload(ox):
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:cobblestone 100", "companion give minecraft:oak_log 10"], "unload", lambda y, inv, log: "Unloaded." in log

def queued(ox):
    return [], (ox + 5, -60, 5), ["companion give minecraft:oak_log 4"], "get 1 oak planks then get 4 stick", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4 and inv.get("minecraft:oak_planks", 0) >= 1

def from_storage(ox):
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest", f"item replace block {ox+8} -60 5 container.0 with minecraft:oak_planks 10"]
    return cmds, (ox + 3, -60, 5), [], "scan then get 4 stick", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4

def stored_equipment(ox):
    # Step readiness general falsifier (non-cast): the only pickaxe is in a
    # chest; planner/step readiness resolves equipment from storage first
    # for every step type, executor has no per-task equipment patch.
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:iron_pickaxe",
            f"fill {ox+3} -60 3 {ox+5} -60 5 minecraft:iron_ore"]
    return cmds, (ox + 1, -60, 5), [], "get 3 raw iron", lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 3

def search_beyond_bound(ox):
    # Search relocation falsifier: sand only beyond the 96-block wander
    # bound; coverage exhaustion must relocate the anchor, not exclude.
    cmds = [f"forceload add {ox+118} 0 {ox+126} 10",
            lambda: wait_generated((ox + 118, ox + 126), (0, 10)),
            f"fill {ox+120} -60 3 {ox+124} -60 7 minecraft:sand",
            f"forceload remove {ox+118} 0 {ox+126} 10"]
    return cmds, (ox + 1, -60, 5), [], "get 5 sand", lambda y, inv, log: inv.get("minecraft:sand", 0) >= 5

def glass_scaffold_shaft(ox):
    # Placing is general: scaffold material is any carried full-cube block,
    # here only glass (not on the preferred scaffold list).
    cmds = [f"fill {ox} -60 0 {ox+10} -53 10 minecraft:bedrock", f"fill {ox+5} -59 5 {ox+5} -53 5 minecraft:air"]
    return cmds, (ox + 5, -59, 5), ["companion give minecraft:glass 12"], f"go to {ox+5} -52 5", \
        lambda y, inv, log: (y is not None and y >= -52 and inv.get("minecraft:glass", 0) < 12) or "exact target reached" in log

def ladder_shaft(ox):
    # Climb is a Navigate move: ladder column in bedrock shaft, no scaffold carried.
    cmds = [f"fill {ox} -60 0 {ox+10} -53 10 minecraft:bedrock", f"fill {ox+5} -59 5 {ox+5} -53 5 minecraft:air",
            f"fill {ox+5} -59 4 {ox+5} -53 4 minecraft:ladder[facing=south]"]
    return cmds, (ox + 5, -59, 5), [], f"go to {ox+5} -52 5", \
        lambda y, inv, log: (y is not None and y >= -52) or "exact target reached" in log

def search_seen_class_block(ox):
    # Finding is general: calcite is neither ore nor surface-bulk;
    # unseen it must still be searched for, patch beyond sight.
    cmds = [f"forceload add {ox+58} 0 {ox+66} 10",
            lambda: wait_generated((ox + 58, ox + 66), (0, 10)),
            f"fill {ox+60} -60 3 {ox+64} -60 7 minecraft:calcite",
            f"forceload remove {ox+58} 0 {ox+66} 10"]
    return cmds, (ox + 1, -60, 5), ["companion give minecraft:iron_pickaxe 1"], "get 1 calcite", \
        lambda y, inv, log: inv.get("minecraft:calcite", 0) >= 1

def from_storage_far(ox):
    # Chest 80 blocks east, no scan order: planner must glance/use base storage
    # before gathering (storage range was 48, plan path never glanced).
    cmds = [f"setblock {ox+80} -60 5 minecraft:chest", f"item replace block {ox+80} -60 5 container.0 with minecraft:oak_planks 10"]
    return cmds, (ox + 3, -60, 5), [], "get 4 stick", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4

def from_chest_unscanned(ox):
    # Materials only in a nearby chest, never scanned: planning must glance at storage
    # and withdraw instead of wandering off to gather logs.
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest", f"item replace block {ox+8} -60 5 container.0 with minecraft:oak_log 4"]
    return cmds, (ox + 3, -60, 5), [], "get 4 stick", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4

def chest_from_cave(ox):
    """Segments run 51229987772 geometry: base-kit chest fetch failed x15
    'can't get out from underground to reach storage' -- withdraw walkTo is
    vanilla-only, no dig/stair route out of a cave. Arena: chest with planks
    on a stone massif top, companion in a tunnel inside it; order stick must
    dig/stair out to the chest and withdraw."""
    cmds = [f"fill {ox} -61 0 {ox+20} -52 10 minecraft:stone",
            f"fill {ox} -60 5 {ox+6} -59 5 minecraft:air",
            f"fill {ox+14} -60 5 {ox+18} -59 5 minecraft:air",
            f"setblock {ox+16} -60 5 minecraft:chest",
            f"item replace block {ox+16} -60 5 container.0 with minecraft:oak_planks 10"]
    gear = ["companion give minecraft:stone_pickaxe 2", "companion give minecraft:dirt 64",
            "companion give minecraft:cobblestone 64", "companion give minecraft:oak_planks 10"]
    return cmds, (ox + 2, -60, 5), gear, "unload", \
        lambda y, inv, log: "Unloaded." in log


def deliver(ox):
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest"]
    return cmds, (ox + 6, -60, 5), ["companion give minecraft:cobblestone 8", "companion tell mark depot"], "bring 8 cobblestone to depot", lambda y, inv, log: "Delivered." in log and not inv.get("minecraft:cobblestone")

def farm_order(ox):
    cmds = [f"fill {ox+4} -61 4 {ox+6} -61 6 minecraft:farmland", f"fill {ox+4} -60 4 {ox+6} -60 6 minecraft:wheat[age=7]"]
    return cmds, (ox + 2, -60, 5), [], "get 5 wheat", lambda y, inv, log: inv.get("minecraft:wheat", 0) >= 5

def tree_job(ox):
    cmds = [f"fill {ox+4} -55 4 {ox+6} -53 6 minecraft:oak_leaves[distance=1]", f"fill {ox+5} -60 5 {ox+5} -54 5 minecraft:oak_log"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:dirt 12"], "get 7 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 7

def shearing(ox):
    cmds = [f"summon minecraft:sheep {ox+6} -60 5 {{NoAI:1b}}"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:shears 1"], "get 1 white wool", lambda y, inv, log: any(k.endswith("_wool") for k in inv)

def collecting(ox):
    cmds = [f'summon minecraft:item {ox+8} -60 7 {{Item:{{id:"minecraft:apple",Count:1b,count:1}}}}']
    return cmds, (ox + 2, -60, 5), [], "order collect 8", lambda y, inv, log: inv.get("minecraft:apple", 0) >= 1

def probe(question, marker):
    def ask(y, inv, log):
        # The answer is judged on this probe's own reply: the log argument was captured before the
        # send, so the old "marker in log" only saw the previous poll's reply. Multi-cell proofs
        # (shelter) then needed one poll per cell, and at unlimited TPS those polls burned the tick cap.
        if marker in log:
            send(question + " run say " + marker, 0)  # keep re-probing for later polls
            return True
        mark = len(lines)
        send(question + " run say " + marker, 0)
        # the command executes only if the condition holds; a trailing say always answers, so a
        # false condition is known as soon as that answer arrives without the marker
        # must not contain the marker text, or a later poll's "marker in log" would credit it
        PROBE_SEQ[0] += 1
        end_marker = "P2PROBE DONE %d" % PROBE_SEQ[0]
        send("say " + end_marker, 0)
        end = time.time() + (PROBE_REPLY_WAIT if TARGET_RATE else 3)
        while time.time() < end and proc.poll() is None:
            if any(end_marker in l and "[Server]" in l for l in lines[mark:]):
                break
            time.sleep(0.02)
        return any(marker in l and end_marker not in l for l in lines[mark:])
    return ask

def guarding(ox):
    cmds = [f"summon minecraft:husk {ox+8} -60 5"]
    return cmds, (ox + 3, -60, 5), ["companion give minecraft:iron_sword 1"], "guard 8", probe(f"execute positioned {ox+5} -60 5 unless entity @e[type=minecraft:husk,distance=..24]", f"HUSK GONE {ox}")

def firefighting(ox):
    cmds = [f"setblock {ox+7} -60 5 minecraft:fire"]
    return cmds, (ox + 2, -60, 5), [], "put out fires 8", probe(f"execute unless block {ox+7} -60 5 minecraft:fire", f"FIRE OUT {ox}")

def gone(ox, kind):
    return probe(f"execute positioned {ox+5} -60 5 unless entity @e[type={kind},distance=..24]", f"GONE {ox}")

def fishing(ox):
    cmds = [f"fill {ox+6} -62 3 {ox+9} -61 7 minecraft:water"]
    return cmds, (ox + 3, -60, 5), ["companion give minecraft:fishing_rod 1"], "get 1 cod", lambda y, inv, log: any(k != "minecraft:fishing_rod" for k in inv)

def milking(ox):
    cmds = [f"summon minecraft:cow {ox+6} -60 5 {{NoAI:1b}}"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:bucket 1"], "get 1 milk bucket", lambda y, inv, log: inv.get("minecraft:milk_bucket", 0) >= 1

def breeding(ox):
    cmds = [f"summon minecraft:cow {ox+6} -60 4 {{NoAI:1b}}", f"summon minecraft:cow {ox+6} -60 6 {{NoAI:1b}}"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:wheat 4"], "get 1 beef", lambda y, inv, log: inv.get("minecraft:beef", 0) >= 1

def cane(ox):
    cmds = [f"setblock {ox+7} -61 5 minecraft:water", f"setblock {ox+6} -61 5 minecraft:sand",
            f"setblock {ox+6} -60 5 minecraft:sugar_cane", f"setblock {ox+6} -59 5 minecraft:sugar_cane"]
    return cmds, (ox + 2, -60, 5), [], "get 1 sugar cane", lambda y, inv, log: inv.get("minecraft:sugar_cane", 0) >= 1

def pumpkins(ox):
    cmds = [f"setblock {ox+6} -61 5 minecraft:farmland", f"setblock {ox+6} -60 5 minecraft:attached_pumpkin_stem[facing=east]", f"setblock {ox+7} -60 5 minecraft:pumpkin"]
    return cmds, (ox + 2, -60, 5), [], "get 1 pumpkin", lambda y, inv, log: inv.get("minecraft:pumpkin", 0) >= 1

def filled(block, item):
    return f"item replace block {block} container.0 with {item}"

def sorting(ox):
    a, b = f"{ox+7} -60 3", f"{ox+7} -60 7"
    cmds = [f"setblock {a} minecraft:chest", f"setblock {b} minecraft:chest", filled(a, "minecraft:cobblestone 10"), filled(b, "minecraft:cobblestone 2")]
    return cmds, (ox + 4, -60, 5), [], "sort 8", probe(f"execute unless data block {b} Items[0]", f"SORTED {ox}")

def linked(job):
    """Two chests; haul and empty work from the marked source, fill is ordered at the destination."""
    def build(ox):
        src, dst = f"{ox+1} -60 5", f"{ox+10} -60 5"
        cmds = [f"setblock {src} minecraft:chest", f"setblock {dst} minecraft:chest", filled(src, "minecraft:apple 5")]
        near = "tp @e[type=playertwo:companion,distance=..24] "
        here, other = (f"dst{ox}", f"src{ox}") if job == "fill" else (f"src{ox}", f"dst{ox}")
        gear = [near + f"{ox+2} -60 5", f"companion tell mark src{ox}", near + f"{ox+9} -60 5", f"companion tell mark dst{ox}",
                f"companion tell order {job} 2 at {here}", f"companion tell order link {other}", "companion tell order priority 9"]
        return cmds, (ox + 5, -60, 5), gear, None, probe(f"execute if data block {dst} Items[{{id:\"minecraft:apple\"}}]", f"MOVED {ox}")
    return build

def keeping(ox):
    box = f"{ox+7} -60 5"
    gear = [f"companion give minecraft:torch 8", "tp @e[type=playertwo:companion,distance=..24] " + f"{ox+6} -60 5",
            "companion tell order keep 2", "companion tell order only torch", "companion tell order count 4", "companion tell order priority 10"]
    return [f"setblock {box} minecraft:chest"], (ox + 4, -60, 5), gear, None, probe(f"execute if data block {box} Items[{{id:\"minecraft:torch\"}}]", f"KEPT {ox}")

def restock_from_chest(ox):
    # Marked torch slot below target: idle chore withdraws from the chest, no crafting.
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest", f"item replace block {ox+8} -60 5 container.0 with minecraft:torch 64"]
    gear = ["companion give minecraft:torch 10", "companion restock 0 64"]
    return cmds, (ox + 5, -60, 5), gear, "follow", lambda y, inv, log: inv.get("minecraft:torch", 0) >= 64

def restock_by_crafting(ox):
    # No chest stock: the planner crafts the shortfall for the marked stick slot.
    gear = ["companion give minecraft:oak_planks 8", "companion give minecraft:stick 2", "companion restock 1 16"]
    return [], (ox + 5, -60, 5), gear, "follow", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 16

def restock_waits_for_order(ox):
    # The order completes, then restock resumes and tops the marked slot up. (Non-preemption is
    # structural: idle chores are only picked in the Follow branch of the brain tick.)
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest", f"item replace block {ox+8} -60 5 container.0 with minecraft:torch 64"]
    gear = ["companion give minecraft:torch 10", "companion give minecraft:oak_planks 4", "companion restock 0 64"]
    return cmds, (ox + 5, -60, 5), gear, "get 4 stick", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4 and inv.get("minecraft:torch", 0) >= 64

def stock_rule(ox):
    return [], (ox + 5, -60, 5), ["companion give minecraft:oak_planks 4", "companion tell keep 4 stick"], "follow", lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4

def brewing(ox):
    stand = f"{ox+6} -60 5"
    potion = 'minecraft:potion{Potion:"minecraft:water"}' if "1.20" in MOD else 'minecraft:potion[potion_contents={potion:"minecraft:water"}]'
    awk_nbt = '{id:"minecraft:potion",tag:{Potion:"minecraft:awkward"}}' if "1.20" in MOD else '{id:"minecraft:potion",components:{"minecraft:potion_contents":{potion:"minecraft:awkward"}}}'
    gear = ["companion give minecraft:blaze_powder 1", "companion give minecraft:nether_wart 1",
            "companion tell order brew 8", "companion tell order only nether wart", "companion tell order priority 11"]
    cmds = [f"setblock {stand} minecraft:brewing_stand", f"item replace block {stand} container.0 with {potion}"]
    # a loaded bottle stands in for one it carries; the ingredient and fuel are its job
    # Probe explicitly for the brewed awkward potion (in the stand or companion inventory),
    # never an unbrewed water bottle or an unloaded ingredient before brewing completes.
    in_stand = probe(f"execute if data block {stand} Items[{awk_nbt}]", f"BREWING_STAND {ox}")
    in_inv = probe(f"execute positioned {ox+6} -60 5 if data entity @e[type=playertwo:companion,distance=..32,sort=nearest,limit=1] Inventory[{awk_nbt}]", f"BREWING_INV {ox}")
    return cmds, (ox + 3, -60, 5), gear, None, lambda y, inv, log: in_stand(y, inv, log) or in_inv(y, inv, log)

def death_and_revival(ox):
    # Player-like death during an active chained order: drops its things, respawns at
    # world spawn (no bed set here), walks back, retrieves them, then resumes the order
    # it was on (seed 777 run 50753140740 lost the kit and then the order). No paid
    # revival, no grave holding the items.
    gear = ["companion give minecraft:diamond 5",
            "companion tell get 64 cobblestone then get 5 diamond",
            "kill @e[type=playertwo:companion,distance=..24]"]
    def passed(y, inv, log):
        at = log.find("retrieved things from")
        return "respawned at" in log and at >= 0 and inv.get("minecraft:diamond", 0) >= 5 \
            and "goal Obtain[item=minecraft:cobblestone" in log[at:]
    return [], (ox + 5, -60, 5), gear, None, passed

def dismiss_removes(ox):
    # Operator dismissal is not death: no drops, no respawn at spawn, no retrieve, no idle
    # chores afterwards. The harness clears strays this way; /kill respawned them and they
    # harvested the next arena before its companion spawned (outcomes run 50898733643).
    def passed(y, inv, log):
        return "Spawned at" in log and "Dismissed 1 companion" in log and "respawned at" not in log and not inv
    return [], (ox + 5, -60, 5), ["companion dismiss"], None, passed

def archery(ox):
    cmds = [f"summon minecraft:husk {ox+11} -60 5 {{NoAI:1b,PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:bow 1", "companion give minecraft:arrow 32"]
    return cmds, (ox + 3, -60, 5), gear, "guard 8", gone(ox, "minecraft:husk")

def butchering(ox):
    cmds = [f"summon minecraft:cow {ox+6+i%3} -60 {3+i//3*2} {{NoAI:1b}}" for i in range(6)]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:iron_sword 1"], "get 1 beef", lambda y, inv, log: inv.get("minecraft:beef", 0) >= 1

def cocoa(ox):
    cmds = [f"setblock {ox+7} -60 5 minecraft:jungle_log", f"setblock {ox+6} -60 5 minecraft:cocoa[age=2,facing=east]"]
    return cmds, (ox + 2, -60, 5), [], "get 1 cocoa beans", lambda y, inv, log: inv.get("minecraft:cocoa_beans", 0) >= 1

def honey(ox):
    cmds = [f"setblock {ox+6} -60 5 minecraft:campfire", f"setblock {ox+6} -59 5 minecraft:beehive[honey_level=5]"]
    return cmds, (ox + 3, -60, 5), ["companion give minecraft:glass_bottle 1"], "get 1 honey bottle", lambda y, inv, log: inv.get("minecraft:honey_bottle", 0) >= 1

def snow(ox):
    cmds = [f"fill {ox+5} -60 4 {ox+6} -60 6 minecraft:snow[layers=1]"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:iron_shovel 1"], "get 3 snowball", lambda y, inv, log: inv.get("minecraft:snowball", 0) >= 3

def weeding(ox):
    # 40 tall_grass blocks (8x5): 0.875^40 = 0.46% zero-seed failure rate instead of 24 (4.06%).
    cmds = [f"setblock {ox+5+i%8} -60 {3+i//8} minecraft:tall_grass[half=lower]" for i in range(40)] + \
           [f"setblock {ox+5+i%8} -59 {3+i//8} minecraft:tall_grass[half=upper]" for i in range(40)]
    return cmds, (ox + 2, -60, 5), [], "get 1 wheat seeds", lambda y, inv, log: inv.get("minecraft:wheat_seeds", 0) >= 1

def amethyst(ox):
    cmds = [f"setblock {ox+6} -60 5 minecraft:amethyst_cluster[facing=up]"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:iron_pickaxe 1"], "get 1 amethyst shard", lambda y, inv, log: inv.get("minecraft:amethyst_shard", 0) >= 1

def lighting(ox):
    return [], (ox + 5, -60, 5), ["companion give minecraft:torch 8"], "torch 6", lambda y, inv, log: inv.get("minecraft:torch", 0) <= 6

def portal_trip(ox):
    """A pre-built, unlit nether portal frame on a platform: light it with flint and steel, go through to a place
    marked in the nether, then come back through the same portal to the place marked at home. The diamond and the
    flint and steel must still be carried on return, under the same roster number. No player is present, so the
    nether side only ticks if the companion's destination chunks are kept loaded. The nether exit is pre-built
    on a platform: where vanilla would create one in unseeded nether terrain varies run to run (including in a
    lava lake, where there is nowhere to stand beside it), which is terrain luck, not portal travel."""
    nx = (ox + 7) // 8  # where the portal comes out in the nether, near enough
    # The nether chunks around the marked place are force-loaded only while marking it, and removed
    # before the trip: without that a companion teleported into an unloaded nether chunk unloads
    # again before it can be marked or brought back, and with it left on the trip would prove nothing
    # about the companion keeping its own destination loaded.
    cmds = [f"fill {ox} 63 0 {ox+12} 63 10 minecraft:stone",
            f"fill {ox+6} 64 5 {ox+9} 64 5 minecraft:obsidian", f"fill {ox+6} 68 5 {ox+9} 68 5 minecraft:obsidian",
            f"fill {ox+6} 65 5 {ox+6} 67 5 minecraft:obsidian", f"fill {ox+9} 65 5 {ox+9} 67 5 minecraft:obsidian",
            f"execute in minecraft:the_nether run forceload add {nx-16} -16 {nx+15} 15",
            f"execute in minecraft:the_nether run fill {nx-3} 64 -3 {nx+6} 69 -3 minecraft:glass",
            f"execute in minecraft:the_nether run fill {nx-3} 64 9 {nx+6} 69 9 minecraft:glass",
            f"execute in minecraft:the_nether run fill {nx-3} 64 -3 {nx-3} 69 9 minecraft:glass",
            f"execute in minecraft:the_nether run fill {nx+6} 64 -3 {nx+6} 69 9 minecraft:glass",
            f"execute in minecraft:the_nether run fill {nx-3} 69 -3 {nx+6} 69 9 minecraft:glass",
            f"execute in minecraft:the_nether run fill {nx-2} 63 -2 {nx+5} 63 8 minecraft:stone",
            f"execute in minecraft:the_nether run fill {nx-2} 64 -2 {nx+5} 68 8 minecraft:air",
            f"execute in minecraft:the_nether run fill {nx} 64 5 {nx+3} 64 5 minecraft:obsidian",
            f"execute in minecraft:the_nether run fill {nx} 68 5 {nx+3} 68 5 minecraft:obsidian",
            f"execute in minecraft:the_nether run fill {nx} 65 5 {nx} 67 5 minecraft:obsidian",
            f"execute in minecraft:the_nether run fill {nx+3} 65 5 {nx+3} 67 5 minecraft:obsidian",
            f"execute in minecraft:the_nether run fill {nx+1} 65 5 {nx+2} 67 5 minecraft:nether_portal[axis=x]"]
    gear = ["companion give minecraft:flint_and_steel 1", "companion give minecraft:diamond 1",
            "companion tell mark home",
            # Resistance V (amplifier 4) is already full damage negation; 255 overflowed the
            # amplifier byte when Forge recreated the companion in the nether, so lava that had
            # flowed onto the pre-built platform killed it mid-trip. Fire resistance keeps it
            # from catching fire and fleeing the platform in the first place.
            "effect give @e[type=playertwo:companion,distance=..24] minecraft:resistance 300 4 true",
            "effect give @e[type=playertwo:companion,distance=..24] minecraft:fire_resistance 300 0 true",
            f"execute as @e[type=playertwo:companion,distance=..24] in minecraft:the_nether run tp @s {nx} 64 0",
            # Address it by where it stands, not by roster number: in the full suite this companion
            # is Player 48 or so (one number per scenario), so a hard-coded "p2" marks nothing and
            # the trip then fails with "I don't know a place called netherbase" (nightly run
            # 50903663031, all four loaders). tools/ci/check_scenarios.py bans the hard-coded form.
            f"execute in minecraft:the_nether positioned {nx} 64 0 run companion tell mark netherbase",
            f"execute in minecraft:the_nether as @e[type=playertwo:companion] in minecraft:overworld run tp @s {ox+2} 64 5",
            f"execute in minecraft:the_nether run forceload remove {nx-16} -16 {nx+15} 15"]
    phase = {"returning": False}
    def passed(y, inv, log):
        # In the nether is when the overworld status stops finding it and the frame is lit. (Probing the
        # nether directly also finds whatever the marking teleport left behind there.)
        send(f"execute if block {ox+7} 65 5 minecraft:nether_portal run say PORTALTRIP LIT", 0.5)
        send("execute in minecraft:the_nether if entity @e[type=playertwo:companion] run say PORTALTRIP NETHERCOMPANION", 0.5)
        if not phase["returning"]:
            if y is None and "PORTALTRIP LIT" in log:
                phase["returning"] = True
                # It is in the nether, so address the companion standing there (see mark above).
                send(f"execute in minecraft:the_nether positioned {nx} 64 0 run companion tell go home", 0.5)
            return False
        # Back home under the same roster number it left with: no second companion in status.
        home = re.search(r"<(Player (?:Two|\d+))> Marked home", log)
        others = [n for n in re.findall(r"(Player (?:Two|\d+)) @", log) if not home or n != home.group(1)]
        return ("PORTALTRIP LIT" in log and "Marked netherbase" in log and "You have no Player" not in log
                and y is not None and abs(y - 64) <= 2
                and inv.get("minecraft:diamond", 0) >= 1 and inv.get("minecraft:flint_and_steel", 0) >= 1
                and not others)
    return cmds, (ox + 2, 64, 5), gear, "go netherbase", passed
def placed_station(station, gear, want):
    """No station standing: the companion places the one it carries, works it, and picks it back up.
    Holding the result after the station step timed out does not count: the campfire scenario
    "passed" on three loaders in nightly run 50903663031 only because the ejected food was picked
    up incidentally while the campfire was being reclaimed after a 60 s timeout."""
    return lambda ox: ([], (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get 1 {want}",
                       lambda y, inv, log: inv.get(want, 0) >= 1 and inv.get(station, 0) >= 1
                       and f"{station} produced nothing" not in log)
# Mob farming: seeded arenas, one mob at a time. Drops are a coin flip per kill (pearl/rod/tear are
# 0-1), so a farm is proved by replacing each dead mob — as a spawner or the night would — until the
# drop lands, within a spawn cap. The companion must stay alive and finish holding the drop.
# The cap is tail insurance, not a time budget: at cap 8 a coin-flip drop misses every time with
# probability 1/256 (0.39%) per loader, so across four loaders and several farms the nightly hits
# it regularly — neoforge blaze-heal in run 50903663031 killed 8 blazes for 0 rods, then stood at
# the (playerless, inactive) spawner for the remaining 190 s. Cap 16 makes that 1/65536; the
# scenario time limits are unchanged and still bound the tail. When the cap is exhausted the
# scenario fails at once instead of waiting out its limit with nothing left to kill.
def farming(kind, item, want, cap, spawn, extra=lambda inv: True, pos=None):
    state = {"spawned": 1, "probe": 0, "pending": None}
    selector = (f"positioned {pos[0]} {pos[1]} {pos[2]} unless entity @e[type={kind},distance=..256]"
                if pos is not None else f"unless entity @e[type={kind}]")
    def passed(y, inv, log):
        if inv.get(item, 0) >= want and extra(inv): return True
        if state["pending"] and state["pending"] in log:
            state["pending"] = None
            if state["spawned"] < cap:
                state["spawned"] += 1
                print(f"FARM {kind}: replacement {state['spawned']}/{cap}", flush=True)
                send(spawn(state["spawned"]))
                return False
            print(f"FARM {kind}: cap {cap} exhausted, still holding {inv.get(item, 0)}/{want} {item}", flush=True)
            return "fail"
        state["probe"] += 1
        tag = f"FARM GONE {kind} {state['probe']}"
        state["pending"] = tag
        mark = len(lines)
        send(f"execute {selector} run say {tag}", 0.2)
        if any(tag in ln for ln in lines[mark:]):
            state["pending"] = None
            if state["spawned"] < cap:
                state["spawned"] += 1
                print(f"FARM {kind}: replacement {state['spawned']}/{cap}", flush=True)
                send(spawn(state["spawned"]))
                return False
            print(f"FARM {kind}: cap {cap} exhausted, still holding {inv.get(item, 0)}/{want} {item}", flush=True)
            return "fail"
        return False
    return passed

def enderman_farm(ox):
    # Night, open flat: it teleports, so the proof is re-acquiring it and finishing it in melee
    # under a canopy it cannot enter — with a bow carried and never used (arrows untouched).
    spawn = lambda n: f"summon minecraft:enderman {ox+10} -60 5 {{PersistenceRequired:1b}}"
    gear = ["companion give minecraft:iron_sword 1", "companion give minecraft:cobblestone 64",
            "companion give minecraft:cooked_beef 8", "companion give minecraft:bow 1",
            "companion give minecraft:arrow 16", "companion give minecraft:carved_pumpkin 1"]
    passed = farming("minecraft:enderman", "minecraft:ender_pearl", 1, 16, spawn,
                     lambda inv: inv.get("minecraft:arrow", 0) >= 16)
    return ["time set night", spawn(1)], (ox + 3, -60, 5), gear, "get 1 ender pearl", passed

def string_sword_first(ox):
    """Audit #5: get 1 string with materials but no weapon. Planner must ensure a
    sword (hostile prey requirement) before hunting the spider, not fists."""
    spawn = lambda n: f"summon minecraft:spider {ox+10} -60 5 {{PersistenceRequired:1b}}"
    gear = ["companion give minecraft:cobblestone 16", "companion give minecraft:stick 4",
            "companion give minecraft:oak_planks 16", "companion give minecraft:cooked_beef 4"]
    passed = farming("minecraft:spider", "minecraft:string", 1, 16, spawn,
                     lambda inv: any(k.endswith("_sword") for k in inv), pos=(ox + 10, -60, 5))
    return ["time set night", spawn(1)], (ox + 3, -60, 5), gear, "get 1 string", passed

def pearl_armour_first(ox):
    """Audit #5: get 1 ender pearl with iron but no kit. Planner must ensure iron
    armour set + iron sword before hunting the enderman."""
    spawn = lambda n: f"summon minecraft:enderman {ox+10} -60 5 {{PersistenceRequired:1b}}"
    gear = ["companion give minecraft:iron_ingot 64", "companion give minecraft:stick 4",
            "companion give minecraft:oak_planks 16", "companion give minecraft:cobblestone 64",
            "companion give minecraft:cooked_beef 8", "companion give minecraft:carved_pumpkin 1"]
    passed = farming("minecraft:enderman", "minecraft:ender_pearl", 1, 16, spawn,
                     lambda inv: inv.get("minecraft:iron_sword", 0) >= 1)
    return ["time set night", spawn(1)], (ox + 3, -60, 5), gear, "get 1 ender pearl", passed

def blaze_arena(ox):
    # A spawner room: cover pillars, a spawner to anchor on (it needs a player nearby to run, so
    # replacements stand in for its output), walls to fight around.
    spawner = ('minecraft:spawner{SpawnData:{entity:{id:"minecraft:blaze"}}}' if "1.21" in MOD
               else 'minecraft:spawner{SpawnData:{id:"minecraft:blaze"}}')
    cmds = ["time set day",
            f"fill {ox-2} -61 -2 {ox+18} -61 12 minecraft:netherrack",
            f"fill {ox-2} -60 -2 {ox+18} -56 -2 minecraft:nether_bricks",
            f"fill {ox-2} -60 12 {ox+18} -56 12 minecraft:nether_bricks",
            f"fill {ox-2} -60 -2 {ox-2} -56 12 minecraft:nether_bricks",
            f"fill {ox+18} -60 -2 {ox+18} -56 12 minecraft:nether_bricks",
            f"fill {ox+5} -60 3 {ox+5} -57 3 minecraft:nether_bricks",
            f"fill {ox+11} -60 7 {ox+11} -57 7 minecraft:nether_bricks",
            f"setblock {ox+8} -60 5 minecraft:nether_bricks",
            f"setblock {ox+8} -59 5 {spawner}"]
    return cmds

def blaze_gear():
    return ["companion give minecraft:bow 1", "companion give minecraft:arrow 32",
            "companion give minecraft:snowball 32", "companion give minecraft:iron_sword 1",
            "companion give minecraft:cooked_beef 8", "companion give minecraft:cobblestone 16"]

def blaze_farm(ox):
    # Two rods: several kills, drop recovery and waiting at the spawner between them.
    spawn = lambda n: f"summon minecraft:blaze {ox+8} -57 5 {{PersistenceRequired:1b}}"
    passed = farming("minecraft:blaze", "minecraft:blaze_rod", 2, 16, spawn)
    return blaze_arena(ox) + [spawn(1)], (ox + 3, -60, 5), blaze_gear(), "get 2 blaze rod", passed

def blaze_heal_farm(ox):
    # Hurt mid-farm: it must break off, eat, and only then finish the farm.
    spawn = lambda n: f"summon minecraft:blaze {ox+8} -57 5 {{PersistenceRequired:1b}}"
    farm = farming("minecraft:blaze", "minecraft:blaze_rod", 1, 16, spawn,
                   lambda inv: inv.get("minecraft:cooked_beef", 0) < 8)
    hurt = []
    def passed(y, inv, log):
        if not hurt and inv.get("minecraft:snowball", 32) < 32:
            hurt.append(True)
            # /damage takes one entity; a bare @e selector is rejected on 1.21.1 even with limit=1.
            send(f"execute as @e[type=playertwo:companion,x={ox+8},y=-60,z=5,sort=nearest,limit=1] run damage @s 12 minecraft:generic", 0.2)
        return farm(y, inv, log)
    return blaze_arena(ox) + [spawn(1)], (ox + 3, -60, 5), blaze_gear(), "get 1 blaze rod", passed

def ghast_farm(ox):
    # Glass walls over a platform with a lava strip: shot from the side at bow range, and the
    # tear recovered from wherever it falls (a tear in the lava is lost and the farm continues).
    spawn = lambda n: f"summon minecraft:ghast {ox+20} -48 5 {{PersistenceRequired:1b}}"
    cmds = ["time set day",
            f"fill {ox-2} -61 -8 {ox+30} -61 18 minecraft:stone",
            f"fill {ox-2} -60 -8 {ox+30} -32 -8 minecraft:glass",
            f"fill {ox-2} -60 18 {ox+30} -32 18 minecraft:glass",
            f"fill {ox-2} -60 -8 {ox-2} -32 18 minecraft:glass",
            f"fill {ox+30} -60 -8 {ox+30} -32 18 minecraft:glass",
            # Glass roof encloses the ghast like a Nether cavern ceiling; without it
            # the ghast climbs to y=6..113 above the 66.2-block max apex of a vanilla arrow.
            f"fill {ox-2} -32 -8 {ox+30} -32 18 minecraft:glass",
            f"fill {ox+18} -60 3 {ox+24} -60 7 minecraft:lava"]
    gear = ["companion give minecraft:bow 1", "companion give minecraft:arrow 64",
            "companion give minecraft:iron_sword 1", "companion give minecraft:cooked_beef 8"]
    passed = farming("minecraft:ghast", "minecraft:ghast_tear", 1, 16, spawn)
    return cmds + [spawn(1)], (ox + 4, -60, 5), gear, "get 1 ghast tear", passed

def enchanting(ox):
    """A table ringed with bookshelves (a gap to walk in), lapis and two diamond swords: enchant both
    at the top offer its levels allow, then combine them on the anvil into one."""
    cmds = [f"setblock {ox+5} -60 5 minecraft:enchanting_table", f"setblock {ox+4} -60 4 minecraft:anvil"]
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if max(abs(dx), abs(dz)) != 2 or (dx, dz) == (-2, 0):
                continue  # the ring, less the doorway
            cmds += [f"setblock {ox+5+dx} -60 {5+dz} minecraft:bookshelf",
                     f"setblock {ox+5+dx} -59 {5+dz} minecraft:bookshelf"]
    gear = ["companion xp 30", "companion give minecraft:lapis_lazuli 6", "companion give minecraft:diamond_sword 2"]
    order = "enchant diamond sword then enchant diamond sword then combine diamond swords"
    passed = lambda y, inv, log: (log.count("Enchanted diamond sword:") >= 2 and "Combined diamond sword" in log
                                  and inv.get("minecraft:diamond_sword", 0) == 1 and inv.get("minecraft:lapis_lazuli", 0) < 6)
    return cmds, (ox + 1, -60, 5), gear, order, passed

def enchanting_ring(ox):
    """No ring standing: carried table + 15 bookshelves. Build the ring, then enchant
    at it — offers must reach the ring's level, not a bare table's."""
    gear = ["companion xp 30", "companion give minecraft:enchanting_table 1",
            "companion give minecraft:bookshelf 15", "companion give minecraft:lapis_lazuli 3",
            "companion give minecraft:diamond_sword 1"]
    order = "build an enchanting ring then enchant diamond sword"
    passed = lambda y, inv, log: ("Built the enchanting ring." in log
                                  and "Enchanted diamond sword:" in log
                                  and inv.get("minecraft:bookshelf", 0) == 0)
    return [], (ox + 5, -60, 5), gear, order, passed

def enchanting_auto_ring(ox):
    """Table standing bare, shelves carried: enchanting alone rings it first."""
    cmds = [f"setblock {ox+7} -60 5 minecraft:enchanting_table"]
    gear = ["companion xp 30", "companion give minecraft:bookshelf 15",
            "companion give minecraft:lapis_lazuli 3", "companion give minecraft:diamond_sword 1"]
    passed = lambda y, inv, log: ("Enchanted diamond sword:" in log
                                  and "15 placed from carried bookshelves" in log)
    return cmds, (ox + 5, -60, 5), gear, "enchant diamond sword", passed

def grindstone_placed(ox):
    """No grindstone standing: enchant at a standing ring, then place the carried
    grindstone and strip the sword clean. (companion give cannot carry NBT, so the
    enchanted sword is made, not given.)"""
    cmds = [f"setblock {ox+5} -60 5 minecraft:enchanting_table"]
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if max(abs(dx), abs(dz)) != 2 or (dx, dz) == (-2, 0):
                continue
            cmds += [f"setblock {ox+5+dx} -60 {5+dz} minecraft:bookshelf",
                     f"setblock {ox+5+dx} -59 {5+dz} minecraft:bookshelf"]
    gear = ["companion xp 30", "companion give minecraft:lapis_lazuli 3",
            "companion give minecraft:diamond_sword 1", "companion give minecraft:grindstone 1"]
    passed = lambda y, inv, log: ("Enchanted diamond sword:" in log
                                  and "Ground the diamond sword clean." in log
                                  and inv.get("minecraft:diamond_sword", 0) == 1)
    return cmds, (ox + 1, -60, 5), gear, "enchant diamond sword then grind diamond sword", passed

def brewing_placed(ox):
    """No stand standing: place the carried brewing stand and load it."""
    # Plain potion: companion give cannot carry NBT/components, and an untagged
    # potion is a water bottle to the brewing stand.
    gear = ["companion give minecraft:brewing_stand 1", "companion give minecraft:blaze_powder 1",
            "companion give minecraft:nether_wart 1", "companion give minecraft:potion 1",
            "companion tell order brew 8", "companion tell order only nether wart",
            "companion tell order priority 11"]
    # The stand is placed where the companion stands; its ingredient slot is the evidence.
    passed = lambda y, inv, log: inv.get("minecraft:nether_wart", 0) == 0 and inv.get("minecraft:brewing_stand", 0) == 0
    return [], (ox + 5, -60, 5), gear, None, passed

def smithing_preserves_enchantment(ox):
    """Component preservation falsifier: enchant a diamond sword, smith it to
    netherite through the real menu, then grindstone it. The grind only succeeds
    if the enchantment survived smithing (a minted output would be plain)."""
    cmds = [f"setblock {ox+5} -60 5 minecraft:enchanting_table"]
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if max(abs(dx), abs(dz)) != 2 or (dx, dz) == (-2, 0):
                continue
            cmds += [f"setblock {ox+5+dx} -60 {5+dz} minecraft:bookshelf",
                     f"setblock {ox+5+dx} -59 {5+dz} minecraft:bookshelf"]
    gear = ["companion xp 30", "companion give minecraft:lapis_lazuli 3",
            "companion give minecraft:diamond_sword 1", "companion give minecraft:smithing_table 1",
            "companion give minecraft:netherite_upgrade_smithing_template 1",
            "companion give minecraft:netherite_ingot 1", "companion give minecraft:grindstone 1"]
    order = "enchant diamond sword then get 1 netherite sword then grind netherite sword"
    passed = lambda y, inv, log: ("Enchanted diamond sword:" in log
                                  and "Ground the netherite sword clean." in log
                                  and inv.get("minecraft:netherite_sword", 0) == 1
                                  and inv.get("minecraft:diamond_sword", 0) == 0)
    return cmds, (ox + 1, -60, 5), gear, order, passed

def layout_build(ox):
    """Arbitrary build order syntax: exact cells stated in the order, an oriented
    stair among them, materials consumed from the pack."""
    gear = ["companion give minecraft:stone_bricks 1", "companion give minecraft:oak_stairs 1",
            "companion give minecraft:glass 1", "companion give minecraft:torch 1"]
    order = ("build layout stone bricks at 0 0 0, oak stairs at 1 0 0 facing north, "
             "glass at 0 1 0, torch at 2 0 0")
    passed = lambda y, inv, log: ("Built the layout." in log
                                  and inv.get("minecraft:stone_bricks", 0) == 0
                                  and inv.get("minecraft:oak_stairs", 0) == 0
                                  and inv.get("minecraft:glass", 0) == 0
                                  and inv.get("minecraft:torch", 0) == 0)
    return [], (ox + 5, -60, 5), gear, order, passed

def enchant_lapis_from_storage(ox):
    """Interact prerequisite falsifier: lapis only in a chest, none carried.
    Enchanting must fetch it storage-first through the planner, not fail."""
    cmds = [f"setblock {ox+5} -60 5 minecraft:enchanting_table",
            f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:lapis_lazuli 5"]
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if max(abs(dx), abs(dz)) != 2 or (dx, dz) == (-2, 0):
                continue
            cmds += [f"setblock {ox+5+dx} -60 {5+dz} minecraft:bookshelf",
                     f"setblock {ox+5+dx} -59 {5+dz} minecraft:bookshelf"]
    gear = ["companion xp 30", "companion give minecraft:diamond_sword 1"]
    passed = lambda y, inv, log: ("Enchanted diamond sword:" in log
                                  and inv.get("minecraft:lapis_lazuli", 0) < 5)
    return cmds, (ox + 1, -60, 5), gear, "enchant diamond sword", passed

def leaves_with_shears(ox):
    """Dig falsifier: leaf blocks of two species standing, shears and an axe
    carried. Only shears yield the leaf block; tool choice must derive that."""
    cmds = [f"fill {ox+7} -59 4 {ox+8} -58 5 minecraft:oak_leaves[distance=1]",
            f"fill {ox+7} -59 8 {ox+8} -58 9 minecraft:birch_leaves[distance=1]"]
    gear = ["companion give minecraft:shears 1", "companion give minecraft:wooden_axe 1"]
    order = "get 2 oak leaves then get 2 birch leaves"
    passed = lambda y, inv, log: inv.get("minecraft:oak_leaves", 0) >= 2 and inv.get("minecraft:birch_leaves", 0) >= 2
    return cmds, (ox + 2, -60, 5), gear, order, passed

def layout_support(ox):
    """Place falsifier: floating torch and sign need support placed first, a
    door is two cells, a stair keeps its facing -- one layout order."""
    gear = ["companion give minecraft:torch 1", "companion give minecraft:oak_door 1",
            "companion give minecraft:oak_sign 1", "companion give minecraft:oak_stairs 1",
            "companion give minecraft:cobblestone 4"]
    order = ("build layout torch at 0 1 0, oak door at 2 0 0, "
             "oak sign at 4 1 0, oak stairs at 6 0 0 facing north")
    passed = lambda y, inv, log: ("Built the layout." in log
                                  and inv.get("minecraft:torch", 0) == 0
                                  and inv.get("minecraft:oak_door", 0) == 0
                                  and inv.get("minecraft:oak_sign", 0) == 0
                                  and inv.get("minecraft:cobblestone", 0) < 4)
    return [], (ox + 5, -60, 5), gear, order, passed

def equip_shield_and_armour(ox):
    """Equip falsifier: shield goes to the offhand, better chestplate is worn,
    both by the derived loadout, decision logged."""
    gear = ["companion give minecraft:shield 1", "companion give minecraft:leather_chestplate 1",
            "companion give minecraft:iron_chestplate 1"]
    passed = lambda y, inv, log: ("wearing minecraft:shield in offhand" in log
                                  and "wearing minecraft:iron_chestplate in chestplate" in log)
    return [], (ox + 5, -60, 5), gear, "stay", passed

def anvil_material_from_storage(ox):
    """Interact falsifier: repair material only in a chest; the anvil order
    must fetch it storage-first through the planner, not fail."""
    cmds = [f"setblock {ox+5} -60 5 minecraft:anvil",
            f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:iron_ingot 4"]
    gear = ["companion xp 10", "companion give minecraft:iron_sword 1 damage200"]
    passed = lambda y, inv, log: "Repaired iron sword" in log
    return cmds, (ox + 2, -60, 5), gear, "repair iron sword", passed

def enchant_bottles_from_storage(ox):
    """Interact falsifier: level 0, experience bottles only in a chest.
    Enchanting must obtain levels and retry, not fail naming levels."""
    cmds = [f"setblock {ox+5} -60 5 minecraft:enchanting_table",
            f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:experience_bottle 16"]
    gear = ["companion give minecraft:lapis_lazuli 3", "companion give minecraft:diamond_sword 1"]
    passed = lambda y, inv, log: "Enchanted diamond sword:" in log
    return cmds, (ox + 2, -60, 5), gear, "enchant diamond sword", passed

def experience(ox):
    """Experience of its own from the three ordinary sources: mining ore, emptying a furnace, a kill."""
    cmds = [f"fill {ox+7} -60 4 {ox+8} -60 5 minecraft:diamond_ore", f"summon minecraft:husk {ox+10} -60 9 {{NoAI:1b,PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:iron_pickaxe 1", "companion give minecraft:iron_sword 1",
            "companion give minecraft:furnace 1", "companion give minecraft:raw_iron 4", "companion give minecraft:coal 1"]
    order = "get 4 diamond then get 4 iron ingot then guard 8"
    passed = lambda y, inv, log: all(f"from {src}" in log for src in ("mining", "furnace", "kill")) and "xp +" in log
    return cmds, (ox + 2, -60, 5), gear, order, passed

def stair_pillar_over_cave(ox):
    """Diamond gear run 50688639553 geometry: companion on a one-block pillar at y=52 over a
    cave, prospecting down; every stair direction blocked on 'no floor within safe drop'
    because the landing bridge required a floor first. Here: pillar top y=-39, air in every
    direction down to the flat ground 21 below; bridging the landing is the only way down."""
    cmds = [f"setblock {ox+5} -40 5 minecraft:stone"]
    gear = ["companion give minecraft:iron_pickaxe 1", "companion give minecraft:stone_pickaxe 8",
            "companion give minecraft:cobblestone 64", "companion give minecraft:stick 64",
            "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 5, -39, 5), gear, "get 1 diamond", \
        lambda y, inv, log: y is not None and y <= -45 and "STAIR BLOCKED ALL DIRECTIONS" not in log

def shoreline_hidden_ore(ox):
    """No x-ray: iron ore hidden inside a stone massif below a shoreline must not
    be targeted by position. The companion gets dry, staircases to the iron
    branch level and branch-mines; the vein band across the massif is gathered
    only once exposed in a tunnel wall."""
    cmds = [f"fill {ox} -61 0 {ox+3} -41 10 minecraft:water",
            f"fill {ox+4} -61 0 {ox+34} -41 10 minecraft:stone",
            f"fill {ox+6} -49 4 {ox+32} -48 6 minecraft:iron_ore"]
    gear = ["companion give minecraft:stone_pickaxe 4", "companion give minecraft:cobblestone 64",
            "companion give minecraft:stick 64", "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 3, -42, 5), gear, "get 3 raw_iron", \
        lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 3

def flooded_descent_diamond(ox):
    """Segments run 51194776087 geometry: descending toward diamond branch level
    the companion entered a flooded cave at y8-9 (prospectY=-49), wedged and
    relocated in water, scaffold mined back, milestone cap with 1 diamond.
    Arena: start swimming west of a stone massif, diamond band hidden at branch
    level inside it; must get dry, stair down and branch-mine the exposed vein.
    Pass evidence includes prospect phaseTicks in the log."""
    cmds = [f"fill {ox} -61 0 {ox+3} -41 10 minecraft:water",
            f"fill {ox+4} -61 0 {ox+34} -41 10 minecraft:stone",
            f"fill {ox+6} -49 4 {ox+32} -48 6 minecraft:deepslate_diamond_ore"]
    gear = ["companion give minecraft:iron_pickaxe 2", "companion give minecraft:stone_pickaxe 4",
            "companion give minecraft:cobblestone 64", "companion give minecraft:stick 64",
            "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 2, -44, 5), gear, "get 1 diamond", \
        lambda y, inv, log: inv.get("minecraft:diamond", 0) >= 1

def falling_column_branch(ox):
    """Segments run 51208549097 geometry: 5 of 6 deaths inWall under sand/gravel
    while digging (sand head cell, column refills; safety reflex and dig step
    mine different cells same tick, progress resets). Arena: obsidian massif,
    one tunnel east blocked by a sand column in the head layer with more sand
    above; exact goto beyond it must clear/support the column, not suffocate.
    First version (prospect for iron) went around the column, health 20,
    inWallTicks=0, cap on branch pattern -- not a reproduction."""
    cmds = [f"fill {ox} -61 0 {ox+24} -41 10 minecraft:obsidian",
            f"fill {ox} -49 5 {ox+7} -48 5 minecraft:air",
            f"fill {ox+8} -48 5 {ox+13} -42 5 minecraft:sand",
            f"fill {ox+8} -49 5 {ox+13} -49 5 minecraft:air",
            f"fill {ox+14} -49 5 {ox+20} -48 5 minecraft:air"]
    gear = ["companion give minecraft:stone_pickaxe 2", "companion give minecraft:stone_shovel 2",
            "companion give minecraft:cobblestone 64", "companion give minecraft:dirt 64"]
    return cmds, (ox + 2, -49, 5), gear, f"go to {ox+18} -49 5", \
        lambda y, inv, log: ("exact target reached" in log or "Arrived" in log) and "died of" not in log

def scaffold_bridge_goto(ox):
    """Segments 51380627413/51416434302: approach placed scaffold floor then
    mined it as passage, place/mine loop x78-3610. Gap crossing with dirt
    carried, exact goto beyond; scaffold must stay placed and be walked on."""
    cmds = [f"fill {ox+2} -61 5 {ox+2} -61 5 minecraft:birch_planks",
            f"fill {ox+8} -61 5 {ox+10} -61 5 minecraft:birch_planks"]
    gear = ["companion give minecraft:dirt 16"]
    return cmds, (ox + 2, -60, 5), gear, f"go to {ox+9} -60 5", \
        lambda y, inv, log: "exact target reached" in log or "Arrived" in log

def teardown_transit_scaffold(ox):
    """Segment 51425012327: teardown of own staircase placed an approach
    floor to reach the stair top, that floor became the new stack top and
    was mined next tick, place/mine x7840 to cap. Log high across a gap
    (scaffold staircase up), then cobblestone back at the start platform:
    teardown/job switch must complete without any scaffold cell being
    placed repeatedly."""
    cmds = [f"fill {ox+2} -61 5 {ox+3} -61 5 minecraft:birch_planks",
            f"fill {ox+2} -61 8 {ox+3} -61 8 minecraft:stone",
            f"setblock {ox+7} -55 5 minecraft:birch_log",
            f"setblock {ox+7} -54 5 minecraft:birch_log"]
    gear = ["companion give minecraft:dirt 32",
            "companion give minecraft:stone_axe 1",
            "companion give minecraft:stone_pickaxe 1"]
    def ok(y, inv, log):
        import re, collections
        placed = collections.Counter(re.findall(r"scaffold: placed \S+ at (-?\d+, -?\d+, -?\d+)", log))
        # Path commitment: one planned path executed in sequence; the same
        # approach target is not replanned over and over on unchanged state.
        approaches = collections.Counter(re.findall(r"approach to (-?\d+, -?\d+, -?\d+):", log))
        return (inv.get("minecraft:birch_log", 0) >= 1
                and inv.get("minecraft:cobblestone", 0) >= 1
                and (not placed or max(placed.values()) <= 2)
                and (not approaches or max(approaches.values()) <= 3))
    return cmds, (ox + 2, -60, 5), gear, "get 1 birch log then get 1 cobblestone", ok

def prospect_no_pickaxe(ox):
    """Segment 51401104787: diamond pickaxe plan, all pickaxes broken,
    hand-mining scaffold loop to cap instead of failing step to replan a
    pickaxe. Iron ore exposed, no pickaxe, stone pickaxe materials carried;
    must craft pickaxe first, then mine."""
    cmds = [f"fill {ox+6} -60 5 {ox+6} -59 5 minecraft:iron_ore"]
    gear = ["companion give minecraft:cobblestone 16",
            "companion give minecraft:stick 8",
            "companion give minecraft:crafting_table 1",
            "companion give minecraft:birch_planks 12"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 raw iron", \
        lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 1

def prospect_empty_branch(ox):
    """Plan-stability audit 3: stone massif with NO iron ore. Branch mining
    returns nothing and wears the pickaxe out; the plan must change only for
    that recorded chance outcome (relocate, or replan to a replacement
    pickaxe from carried materials), never hand-digging host rock."""
    cmds = [f"fill {ox+4} -61 0 {ox+34} -41 10 minecraft:stone"]
    gear = ["companion give minecraft:stone_pickaxe 1",
            "companion give minecraft:cobblestone 16",
            "companion give minecraft:stick 8",
            "companion give minecraft:crafting_table 1",
            "companion give minecraft:dirt 32"]
    def ok(y, inv, log):
        # Proof: branch returned nothing, a pickaxe wore out, and work continued
        # with stocked/crafted replacement tools (brain replan to tools if none
        # stocked, spare already in plan if materials carried) — never by hand.
        prospected = "prospecting minecraft:iron_ore" in log
        tool_wore_out = "tool broke: minecraft:stone_pickaxe" in log
        tools_continue = (inv.get("minecraft:stone_pickaxe", 0) >= 1
                          or "classification=chance" in log)
        hand_digging = ("minecraft:stone tool=hand" in log
                        or "minecraft:deepslate tool=hand" in log)
        return prospected and tool_wore_out and tools_continue and not hand_digging
    return cmds, (ox + 10, -40, 5), gear, "get 1 raw iron", ok

def flooded_pocket_escape(ox):
    """Segment 51390435321: escape surface route and another travelNav
    target alternated x39, dig progress reset, no movement owner.
    Deep flooded pocket, order raw iron; must escape/prospect, not cycle."""
    cmds = [f"fill {ox} -61 0 {ox+24} -41 10 minecraft:stone",
            f"fill {ox+3} -55 5 {ox+5} -53 5 minecraft:water",
            f"fill {ox+12} -50 5 {ox+16} -49 5 minecraft:air",
            f"fill {ox+17} -50 5 {ox+17} -49 5 minecraft:iron_ore"]
    gear = ["companion give minecraft:stone_pickaxe 2", "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 4, -54, 5), gear, "get 1 raw iron", \
        lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 1 or (y is not None and y >= -50)

def station_across_gap(ox):
    """Segment 51380627413: craft chest, station approach wedged/skipped,
    scaffold place/mine loop x3610, same station re-picked to cap.
    Crafting table on pillar across a gap, table+planks carried; must place
    own station beside instead of looping to the unreachable one."""
    cmds = [f"fill {ox+2} -61 5 {ox+2} -61 5 minecraft:birch_planks",
            f"fill {ox+6} -61 5 {ox+6} -58 5 minecraft:birch_planks",
            f"setblock {ox+6} -57 5 minecraft:crafting_table"]
    gear = ["companion give minecraft:crafting_table 1",
            "companion give minecraft:birch_planks 12",
            "companion give minecraft:dirt 7"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 chest", \
        lambda y, inv, log: inv.get("minecraft:chest", 0) >= 1

def prospect_stair_water(ox):
    """Segment 51368828185: prospecting iron below branch level, water over
    head cell blocked stair-up all headings, relocate rotated in place x105.
    Deep pocket, water only over starting column, iron ore east at branch
    level; must tunnel sideways out from under pocket, stair up, mine ore."""
    cmds = [f"fill {ox} -61 0 {ox+24} -41 10 minecraft:deepslate",
            f"fill {ox+3} -55 5 {ox+3} -54 5 minecraft:air",
            f"setblock {ox+3} -52 5 minecraft:water",
            f"fill {ox+12} -50 5 {ox+16} -49 5 minecraft:air",
            f"fill {ox+17} -50 5 {ox+17} -49 5 minecraft:iron_ore"]
    gear = ["companion give minecraft:stone_pickaxe 2", "companion give minecraft:cobbled_deepslate 64"]
    # Proof is escaping the pocket and reaching branch level (branch segment
    # done / ore mined), not branch-pattern luck finding the placed ore.
    return cmds, (ox + 3, -55, 5), gear, "get 1 raw iron", \
        lambda y, inv, log: inv.get("minecraft:raw_iron", 0) >= 1 or (y is not None and y >= -50)

def candle_corridor(ox):
    """Segment 51351818595 diamond gear: trial chamber candle at feet cell,
    nav routed step-up onto candle node, executor never centred, identical
    approach replanned x1336, skip re-picked. Corridor with candle row at
    feet level; exact goto beyond must step over decor, not wedge."""
    cmds = [f"fill {ox} -61 0 {ox+24} -41 10 minecraft:waxed_copper_block",
            f"fill {ox+2} -49 5 {ox+20} -48 5 minecraft:air",
            f"fill {ox+8} -49 5 {ox+10} -49 5 minecraft:candle"]
    gear = ["companion give minecraft:stone_pickaxe 1"]
    return cmds, (ox + 3, -49, 5), gear, f"go to {ox+18} -49 5", \
        lambda y, inv, log: "exact target reached" in log or "Arrived" in log

def step_down_pocket(ox):
    """Segments run 51237288886 geometry: diamond gear, chest fetch goto,
    body at -249.96,-31,-181.52 in 2-high deepslate pocket, plan node1
    -251,-32,-182 (west step-down, feet/head air, floor cobbled), dist
    oscillating 1.62-1.74, wedge replan/skip loop, skip never sticks.
    Arena: deepslate massif (segment material; obsidian version only proved overhang dig cost), pocket east, open step-down west to lower
    tunnel; exact goto west end must step down and arrive."""
    cmds = [f"fill {ox} -61 0 {ox+24} -41 10 minecraft:deepslate",
            f"fill {ox+10} -49 5 {ox+12} -48 5 minecraft:air",
            f"fill {ox+2} -50 5 {ox+9} -49 5 minecraft:air"]
    gear = ["companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64", "companion give minecraft:dirt 64"]
    return cmds, (ox + 11, -49, 5), gear, f"go to {ox+3} -50 5", \
        lambda y, inv, log: "exact target reached" in log or "Arrived" in log


def ranch_cull(ox):
    """Base production: surplus cows culled for beef, breeding pair kept."""
    cmds = [f"summon minecraft:cow {ox+6} -60 4", f"summon minecraft:cow {ox+6} -60 6",
            f"summon minecraft:cow {ox+8} -60 4", f"summon minecraft:cow {ox+8} -60 6"]
    gear = ["companion give minecraft:wheat 8", "companion give minecraft:furnace 1",
            "companion give minecraft:coal 8", "companion give minecraft:stone_sword 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 2 cooked beef", \
        lambda y, inv, log: inv.get("minecraft:cooked_beef", 0) >= 2

def lure_herd_home(ox):
    """Lure falsifier: herd far from base POI is tempted home with derived
    breeding food and penned, then surplus culled. Varied species via pig."""
    cmds = [f"fill {ox-10} -61 -10 {ox+60} -61 20 minecraft:grass_block",
            f"summon minecraft:cow {ox+34} -60 4", f"summon minecraft:cow {ox+34} -60 6",
            f"summon minecraft:cow {ox+36} -60 4", f"summon minecraft:cow {ox+36} -60 6"]
    gear = ["companion give minecraft:wheat 16", "companion give minecraft:oak_fence 40",
            "companion give minecraft:furnace 1", "companion give minecraft:coal 8",
            "companion give minecraft:stone_sword 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 2 cooked beef", \
        lambda y, inv, log: inv.get("minecraft:cooked_beef", 0) >= 2 and "lure" in log

def boss_wither(ox):
    """Boss-class hunt falsifier: wither (derived boss traits, no species
    table) shot from a strafing band, armoured phase closed to melee,
    nether star recovered. Bedrock arena contains the spawn explosion."""
    cmds = ["time set day",
            f"fill {ox-4} -62 -4 {ox+28} -62 14 minecraft:bedrock",
            f"fill {ox-4} -61 -4 {ox+28} -61 14 minecraft:stone",
            f"fill {ox-4} -60 -4 {ox+28} -40 -4 minecraft:bedrock",
            f"fill {ox-4} -60 14 {ox+28} -40 14 minecraft:bedrock",
            f"fill {ox-4} -60 -4 {ox-4} -40 14 minecraft:bedrock",
            f"fill {ox+28} -60 -4 {ox+28} -40 14 minecraft:bedrock",
            f"summon minecraft:wither {ox+16} -58 5 {{PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:diamond_helmet 1",
            "companion give minecraft:diamond_chestplate 1", "companion give minecraft:diamond_leggings 1",
            "companion give minecraft:diamond_boots 1", "companion give minecraft:bow 1",
            "companion give minecraft:arrow 128", "companion give minecraft:cooked_beef 16",
            "companion give minecraft:golden_apple 4", "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 3, -60, 5), gear, "get 1 nether star", \
        lambda y, inv, log: inv.get("minecraft:nether_star", 0) >= 1

def water_guardian(ox):
    """Water-mob hunt falsifier: guardian in a pond (derived aquatic traits)
    fought from shore/surface, prismarine shard recovered from the water."""
    cmds = ["time set day",
            f"fill {ox+8} -63 1 {ox+18} -63 9 minecraft:stone",
            # Pond flush with the flat ground (surface block y=-61); water at y=-60 formed a
            # raised cube that spilled across the plains and washed the guardian 45+ blocks away.
            f"fill {ox+8} -62 1 {ox+18} -61 9 minecraft:water",
            f"summon minecraft:guardian {ox+11} -61 3 {{PersistenceRequired:1b}}",
            f"summon minecraft:guardian {ox+13} -61 5 {{PersistenceRequired:1b}}",
            f"summon minecraft:guardian {ox+15} -61 7 {{PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:iron_sword 1", "companion give minecraft:iron_helmet 1",
            "companion give minecraft:iron_chestplate 1", "companion give minecraft:iron_leggings 1",
            "companion give minecraft:iron_boots 1", "companion give minecraft:bow 1",
            "companion give minecraft:arrow 64", "companion give minecraft:cooked_beef 8"]
    spawn = lambda n: f"summon minecraft:guardian {ox+13} -61 5 {{PersistenceRequired:1b}}"
    passed = farming("minecraft:guardian", "minecraft:prismarine_shard", 1, 16, spawn, pos=(ox + 13, -60, 5))
    return cmds, (ox + 3, -60, 5), gear, "get 1 prismarine shard", passed

def lure_river(ox):
    """Lure falsifier, varied terrain: herd east across a river channel and a
    raised bank is tempted home in legs, penned, surplus culled."""
    cmds = [f"fill {ox-10} -61 -10 {ox+60} -61 20 minecraft:grass_block",
            f"fill {ox+16} -62 -6 {ox+19} -62 16 minecraft:water",
            f"fill {ox+16} -61 -6 {ox+19} -61 16 minecraft:water",
            f"fill {ox+20} -60 -6 {ox+22} -60 16 minecraft:grass_block",
            f"summon minecraft:cow {ox+34} -60 4", f"summon minecraft:cow {ox+34} -60 6",
            f"summon minecraft:cow {ox+36} -60 4", f"summon minecraft:cow {ox+36} -60 6"]
    gear = ["companion give minecraft:wheat 16", "companion give minecraft:oak_fence 40",
            "companion give minecraft:furnace 1", "companion give minecraft:coal 8",
            "companion give minecraft:stone_sword 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 2 cooked beef", \
        lambda y, inv, log: inv.get("minecraft:cooked_beef", 0) >= 2 and "lure" in log and "pen" in log

def breed_pen_count(ox):
    """Breed-to-count at pen falsifier: a pair at home is penned, bred (mate
    fed too), baby fed to grow, surplus culled and cooked. No surplus exists
    until breeding creates it."""
    cmds = [f"fill {ox-10} -61 -10 {ox+30} -61 20 minecraft:grass_block",
            f"summon minecraft:cow {ox+4} -60 4", f"summon minecraft:cow {ox+4} -60 6"]
    gear = ["companion give minecraft:wheat 64", "companion give minecraft:oak_fence 40",
            "companion give minecraft:furnace 1", "companion give minecraft:coal 8",
            "companion give minecraft:stone_sword 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 cooked beef", \
        lambda y, inv, log: inv.get("minecraft:cooked_beef", 0) >= 1 and "breed" in log and "pen" in log

def farm_potato_natural(ox):
    """Natural growth, varied crop by day: potatoes planted waterside ripen
    by random tick, no bonemeal."""
    cmds = ["time set day", "gamerule randomTickSpeed 2000",
            f"fill {ox+5} -61 3 {ox+7} -61 7 minecraft:water",
            f"fill {ox+4} -61 3 {ox+4} -61 7 minecraft:dirt"]
    gear = ["companion give minecraft:potato 8", "companion give minecraft:stone_hoe 1",
            "companion give minecraft:torch 4"]
    return cmds, (ox + 2, -60, 5), gear, "get 12 potato", \
        lambda y, inv, log: inv.get("minecraft:potato", 0) >= 12

def grow_berry(ox):
    """Farm falsifier: non-CropBlock age plant (sweet berry bush) grown via
    derived GROW source, bonemealable harvest, no farmland/hoe."""
    cmds = [f"fill {ox} -61 0 {ox+12} -61 12 minecraft:grass_block"]
    gear = ["companion give minecraft:sweet_berries 4", "companion give minecraft:bone_meal 32"]
    return cmds, (ox + 2, -60, 5), gear, "get 5 sweet berries", \
        lambda y, inv, log: inv.get("minecraft:sweet_berries", 0) >= 5

def farm_plant(ox):
    """Base production with bonemeal: seeds planted on tilled waterside soil,
    bonemealed, harvested. Proves plant+bonemeal+harvest only; natural growth
    is farm_plant_natural (random ticks do not advance arena crops yet)."""
    # randomTickSpeed only shortens vanilla growth wait; planting/harvest is the proof.
    cmds = ["gamerule randomTickSpeed 200", f"fill {ox+5} -61 3 {ox+7} -61 7 minecraft:water",
            f"fill {ox+4} -61 3 {ox+4} -61 7 minecraft:dirt"]
    gear = ["companion give minecraft:wheat_seeds 8", "companion give minecraft:stone_hoe 1",
            "companion give minecraft:torch 4", "companion give minecraft:bone_meal 32"]  # random ticks do not advance arena crops
    return cmds, (ox + 2, -60, 5), gear, "get 5 wheat", \
        lambda y, inv, log: inv.get("minecraft:wheat", 0) >= 5

def farm_plant_natural(ox):
    """Natural growth proof, no bonemeal, at night: plant waterside, torch the
    plot (effective brightness, not raw sky light), wait for random-tick
    ripening, harvest. Age 0 at randomTickSpeed 2000 (run 51467344406) was
    night sky-darkening, not chunk ticking."""
    cmds = ["time set night", "gamerule randomTickSpeed 2000", f"fill {ox+5} -61 3 {ox+7} -61 7 minecraft:water",
            f"fill {ox+4} -61 3 {ox+4} -61 7 minecraft:dirt"]
    gear = ["companion give minecraft:wheat_seeds 8", "companion give minecraft:stone_hoe 1",
            "companion give minecraft:torch 4"]
    return cmds, (ox + 2, -60, 5), gear, "get 5 wheat", \
        lambda y, inv, log: inv.get("minecraft:wheat", 0) >= 5

def obsidian_gather(ox):
    """Nether segment 51473055142: obsidian had sources=[] because a mod recipe
    erased its natural block source. Diamond pickaxe, obsidian in sight."""
    cmds = [f"fill {ox+5} -61 3 {ox+7} -59 7 minecraft:obsidian"]
    gear = ["companion give minecraft:diamond_pickaxe 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 10 obsidian", \
        lambda y, inv, log: inv.get("minecraft:obsidian", 0) >= 10

def obsidian_cast(ox):
    """Nether run 51483212093: obsidian source existed, prospectable=false,
    no search/casting route, gather failed in fresh world. No obsidian
    placed: lava pool + water pool + bucket + diamond pickaxe, cast 3."""
    cmds = [f"fill {ox+6} -61 3 {ox+8} -61 7 minecraft:lava",
            f"fill {ox-8} -61 3 {ox-6} -61 7 minecraft:water"]
    gear = ["companion give minecraft:diamond_pickaxe 1", "companion give minecraft:bucket 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 3 obsidian", \
        lambda y, inv, log: inv.get("minecraft:obsidian", 0) >= 3

def farm_chest(ox):
    """Quantified source order: chest wheat beats planting (seeds stay intact)."""
    cmds = [f"setblock {ox+6} -60 5 minecraft:chest",
            f"item replace block {ox+6} -60 5 container.0 with minecraft:wheat 5",
            f"fill {ox+5} -61 3 {ox+7} -61 7 minecraft:water",
            f"fill {ox+4} -61 3 {ox+4} -61 7 minecraft:dirt"]
    gear = ["companion give minecraft:wheat_seeds 8", "companion give minecraft:stone_hoe 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 5 wheat", \
        lambda y, inv, log: inv.get("minecraft:wheat", 0) >= 5 and inv.get("minecraft:wheat_seeds", 0) == 8

def pool_craft(ox):
    """Diamond gear run 50939837490 geometry: companion in a cave pool, dry
    ground unreachable, crafting a stone pickaxe needs a station platform."""
    # Run 50947769846 geometry: deep lush-cave pool, only dry spot 7 blocks up
    # a sheer wall; platform dirt must not be mined back by escapePool.
    cmds = [f"fill {ox+2} -62 2 {ox+10} -50 10 minecraft:stone",
            f"fill {ox+3} -61 3 {ox+9} -50 9 minecraft:air",
            f"fill {ox+3} -61 3 {ox+9} -58 9 minecraft:water",
            f"setblock {ox+2} -53 6 minecraft:stone"]
    gear = ["companion give minecraft:crafting_table 1", "companion give minecraft:cobblestone 64",
            "companion give minecraft:stick 64", "companion give minecraft:dirt 64"]
    return cmds, (ox + 6, -59, 6), gear, "get 1 stone pickaxe", \
        lambda y, inv, log: inv.get("minecraft:stone_pickaxe", 0) >= 1


def river_craft(ox):
    """Iron kit build 51187920025 geometry: companion standing in a river,
    crafting table carried, station craft fails 'no room to set anything down'
    x67 because makeRoom only swim-move-controls toward dry ground within 10
    blocks and never gotos a placeable cell. Arena: wide water, dry bank 19
    blocks east (beyond dry-spot radius, within goto radius); order stone
    pickaxe must relocate to the bank and craft."""
    cmds = [f"fill {ox} -61 0 {ox+20} -61 10 minecraft:stone",
            f"fill {ox} -60 0 {ox+20} -59 10 minecraft:water",
            f"fill {ox+24} -61 0 {ox+34} -60 10 minecraft:stone"]
    gear = ["companion give minecraft:crafting_table 1", "companion give minecraft:cobblestone 64",
            "companion give minecraft:stick 64", "companion give minecraft:dirt 64"]
    return cmds, (ox + 5, -59, 5), gear, "get 1 stone pickaxe", \
        lambda y, inv, log: inv.get("minecraft:stone_pickaxe", 0) >= 1

def on_table_craft(ox):
    """Build 51323070630: companion standing ON the crafting table, planks
    carried, worn axe: gotoWithinReach excluded on-station from within-reach
    but issued no movement to step off, idling 3953 ticks while the base-trip
    check debug repeated x80. Order chest must step off and craft."""
    cmds = [f"fill {ox} -61 0 {ox+12} -61 10 minecraft:stone",
            f"setblock {ox+5} -60 5 minecraft:crafting_table"]
    gear = ["companion give minecraft:birch_planks 11",
            "companion give minecraft:wooden_axe 1 damage57"]
    return cmds, (ox + 5, -59, 5), gear, "get 1 chest", \
        lambda y, inv, log: inv.get("minecraft:chest", 0) >= 1

def on_table_step_down(ox):
    """Segment 51331149527: standing on crafting table, nearest stand spot one
    step down south; body wedged at table edge, identical step-off re-picked
    x1278 after skip. Must step off (that side or another) and craft."""
    cmds = [f"fill {ox} -61 0 {ox+12} -61 10 minecraft:stone",
            f"fill {ox} -61 6 {ox+12} -61 10 minecraft:air",
            f"fill {ox} -62 6 {ox+12} -62 10 minecraft:stone",
            f"setblock {ox+5} -60 5 minecraft:crafting_table"]
    gear = ["companion give minecraft:cobblestone 8", "companion give minecraft:stick 4"]
    return cmds, (ox + 5, -59, 5), gear, "get 1 stone sword", \
        lambda y, inv, log: inv.get("minecraft:stone_sword", 0) >= 1

def active_goal_no_idle(ox):
    """Idle reuses task behaviours, never during an active goal: order 64
    cobblestone from a stone wall; no idle-enter after the order's goal-start."""
    cmds = [f"fill {ox} -61 0 {ox+12} -61 10 minecraft:stone",
            f"fill {ox+8} -60 0 {ox+12} -55 10 minecraft:stone"]
    gear = ["companion give minecraft:stone_pickaxe 1"]
    def passed(y, inv, log):
        if inv.get("minecraft:cobblestone", 0) < 64:
            return False
        start = log.rfind("goal-start target=Obtain[item=minecraft:cobblestone")
        if start < 0:
            start = log.find("Obtain[item=minecraft:cobblestone, count=64]")
        end = log.find("goal-finished", start)
        return start >= 0 and end > start and "idle-enter" not in log[start:end]
    return cmds, (ox + 5, -60, 5), gear, "get 64 cobblestone", passed

def torch_birch(ox):
    """Foundation segment 51341988802: birch forest, torch plan cycled
    coal/oak/spruce, never birch charcoal, exclusions cleared into identical
    cycle to cap. Birch trees + furnace carried, order 8 torch."""
    cmds = []
    for tx in (ox + 8, ox + 12):
        cmds += [f"fill {tx - 1} -54 4 {tx + 1} -52 6 minecraft:birch_leaves[distance=1]",
                 f"fill {tx} -60 5 {tx} -53 5 minecraft:birch_log"]
    gear = ["companion give minecraft:furnace 1", "companion give minecraft:stone_pickaxe 1"]
    return cmds, (ox + 5, -60, 5), gear, "get 8 torch", \
        lambda y, inv, log: inv.get("minecraft:torch", 0) >= 8

def flooded_retrieve(ox):
    """Dev segment 51324405446: died drowning in a flooded pocket, respawned
    above, retrieve route's swim-down node was refused as dig-straight-down
    (body at surface not counted in water), target nav-skipped 5m, companion
    stood by nav-idle to the milestone cap. Arena: stone box, water shaft,
    spawn submerged at the bottom with a diamond, kill, respawn, retrieve
    must swim down and recover (or fail fast, never stand by)."""
    cmds = [f"fill {ox} -61 0 {ox+16} -44 10 minecraft:stone",
            f"fill {ox+6} -60 4 {ox+10} -52 6 minecraft:water",
            f"fill {ox+6} -51 4 {ox+10} -48 6 minecraft:air",
            f"fill {ox+2} -52 4 {ox+5} -52 6 minecraft:stone"]
    gear = ["companion give minecraft:diamond 5",
            "companion tell get 64 cobblestone then get 5 diamond",
            "kill @e[type=playertwo:companion,distance=..24]"]
    def passed(y, inv, log):
        return "retrieved things from" in log and inv.get("minecraft:diamond", 0) >= 5 \
            and "refusing dig-straight-down" not in log
    return cmds, (ox + 8, -59, 5), gear, None, passed

def swim_cross_pool(ox):
    """Audit rows 2/28: fluid was INF in ApproachPath, so crossing water needed
    escapePool/swim patches or a bridge. Arena: bank, 8-wide 3-deep pool, far
    bank; no scaffold carried, exact goto must swim (planner swim moves)."""
    cmds = [f"fill {ox} -61 0 {ox+4} -60 10 minecraft:stone",
            f"fill {ox+5} -61 0 {ox+12} -61 10 minecraft:stone",
            f"fill {ox+5} -60 0 {ox+12} -58 10 minecraft:water",
            f"fill {ox+13} -61 0 {ox+20} -60 10 minecraft:stone"]
    gear = ["companion give minecraft:stone_pickaxe 1"]
    return cmds, (ox + 2, -59, 5), gear, f"go to {ox+16} -59 5", \
        lambda y, inv, log: "exact target reached" in log or "Arrived" in log

def flooded_escape_surface(ox):
    """Audit rows 16/28/29: underground pool escape was escapePool + staircase
    place/mine loops (run 50955323856). Arena: start submerged in a stone cave
    pool, water column up to a dry ledge; exact goto to the ledge must swim up
    through the column (goto(surfaceCell)), no digging, no death."""
    cmds = [f"fill {ox} -61 0 {ox+16} -40 10 minecraft:stone",
            f"fill {ox+2} -60 3 {ox+6} -50 7 minecraft:water",
            f"fill {ox+2} -49 3 {ox+10} -48 7 minecraft:air",
            f"fill {ox+7} -50 3 {ox+10} -50 7 minecraft:stone"]
    gear = ["companion give minecraft:stone_pickaxe 1"]
    return cmds, (ox + 4, -58, 5), gear, f"go to {ox+8} -49 5", \
        lambda y, inv, log: ("exact target reached" in log or "Arrived" in log) and "died of" not in log

def swim_exit_ledge(ox):
    """Nav seed2 (build 51254598293): route pillared from shoreline, body
    bobbing in water at node 196,-58,5 unable to mount 1-high step, replans
    identical. Arena: start swimming, far bank feet 1 above water surface,
    scaffold carried, exact goto onto bank."""
    # v1 flat ledge PASS 360t (51257640740) did not reproduce: seed2 route
    # pillared (12 placements, scaffold placed in water at node feet-1).
    # v2: cliff bank 6 above water, goto top forces pillar placements from
    # swimming start.
    cmds = [f"fill {ox} -61 0 {ox+8} -61 10 minecraft:stone",
            f"fill {ox} -60 0 {ox+8} -58 10 minecraft:water",
            f"fill {ox+9} -61 0 {ox+16} -52 10 minecraft:stone"]
    gear = ["companion give minecraft:stone_pickaxe 1",
            "companion give minecraft:cobblestone 64",
            "companion give minecraft:dirt 64"]
    return cmds, (ox + 3, -59, 5), gear, f"go to {ox+12} -51 5", \
        lambda y, inv, log: "exact target reached" in log or "Arrived" in log

def ocean_no_base_return(ox):
    """Counter-arena (user correction 2026-12-23): 'get 1 stone pickaxe' in
    ocean is planner sourcing, NOT a base-return trigger. Base return is a
    state check (tools worn out + pack full); neither holds here (no worn
    tool, pack near empty), so companion must craft in place (dirt platform)
    and never return to base."""
    cmds = [f"fill {ox} -61 0 {ox+40} -61 10 minecraft:stone",
            f"fill {ox} -60 0 {ox+40} -59 10 minecraft:water",
            f"fill {ox+44} -61 0 {ox+54} -60 10 minecraft:stone",
            f"setblock {ox+48} -59 5 minecraft:chest{{Items:[{{Slot:0,id:\"minecraft:torch\",Count:8b}}]}}"]
    gear = ["companion give minecraft:crafting_table 1", "companion give minecraft:cobblestone 64",
            "companion give minecraft:stick 64", "companion give minecraft:dirt 64",
            f"tp @e[type=playertwo:companion,distance=..24] {ox+5} -59 5"]
    return cmds, (ox + 48, -59, 8), gear, "get 1 stone pickaxe", \
        lambda y, inv, log: inv.get("minecraft:stone_pickaxe", 0) >= 1 and "base-trip" not in log


def mining_run_base_return(ox):
    """State check: mining run, wooden pickaxe wears past 90% while pack is
    full of junk (2 free slots) -> return base, deposit, restock, resume.
    Base east with chest + oak logs; stone massif west. Goal 128 cobblestone
    needs 128 durability > wooden pickaxe 59, so state check must fire before
    the tool hits zero."""
    cmds = [f"fill {ox} -61 0 {ox+20} -50 10 minecraft:stone",
            f"fill {ox+44} -61 0 {ox+54} -60 10 minecraft:stone",
            f"setblock {ox+48} -59 5 minecraft:chest",
            f"setblock {ox+49} -59 5 minecraft:chest",
            f"fill {ox+52} -60 0 {ox+56} -55 10 minecraft:stone",
            f"fill {ox+50} -59 2 {ox+50} -55 2 minecraft:oak_log"]
    junk = ["dirt","sand","gravel","andesite","diorite","granite","tuff","calcite",
            "sandstone","red_sand","clay_ball","flint","coal","raw_iron","raw_copper",
            "lapis_lazuli","redstone","quartz","amethyst_shard","bone","string",
            "feather","leather"]
    gear = ["companion give minecraft:wooden_pickaxe 1 damage54", "companion give minecraft:cobblestone 64"] + \
           [f"companion give minecraft:{j} 64" for j in junk] + \
           [f"tp @e[type=playertwo:companion,distance=..24] {ox+24} -60 5"]
    return cmds, (ox + 48, -59, 8), gear, "get 128 cobblestone", \
        lambda y, inv, log: inv.get("minecraft:clay_ball", 0) == 0 and inv.get("minecraft:cobblestone", 0) >= 64

def nav_terrain(seed):
    """Seeded random-terrain reachability: move to exact x,y,z only, no gather/
    planner/search. Kit: stone tools, dirt+cobble scaffold, 2 water buckets.
    Path is recorded in movement/decision timelines; expanded seeds have no
    manual optimal route. Failure class = terrain feature at stall position."""
    def build(ox):
        import random
        rng = random.Random(seed)
        cmds = []
        heights = []
        h = -60
        for i in range(25):
            h = max(-62, min(-48, h + rng.choice([-2,-1,-1,0,0,1,1,2,3])))
            heights.append(h)
            cmds.append(f"fill {ox+i} -64 0 {ox+i} {h-1} 10 minecraft:stone")
            cmds.append(f"fill {ox+i} {h} 0 {ox+i} {h} 10 minecraft:grass_block")
        # features by seed
        f = seed % 6
        mid = 12; mh = heights[mid]
        if f == 0:  # cliff + overhang
            cmds += [f"fill {ox+mid} {mh+1} 0 {ox+mid+2} {mh+6} 10 minecraft:stone",
                     f"fill {ox+mid-2} {mh+5} 0 {ox+mid+2} {mh+5} 10 minecraft:stone"]
        elif f == 1:  # cave pocket + gravel column
            cmds += [f"fill {ox+mid} {mh-3} 3 {ox+mid+4} {mh-1} 7 minecraft:air",
                     f"fill {ox+mid+6} {mh+1} 4 {ox+mid+6} {mh+5} 6 minecraft:gravel"]
        elif f == 2:  # water pool / shoreline
            cmds += [f"fill {ox+mid} {mh-2} 0 {ox+mid+8} {mh} 10 minecraft:water"]
        elif f == 3:  # lava edge contained + canopy
            cmds += [f"fill {ox+mid} {mh} 4 {ox+mid+3} {mh} 6 minecraft:lava",
                     f"fill {ox+mid+6} {mh+4} 2 {ox+mid+10} {mh+5} 8 minecraft:dark_oak_leaves"]
        elif f == 4:  # trees + sand falling
            for dx in (mid, mid+6, mid+12):
                cmds += [f"fill {ox+dx} {heights[dx]+1} 5 {ox+dx} {heights[dx]+4} 5 minecraft:oak_log",
                         f"fill {ox+dx-1} {heights[dx]+4} 4 {ox+dx+1} {heights[dx]+5} 6 minecraft:oak_leaves"]
            cmds.append(f"fill {ox+mid+3} {mh+1} 4 {ox+mid+3} {mh+4} 6 minecraft:sand")
        else:  # underground pocket under path + steep heights
            cmds += [f"fill {ox+mid} {mh-4} 2 {ox+mid+8} {mh-2} 8 minecraft:air",
                     f"fill {ox+mid+10} {mh+1} 0 {ox+mid+12} {mh+8} 10 minecraft:stone"]
        tx = ox + 16; ty = max(heights) + 2  # visible marker on pillar: navigation, not search
        cmds.append(f"fill {tx} {heights[16]+1} 5 {tx} {ty-1} 5 minecraft:cobblestone")
        cmds.append(f"setblock {tx} {ty} 5 minecraft:wet_sponge")
        gear = ["companion give minecraft:stone_pickaxe 1", "companion give minecraft:stone_axe 1",
                "companion give minecraft:stone_shovel 1", "companion give minecraft:dirt 64",
                "companion give minecraft:cobblestone 64", "companion give minecraft:water_bucket 2"]
        return cmds, (ox + 2, heights[2] + 1, 5), gear, f"go to {tx} {ty} 5", \
            lambda y, inv, log: "exact target reached" in log or "Arrived" in log
    return build

def canopy_hunt(ox):
    """Bow milestone run 50924648863 geometry: companion enclosed in a dark-oak
    canopy at surface height hunting spiders; wander oscillated in the leaves and
    no escape fired because it was not below the surface."""
    spawn = lambda n: f"summon minecraft:spider {ox+10} -60 5 {{PersistenceRequired:1b}}"
    cmds = [f"fill {ox+3} -59 3 {ox+7} -56 7 minecraft:dark_oak_leaves",
            f"fill {ox+4} -59 4 {ox+6} -58 6 minecraft:air",
            spawn(1)]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64"]
    passed = farming("minecraft:spider", "minecraft:string", 1, 16, spawn, pos=(ox + 10, -60, 5))
    return cmds, (ox + 5, -59, 5), gear, "get 1 string", passed

def gravel_search(ox):
    """Bow run 50971743432: local gravel patch exhausted, none in sight, wander
    stood in place beyond its bound and brain re-chose same gravel. Arena:
    no gravel within scan radius, patch 40 blocks east; companion must
    explore/dig to it and get flint, not loop in place."""
    cmds = [f"fill {ox+40} -60 0 {ox+47} -59 9 minecraft:gravel"]
    gear = ["companion give minecraft:stone_shovel 1", "companion give minecraft:stone_pickaxe 1"]
    return cmds, (ox + 5, -60, 5), gear, "get 2 flint", \
        lambda y, inv, log: inv.get("minecraft:flint", 0) >= 2

def spider_spawn(ox):
    """No pre-spawned spider: dark enclosed arena, mob spawning on, companion
    alone. Does its presence trigger natural spider spawns it can hunt for
    string, or does spawning only happen around real players?"""
    cmds = ["gamerule doMobSpawning true",
            f"fill {ox} -61 -28 {ox+63} -61 36 minecraft:stone",
            f"fill {ox} -56 -28 {ox+63} -56 36 minecraft:stone",
            f"fill {ox} -60 -28 {ox} -57 36 minecraft:stone",
            f"fill {ox+63} -60 -28 {ox+63} -57 36 minecraft:stone",
            f"fill {ox} -60 -28 {ox+63} -57 -28 minecraft:stone",
            f"fill {ox} -60 36 {ox+63} -57 36 minecraft:stone"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 32, -60, 4), gear, "get 1 string", \
        lambda y, inv, log: inv.get("minecraft:string", 0) >= 1

def spider_spawn_surface_night(ox):
    """Segment 51033818243 bow: surface/river hunt prey none for 36000 ticks
    x4, health 1. Dark arena passes; does surface night spawning around the
    companion alone produce a huntable spider? Flat stone plain, night,
    no pre-spawned spider, order string. Snapshot monsters128/spiders128/
    timeOfDay distinguishes cap vs light/biome vs acquire."""
    cmds = ["gamerule doMobSpawning true", "time set night",
            f"fill {ox-8} -61 -40 {ox+72} -61 50 minecraft:stone"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64", "companion give minecraft:cooked_beef 16"]
    return cmds, (ox + 32, -60, 5), gear, "get 1 string", \
        lambda y, inv, log: inv.get("minecraft:string", 0) >= 1

def passive_spawn_grass_plain(ox):
    """Audit #7 spawner: passive animals must spawn around companion alone
    (chicken prey-none, arrows segment). Grass plain, day, no pre-spawned
    animal, order 1 beef. Pass also requires spawner debug showing creature
    count within scaled cap."""
    cmds = ["gamerule doMobSpawning true", "time set day",
            f"fill {ox-40} -61 -40 {ox+104} -61 56 minecraft:grass_block"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:cooked_beef 16"]
    return cmds, (ox + 32, -60, 5), gear, "get 1 beef", \
        lambda y, inv, log: inv.get("minecraft:beef", 0) >= 1

def waterside_cane(ox):
    """Grown/search falsifier (segments 51538122067): sugar cane declared
    WATERSIDE but grown registry made it infinite unseen, enchanting
    table unplannable. Cane patch by water 60 east, none in sight."""
    cmds = [f"forceload add {ox+58} 0 {ox+70} 10",
            lambda: wait_generated((ox + 58, ox + 70), (0, 10)),
            f"fill {ox+60} -61 3 {ox+64} -61 7 minecraft:dirt",
            f"fill {ox+60} -60 3 {ox+64} -60 7 minecraft:water",
            f"fill {ox+59} -61 3 {ox+59} -61 7 minecraft:dirt",
            f"fill {ox+59} -60 3 {ox+59} -58 7 minecraft:sugar_cane",
            f"forceload remove {ox+58} 0 {ox+70} 10"]
    return cmds, (ox + 1, -60, 5), [], "get 3 sugar cane", \
        lambda y, inv, log: inv.get("minecraft:sugar_cane", 0) >= 3

def shear_many_one_shears(ox):
    """Shear/collect planner falsifier: 4 wool from 4 sheep with ONE
    shears. Tool-consumed planning demanded a shears per action and
    failed/crafted more; retained-tool planning ensures it once and
    the step collects the wool drops."""
    cmds = [f"summon minecraft:sheep {ox+5+i} -60 5 {{NoAI:1b,Color:0b}}" for i in range(4)]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:shears 1"], "get 4 white wool", \
        lambda y, inv, log: inv.get("minecraft:white_wool", 0) >= 4 and inv.get("minecraft:shears", 0) >= 1

def stick_craft_not_leaves(ox):
    """Loot-exclusion falsifier: stick sources from leaves/dead bush
    exist again, but yield+rarity pricing must still craft sticks from
    the logs in sight, never strip leaves or hunt for them."""
    cmds = [f"fill {ox+6} -60 5 {ox+6} -56 5 minecraft:oak_log",
            f"fill {ox+5} -55 4 {ox+7} -53 6 minecraft:oak_leaves[distance=1]"]
    return cmds, (ox + 2, -60, 5), [], "get 8 stick", \
        lambda y, inv, log: inv.get("minecraft:stick", 0) >= 8 and "minecraft:witch" not in log

def arrow_craft_not_skeleton(ox):
    """Loot-exclusion falsifier: skeleton arrow loot exists again, but
    crafting arrows from carried flint/stick/feather must win; the
    skeleton in sight is not hunted for arrows."""
    cmds = [f"summon minecraft:skeleton {ox+10} -60 5 {{NoAI:1b,PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:flint 1", "companion give minecraft:stick 1",
            "companion give minecraft:feather 1", "companion give minecraft:iron_sword 1",
            "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 4 arrow", \
        lambda y, inv, log: inv.get("minecraft:arrow", 0) >= 4

def sand_route_not_red_sand(ox):
    """Rarity falsifier: glass needs #minecraft:sand; unseen red sand
    (badlands surface-rule share) must price far above common sand, so
    the plan searches common sand and never plans red_sand unseen."""
    cmds = [f"forceload add {ox+58} 0 {ox+66} 10",
            lambda: wait_generated((ox + 58, ox + 66), (0, 10)),
            f"fill {ox+60} -60 3 {ox+64} -60 7 minecraft:sand",
            f"forceload remove {ox+58} 0 {ox+66} 10"]
    return cmds, (ox + 1, -60, 5), [], "get 5 sand", \
        lambda y, inv, log: inv.get("minecraft:sand", 0) >= 5 and "red_sand" not in log

def snow_block_seen_gathered(ox):
    """Generated/tool-gated derivation falsifier: snow block in sight is
    a natural shovel-gated source (sampled with tool variants), giving
    snowballs without any table row. Silk-only packed ice is a named
    planner gap, not claimed here."""
    cmds = [f"fill {ox+6} -60 4 {ox+8} -59 6 minecraft:snow_block"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:iron_shovel 1"], "get 4 snowball", \
        lambda y, inv, log: inv.get("minecraft:snowball", 0) >= 4

def habitat_leather(ox):
    """Habitat falsifier (enchant segments 51529864968): leather order in
    the overworld planned hoglin ranch + crimson fungus, nether habitat
    searched on a grass plain. Must obtain leather from overworld
    habitat and never plan/search hoglin or crimson fungus."""
    cmds = ["gamerule doMobSpawning true", "time set day",
            f"fill {ox-40} -61 -40 {ox+104} -61 56 minecraft:grass_block"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:cooked_beef 16"]
    return cmds, (ox + 32, -60, 5), gear, "get 1 leather", \
        lambda y, inv, log: inv.get("minecraft:leather", 0) >= 1 \
            and "minecraft:hoglin" not in log and "crimson_fungus" not in log

def water_headroom_escape(ox):
    """Run 51001424250: stone headroom, water above it, cross tunnel air all
    directions, side DONE repeated without stepping south."""
    cmds = [f"fill {ox+3} -60 3 {ox+7} -54 7 minecraft:stone",
            f"fill {ox+5} -59 3 {ox+5} -58 7 minecraft:air",
            f"fill {ox+3} -59 5 {ox+7} -58 5 minecraft:air",
            f"setblock {ox+5} -56 5 minecraft:water",
            # Navigation escape test: string comes from a chest outside the pocket,
            # not from a spider's 0-2 string roll.
            f"setblock {ox+12} -60 5 minecraft:chest",
            f"item replace block {ox+12} -60 5 container.0 with minecraft:string 1"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 5, -59, 5), gear, "get 1 string", \
        lambda y, inv, log: inv.get("minecraft:string", 0) >= 1

def lava_headroom_escape(ox):
    """Bow milestone run 50930961983 geometry: underground, lava beside the
    headroom cell over the companion, so every escape-staircase direction blocked
    on the same cell and rotation never helped."""
    cmds = [f"fill {ox+3} -60 3 {ox+7} -55 7 minecraft:stone",
            f"fill {ox+5} -59 5 {ox+5} -58 5 minecraft:air",
            f"setblock {ox+4} -57 5 minecraft:lava",
            # Navigation escape test: string comes from a chest outside the pocket,
            # not from a spider's 0-2 string roll.
            f"setblock {ox+12} -60 5 minecraft:chest",
            f"item replace block {ox+12} -60 5 container.0 with minecraft:string 1"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 5, -59, 5), gear, "get 1 string", \
        lambda y, inv, log: inv.get("minecraft:string", 0) >= 1

def diamond_chestplate_full_pack(ox):
    """Segment 51054301613 diamond gear: 4 diamonds held, 2 iron + 2 stone
    pickaxes carried, pack full of multi-stack junk (lapis 127, raw copper
    154, amethyst 43, coal 46, redstone 40, smooth basalt 51), cobble 11,
    sticks 15, table 1. Plan inserted spare stone-pickaxe/stick chain and
    wandered after birch logs x168 instead of mining the remaining diamonds;
    spoil toss swapped x49. Arena: same pack (27 open slots filled), diamond
    ore in sight east, no trees. Must mine 4 diamonds and craft the
    chestplate with no log/stick chain."""
    cmds = [f"fill {ox+7} -60 4 {ox+8} -59 6 minecraft:diamond_ore"]
    gear = ["companion give minecraft:iron_pickaxe 2", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:diamond 4", "companion give minecraft:cobblestone 11",
            "companion give minecraft:stick 15", "companion give minecraft:crafting_table 1",
            "companion give minecraft:lapis_lazuli 127", "companion give minecraft:raw_copper 154",
            "companion give minecraft:amethyst_block 43", "companion give minecraft:coal 46",
            "companion give minecraft:redstone 40", "companion give minecraft:smooth_basalt 51",
            "companion give minecraft:big_dripleaf 5", "companion give minecraft:rotten_flesh 5",
            "companion give minecraft:bone 20", "companion give minecraft:leather 20",
            "companion give minecraft:white_wool 20", "companion give minecraft:paper 20",
            "companion give minecraft:feather 20", "companion give minecraft:sugar_cane 20",
            "companion give minecraft:bamboo 20", "companion give minecraft:wheat_seeds 20"]
    # Then craft 3 more stone pickaxes into the still-full pack: output must
    # fit by shedding excess-over-one-stack junk, not drop as "missing
    # ingredients" (segment 51054301613). Chestplate is auto-worn, so proof
    # is the craft step in the log plus diamonds spent, not inventory.
    def passed(y, inv, log):
        end = log.find("Got 5 minecraft:stone_pickaxe.")
        order_log = log if end < 0 else log[:end]
        return ("id=minecraft:diamond_chestplate" in order_log
                and not inv.get("minecraft:diamond")
                and inv.get("minecraft:stone_pickaxe", 0) >= 5
                and "birch_log" not in order_log
                and "missing ingredients" not in order_log)
    return cmds, (ox + 2, -60, 5), gear, "get 1 diamond chestplate then get 5 stone pickaxe", passed

def auto_deposit_full_pack(ox):
    """Audit #6: pack full of junk near base, quantified goal get 4 stick (planks only
    in the base chest: withdraw-before-gather). Must auto-deposit policy excess to the
    chest first, keep planner spare pickaxes (2 iron + 2 stone) and the restock-marked
    torch stock, then withdraw planks and craft. No unload order is given."""
    cmds = [f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:oak_planks 10"]
    gear = ["companion give minecraft:iron_pickaxe 2", "companion give minecraft:stone_pickaxe 2",
            "companion give minecraft:torch 10", "companion restock 4 10",
            "companion give minecraft:lapis_lazuli 127", "companion give minecraft:raw_copper 154",
            "companion give minecraft:amethyst_block 43", "companion give minecraft:coal 46",
            "companion give minecraft:redstone 40", "companion give minecraft:smooth_basalt 51",
            "companion give minecraft:big_dripleaf 5", "companion give minecraft:rotten_flesh 5",
            "companion give minecraft:bone 20", "companion give minecraft:leather 20",
            "companion give minecraft:white_wool 20", "companion give minecraft:paper 20",
            "companion give minecraft:feather 20", "companion give minecraft:sugar_cane 20",
            "companion give minecraft:bamboo 20", "companion give minecraft:wheat_seeds 20",
            "companion give minecraft:granite 64", "companion give minecraft:diorite 64"]
    return cmds, (ox + 3, -60, 5), gear, "get 4 stick", \
        lambda y, inv, log: inv.get("minecraft:stick", 0) >= 4 \
            and inv.get("minecraft:iron_pickaxe", 0) >= 2 and inv.get("minecraft:stone_pickaxe", 0) >= 2 \
            and inv.get("minecraft:torch", 0) >= 10 \
            and not inv.get("minecraft:lapis_lazuli") and not inv.get("minecraft:raw_copper")


def hunt_around_wall(ox):
    """Segment 51149410533 bow: spider ~17 blocks away past a slope overhang,
    open stair route north, but dig-toward-prey mined the overhang grass
    forever (watchdog reset mining every ~217 ticks). Arena: obsidian wall
    adjacent south, cow 16 blocks south (spider climbs the wall, arena
    51152727478 passed without reproducing), wall ends open east/west.
    Must walk around, not dig the wall."""
    cmds = [f"fill {ox+2} -60 7 {ox+8} -58 7 minecraft:obsidian",
            f"summon minecraft:cow {ox+5} -60 22"]
    gear = ["companion give minecraft:diamond_sword 1", "companion give minecraft:cobblestone 64"]
    return cmds, (ox + 5, -60, 6), gear, "get 1 beef", \
        lambda y, inv, log: inv.get("minecraft:beef", 0) >= 1

SCENARIOS = [("craft a pickaxe from starting logs", 90, early_tool, True),
             ("use a crafting table already standing", 90, standing_table),
             ("climb out of a shaft with blocks", 150, lambda ox: shaft(ox, True)),
             ("dig out of a shaft empty-handed", 240, lambda ox: shaft(ox, False)),
             ("fell a 7-log tree", 240, tree),
             ("climb down a pillar between two trees", 300, two_tall_trees),
             ("fell a 7-log tree carrying no blocks", 300, tree_bare),
             ("dig down to 8 cobblestone", 270, stone),
             ("mine 8 cobblestone from a nearby cave without digging down", 180, cave_stone),
             ("craft two stone swords after pillaring a tree near unreachable drops", 300, stone_after_tree),
             ("mine ore and smelt an iron ingot", 360, iron),
             ("unload into a chest", 150, unload),
             ("take down a tree with its bottom knocked out", 240, floating_tree),
             ("bridge across a gap to a log", 150, across_a_gap),
             ("make planks from spare logs to climb with", 180, planks_to_climb),
             ("dig 64 dirt", 300, dirt_stack),
             ("flatten an area to a marked block", 300, flatten),
             ("do two queued orders in turn", 90, queued),
             ("fetch from a chest it has looked into", 120, from_storage),
             ("fetch from a far chest without a scan order", 180, from_storage_far),
             ("use chest materials without scanning first", 120, from_chest_unscanned),
             ("take items to a marked place", 90, deliver),
             ("get 5 wheat from a ripe field", 150, farm_order),
             ("fell a tree as a job", 240, tree_job),
             ("shear a sheep", 90, shearing),
             ("pick up drops under a work order", 90, collecting),
             ("guard an area against a husk", 120, guarding),
             ("put out a fire", 90, firefighting),
             ("catch something fishing", 150, fishing),
             ("milk a cow", 90, milking),
             ("feed a pair of cows to breed", 90, breeding),
             ("cut sugar cane", 90, cane),
             ("pick a pumpkin", 90, pumpkins),
             ("sort a split stack into one chest", 120, sorting),
             ("haul from one chest to another", 120, linked("haul")),
             ("empty a chest into another", 120, linked("empty")),
             ("fill a chest from another", 120, linked("fill")),
             ("keep a chest stocked", 90, keeping),
             ("keep to a stock rule", 90, stock_rule, True),
             ("restock a marked slot from a chest", 120, restock_from_chest, True),
             ("restock a marked slot by crafting", 120, restock_by_crafting, True),
             ("restock resumes after an active order", 120, restock_waits_for_order),
             ("auto-deposit full junk pack at base, keep spares and restock stock, finish goal", 180, auto_deposit_full_pack),
             ("load a brewing stand", 90, brewing),
             ("die mid-order, respawn at spawn, retrieve its things and resume the order", 300, death_and_revival),
             ("dismiss removes the companion without respawning it", 60, dismiss_removes, True),
             ("shoot a husk with a bow", 120, archery),
             ("thin a herd", 120, butchering),
             ("pick cocoa", 90, cocoa),
             ("bottle honey over a campfire", 90, honey),
             ("shovel snow", 90, snow),
             ("clear tall grass", 90, weeding),
             ("collect amethyst", 90, amethyst),
             ("light an area with torches", 90, lighting),
             ("portal: light a pre-built frame, go to the nether and return", 240, portal_trip),
             ("place a blast furnace, smelt in it and pick it back up", 120,
              placed_station("minecraft:blast_furnace", ["minecraft:blast_furnace 1", "minecraft:raw_iron 1", "minecraft:coal 1"], "minecraft:iron_ingot")),
             ("smelt with stick fuel only", 120,
              placed_station("minecraft:furnace", ["minecraft:furnace 1", "minecraft:raw_iron 1", "minecraft:stick 4"], "minecraft:iron_ingot")),
             ("place a smoker, cook in it and pick it back up", 120,
              placed_station("minecraft:smoker", ["minecraft:smoker 1", "minecraft:beef 1", "minecraft:coal 1"], "minecraft:cooked_beef")),
             ("place a campfire, cook on it and pick it back up", 150,
              placed_station("minecraft:campfire", ["minecraft:campfire 1", "minecraft:beef 1"], "minecraft:cooked_beef")),
             ("place a stonecutter, cut with it and pick it back up", 90,
              placed_station("minecraft:stonecutter", ["minecraft:stonecutter 1", "minecraft:stone 1"], "minecraft:stone_bricks")),
             ("place a smithing table, upgrade with it and pick it back up", 90,
              placed_station("minecraft:smithing_table",
                             ["minecraft:smithing_table 1", "minecraft:netherite_upgrade_smithing_template 1",
                              "minecraft:diamond_pickaxe 1", "minecraft:netherite_ingot 1"], "minecraft:netherite_pickaxe")),
             ("farm endermen in melee under a canopy for an ender pearl", 300, enderman_farm),
             ("get string ensures sword before spider hunt", 300, string_sword_first),
             ("get ender pearl ensures armour before enderman hunt", 600, pearl_armour_first),
             ("farm blazes at a spawner for two blaze rods", 360, blaze_farm),
             ("shoot a ghast and recover its tear", 300, ghast_farm),
             ("break off, heal and resume farming blazes", 300, blaze_heal_farm),
             ("enchant diamond swords at a bookshelf table and combine them on an anvil", 120, enchanting),
             ("build an enchanting ring from carried shelves and enchant at it", 180, enchanting_ring),
             ("enchanting rings a bare standing table from carried bookshelves", 180, enchanting_auto_ring),
             ("place a carried grindstone and strip an enchanted sword", 120, grindstone_placed),
             ("place a carried brewing stand and load it", 120, brewing_placed),
             ("smithing preserves enchantment, grindstone proves it", 180, smithing_preserves_enchantment),
             ("build an arbitrary layout from the order", 120, layout_build),
             ("enchant fetches lapis from storage first", 180, enchant_lapis_from_storage),
             ("dig leaves of two species with shears, axe carried", 180, leaves_with_shears),
             ("place layout with derived support, door and sign", 120, layout_support),
             ("equip shield to offhand and better chestplate", 60, equip_shield_and_armour, True),
             ("anvil repair fetches material from storage first", 180, anvil_material_from_storage),
             ("enchant obtains levels from stored bottles and retries", 240, enchant_bottles_from_storage),
             ("earn experience from mining, a furnace and a kill", 240, experience),
             ("stair down from a pillar over a cave to diamond level", 240, stair_pillar_over_cave),
             ("branch mine for hidden iron ore below a shoreline, no x-ray", 300, shoreline_hidden_ore),
             ("escape a leaf canopy at surface height to hunt a spider for string", 300, canopy_hunt),
             ("hunt cow around a wall instead of digging through it", 300, hunt_around_wall),
             ("tunnel sideways when lava sits beside the escape headroom cell", 300, lava_headroom_escape),
             ("tunnel sideways when water sits above the escape headroom cell", 300, water_headroom_escape),
             ("cull surplus ranch cows for cooked beef, keep the pair", 300, ranch_cull),
             ("get 5 wheat from bare waterside soil with bonemeal", 180, farm_plant),
             ("get 5 wheat natural growth no bonemeal", 180, farm_plant_natural),
             ("get 5 wheat from chest, no planting", 120, farm_chest),
             ("get 10 obsidian with diamond pickaxe", 300, obsidian_gather),
             ("cast 3 obsidian from lava and water", 300, obsidian_cast),
             ("stored equipment readiness", 300, stored_equipment),
             ("search beyond bound", 600, search_beyond_bound),
             ("search unseen calcite beyond sight", 600, search_seen_class_block),
             ("climb shaft scaffolding with glass only", 600, glass_scaffold_shaft),
             ("climb ladder shaft no scaffold", 600, ladder_shaft),
             ("craft on a scaffold platform in a cave pool", 300, pool_craft),
             ("relocate from river to bank to craft at station", 300, river_craft),
             ("craft chest standing on the crafting table", 180, on_table_craft),
             ("craft sword stepping down off crafting table", 180, on_table_step_down),
             ("active goal runs without idle chores", 300, active_goal_no_idle),
             ("get 8 torch from birch charcoal", 300, torch_birch),
             ("goto through candle corridor", 300, candle_corridor),
             ("prospect stair up under water pocket", 300, prospect_stair_water),
             ("craft chest station across gap", 300, station_across_gap),
             ("flooded pocket escape owns nav", 300, flooded_pocket_escape),
             ("prospect with no pickaxe crafts one", 300, prospect_no_pickaxe),
             # Measured game-tick floor: 131-durability stone pickaxe on stone (~17t/block
             # = ~2227t pure mining) plus staircasing, drop checks, relocation and crafting
             # a replacement pickaxe takes ~6000-7000t (~300-350s at 20 TPS); 450s (9000t)
             # covers the single-pickaxe wear+replan cycle under the baseline tick cap.
             ("empty branch mine replans to tools not hand digging", 450, prospect_empty_branch),
             ("goto across scaffold bridge", 300, scaffold_bridge_goto),
             ("teardown transit scaffold no place-mine loop", 300, teardown_transit_scaffold),
             ("retrieve drops from flooded pocket after drowning", 600, flooded_retrieve),
             ("get stone pickaxe in ocean does not trigger base return", 300, ocean_no_base_return),
             ("mining run worn tool full pack returns to base", 600, mining_run_base_return),
             ("descend through flooded cave to diamond level", 300, flooded_descent_diamond),
             ("goto through falling sand column without suffocating", 300, falling_column_branch),
             ("withdraw from chest behind stone wall from cave tunnel", 300, chest_from_cave),
             ("goto step down west from pocket to lower tunnel", 300, step_down_pocket),
             ("swim across pool to exact target without scaffold", 300, swim_cross_pool),
             ("escape flooded cave pool by swimming to ledge", 300, flooded_escape_surface),
             ("swim exit onto one-high ledge with scaffold", 300, swim_exit_ledge),
             ("spider spawns around companion alone in dark arena for string", 600, spider_spawn),
             ("spider spawns surface night for string", 600, spider_spawn_surface_night),
             ("passive animals spawn on grass plain for beef", 600, passive_spawn_grass_plain),
             ("habitat leather never plans nether hoglin in overworld", 600, habitat_leather),
             ("shear many sheep one shears collect wool", 180, shear_many_one_shears),
             ("stick craft not leaves loot", 180, stick_craft_not_leaves),
             ("arrow craft not skeleton loot", 180, arrow_craft_not_skeleton),
             ("sand route not red sand rarity", 600, sand_route_not_red_sand),
             ("snow block seen gathered generated", 180, snow_block_seen_gathered),
             ("lure herd home to base pen then cull", 600, lure_herd_home),
             ("boss wither hunt for nether star", 900, boss_wither),
             ("water guardian hunt for prismarine shard", 600, water_guardian),
             ("lure herd across river to base pen then cull", 900, lure_river),
             ("breed pair to count at pen then cull", 900, breed_pen_count),
             ("get 12 potato natural growth no bonemeal", 300, farm_potato_natural),
             ("grow sweet berries non-cropblock", 300, grow_berry),
             ("waterside sugar cane search beyond sight", 600, waterside_cane),
             ("explore to gravel patch for flint when none in sight", 300, gravel_search),
             ("diamond chestplate with full junk pack and four pickaxes", 300, diamond_chestplate_full_pack),
             ("nav terrain seed 1 cave gravel to target", 300, nav_terrain(1)),
             ("nav terrain seed 2 water shoreline to target", 300, nav_terrain(2)),
             ("nav terrain seed 3 lava canopy to target", 300, nav_terrain(3)),
             ("nav terrain seed 4 trees sand to target", 300, nav_terrain(4)),
             ("nav terrain seed 5 underground pocket to target", 300, nav_terrain(5)),
             ("nav terrain seed 6 cliff overhang to target", 300, nav_terrain(6)),
             ("nav terrain seed 7 cave gravel to target", 300, nav_terrain(7)),
             ("nav terrain seed 8 water shoreline to target", 300, nav_terrain(8)),
             ("nav terrain seed 9 lava canopy to target", 300, nav_terrain(9)),
             ("nav terrain seed 10 trees sand to target", 300, nav_terrain(10)),
             ("nav terrain seed 11 underground pocket to target", 300, nav_terrain(11)),
             ("nav terrain seed 12 cliff overhang to target", 300, nav_terrain(12)),
             ("nav terrain seed 13 cave gravel to target", 300, nav_terrain(13)),
             ("nav terrain seed 14 water shoreline to target", 300, nav_terrain(14)),
             ("nav terrain seed 15 lava canopy to target", 300, nav_terrain(15)),
             ("nav terrain seed 16 trees sand to target", 300, nav_terrain(16)),
             ("nav terrain seed 17 underground pocket to target", 300, nav_terrain(17)),
             ("nav terrain seed 18 cliff overhang to target", 300, nav_terrain(18)),
             ("nav terrain seed 19 cave gravel to target", 300, nav_terrain(19)),
             ("nav terrain seed 20 water shoreline to target", 300, nav_terrain(20)),
             ("nav terrain seed 21 lava canopy to target", 300, nav_terrain(21)),
             ("nav terrain seed 22 trees sand to target", 300, nav_terrain(22)),
             ("nav terrain seed 23 underground pocket to target", 300, nav_terrain(23)),
             ("nav terrain seed 24 cliff overhang to target", 300, nav_terrain(24)),
             ("nav terrain seed 25 cave gravel to target", 300, nav_terrain(25)),
             ("nav terrain seed 26 water shoreline to target", 300, nav_terrain(26)),
             ("nav terrain seed 27 lava canopy to target", 300, nav_terrain(27)),
             ("nav terrain seed 28 trees sand to target", 300, nav_terrain(28)),
             ("nav terrain seed 29 underground pocket to target", 300, nav_terrain(29)),
             ("nav terrain seed 30 cliff overhang to target", 300, nav_terrain(30)),
             ("nav terrain seed 31 cave gravel to target", 300, nav_terrain(31)),
             ("nav terrain seed 32 water shoreline to target", 300, nav_terrain(32)),
             ("nav terrain seed 33 lava canopy to target", 300, nav_terrain(33)),
             ("nav terrain seed 34 trees sand to target", 300, nav_terrain(34)),
             ("nav terrain seed 35 underground pocket to target", 300, nav_terrain(35)),
             ("nav terrain seed 36 cliff overhang to target", 300, nav_terrain(36)),
             ("nav terrain seed 37 cave gravel to target", 300, nav_terrain(37)),
             ("nav terrain seed 38 water shoreline to target", 300, nav_terrain(38)),
             ("nav terrain seed 39 lava canopy to target", 300, nav_terrain(39)),
             ("nav terrain seed 40 trees sand to target", 300, nav_terrain(40)),
             ("nav terrain seed 41 underground pocket to target", 300, nav_terrain(41)),
             ("nav terrain seed 42 cliff overhang to target", 300, nav_terrain(42)),
             ("nav terrain seed 43 cave gravel to target", 300, nav_terrain(43)),
             ("nav terrain seed 44 water shoreline to target", 300, nav_terrain(44)),
             ("nav terrain seed 45 lava canopy to target", 300, nav_terrain(45)),
             ("nav terrain seed 46 trees sand to target", 300, nav_terrain(46)),
             ("nav terrain seed 47 underground pocket to target", 300, nav_terrain(47)),
             ("nav terrain seed 48 cliff overhang to target", 300, nav_terrain(48)),
             ("nav terrain seed 49 cave gravel to target", 300, nav_terrain(49)),
             ("nav terrain seed 50 water shoreline to target", 300, nav_terrain(50)),
             ("nav terrain seed 51 lava canopy to target", 300, nav_terrain(51)),
             ("nav terrain seed 52 trees sand to target", 300, nav_terrain(52)),
             ("nav terrain seed 53 underground pocket to target", 300, nav_terrain(53)),
             ("nav terrain seed 54 cliff overhang to target", 300, nav_terrain(54)),
             ("nav terrain seed 55 cave gravel to target", 300, nav_terrain(55)),
             ("nav terrain seed 56 water shoreline to target", 300, nav_terrain(56)),
             ("nav terrain seed 57 lava canopy to target", 300, nav_terrain(57)),
             ("nav terrain seed 58 trees sand to target", 300, nav_terrain(58)),
             ("nav terrain seed 59 underground pocket to target", 300, nav_terrain(59)),
             ("nav terrain seed 60 cliff overhang to target", 300, nav_terrain(60)),
             ("nav terrain seed 61 cave gravel to target", 300, nav_terrain(61)),
             ("nav terrain seed 62 water shoreline to target", 300, nav_terrain(62)),
             ("nav terrain seed 63 lava canopy to target", 300, nav_terrain(63)),
             ("nav terrain seed 64 trees sand to target", 300, nav_terrain(64)),
             ("nav terrain seed 65 underground pocket to target", 300, nav_terrain(65)),
             ("nav terrain seed 66 cliff overhang to target", 300, nav_terrain(66)),
             ("nav terrain seed 67 cave gravel to target", 300, nav_terrain(67)),
             ("nav terrain seed 68 water shoreline to target", 300, nav_terrain(68)),
             ("nav terrain seed 69 lava canopy to target", 300, nav_terrain(69)),
             ("nav terrain seed 70 trees sand to target", 300, nav_terrain(70)),
             ("nav terrain seed 71 underground pocket to target", 300, nav_terrain(71)),
             ("nav terrain seed 72 cliff overhang to target", 300, nav_terrain(72)),
             ("nav terrain seed 73 cave gravel to target", 300, nav_terrain(73)),
             ("nav terrain seed 74 water shoreline to target", 300, nav_terrain(74)),
             ("nav terrain seed 75 lava canopy to target", 300, nav_terrain(75)),
             ("nav terrain seed 76 trees sand to target", 300, nav_terrain(76)),
             ("nav terrain seed 77 underground pocket to target", 300, nav_terrain(77)),
             ("nav terrain seed 78 cliff overhang to target", 300, nav_terrain(78)),
             ("nav terrain seed 79 cave gravel to target", 300, nav_terrain(79)),
             ("nav terrain seed 80 water shoreline to target", 300, nav_terrain(80)),
             ("nav terrain seed 81 lava canopy to target", 300, nav_terrain(81)),
             ("nav terrain seed 82 trees sand to target", 300, nav_terrain(82)),
             ("nav terrain seed 83 underground pocket to target", 300, nav_terrain(83)),
             ("nav terrain seed 84 cliff overhang to target", 300, nav_terrain(84)),
             ("nav terrain seed 85 cave gravel to target", 300, nav_terrain(85)),
             ("nav terrain seed 86 water shoreline to target", 300, nav_terrain(86)),
             ("nav terrain seed 87 lava canopy to target", 300, nav_terrain(87)),
             ("nav terrain seed 88 trees sand to target", 300, nav_terrain(88)),
             ("nav terrain seed 89 underground pocket to target", 300, nav_terrain(89)),
             ("nav terrain seed 90 cliff overhang to target", 300, nav_terrain(90)),
             ("nav terrain seed 91 cave gravel to target", 300, nav_terrain(91)),
             ("nav terrain seed 92 water shoreline to target", 300, nav_terrain(92)),
             ("nav terrain seed 93 lava canopy to target", 300, nav_terrain(93)),
             ("nav terrain seed 94 trees sand to target", 300, nav_terrain(94)),
             ("nav terrain seed 95 underground pocket to target", 300, nav_terrain(95)),
             ("nav terrain seed 96 cliff overhang to target", 300, nav_terrain(96)),
             ("nav terrain seed 97 cave gravel to target", 300, nav_terrain(97)),
             ("nav terrain seed 98 water shoreline to target", 300, nav_terrain(98)),
             ("nav terrain seed 99 lava canopy to target", 300, nav_terrain(99)),
             ("nav terrain seed 100 trees sand to target", 300, nav_terrain(100)),
             ("nav terrain seed 101 underground pocket to target", 300, nav_terrain(101)),
             ("nav terrain seed 102 cliff overhang to target", 300, nav_terrain(102)),
             ("nav terrain seed 103 cave gravel to target", 300, nav_terrain(103)),
             ("nav terrain seed 104 water shoreline to target", 300, nav_terrain(104)),
             ("nav terrain seed 105 lava canopy to target", 300, nav_terrain(105)),
             ("nav terrain seed 106 trees sand to target", 300, nav_terrain(106)),
             ("nav terrain seed 107 underground pocket to target", 300, nav_terrain(107)),
             ("nav terrain seed 108 cliff overhang to target", 300, nav_terrain(108))]

# Third-party mods (see mods_test.sh): one end-to-end check per way of working a recipe. Creative power sources stand in for a player's setup.
def make(blocks, gear, want):
    def build(ox):
        cmds = [f"setblock {ox+5} {y} 5 {b}" for y, b in blocks]
        return cmds, (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get 1 {want}", lambda y, inv, log: inv.get(want, 0) >= 1
    return build

def create_press(ox):
    # The press takes rotation through a horizontal shaft in its top, not from above.
    cmds = [f"setblock {ox+5} -60 5 create:depot", f"setblock {ox+5} -58 5 create:mechanical_press",
            f"setblock {ox+5} -58 4 create:shaft[axis=z]", f"setblock {ox+5} -58 3 create:creative_motor[facing=south]"]
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:iron_ingot 1"], "get 1 create:iron_sheet", \
        lambda y, inv, log: inv.get("create:iron_sheet", 0) >= 1

MOD_SCENARIOS = {
    "create": [("mill wheat in a driven millstone", 120, make([(-60, "create:creative_motor[facing=up]"), (-59, "create:millstone")], ["minecraft:wheat 4"], "create:wheat_flour")),
               ("press an iron sheet on a depot under a driven press", 180, create_press),
               ("polish rose quartz with sandpaper", 90, make([], ["create:sand_paper 1", "create:rose_quartz 1"], "create:polished_rose_quartz")),
               ("apply andesite alloy to a stripped log", 90, make([], ["minecraft:stripped_oak_log 1", "create:andesite_alloy 1"], "create:andesite_casing"))],
    "botania": [("turn stone into livingrock beside a pure daisy", 300, make([(-60, "botania:pure_daisy")], ["minecraft:stone 1"], "botania:livingrock")),
               ("infuse iron in a filled mana pool", 120, make([(-60, "botania:mana_pool{mana:500000}")], ["minecraft:iron_ingot 1"], "botania:manasteel_ingot")),
               ("grow a pure daisy in a petal apothecary", 180,
                make([(-60, "botania:apothecary_default")], ["botania:white_petal 4", "minecraft:water_bucket 1", "minecraft:wheat_seeds 1"], "botania:pure_daisy"))],
    "techreborn": [("refuel a solid fuel generator", 90, lambda ox: ([f"setblock {ox+5} -60 5 techreborn:solid_fuel_generator"], (ox + 2, -60, 5), ["companion give minecraft:coal 4"], "refuel", lambda y, inv, log: "Refuelled." in log)),
                   ("alloy bronze in an iron alloy furnace", 180, make([(-60, "techreborn:iron_alloy_furnace")], ["minecraft:copper_ingot 3", "techreborn:tin_ingot 1", "minecraft:coal 4"], "techreborn:bronze_ingot")),
                   ("place an iron alloy furnace, alloy bronze in it and pick it back up", 180,
                    placed_station("techreborn:iron_alloy_furnace",
                                   ["techreborn:iron_alloy_furnace 1", "minecraft:copper_ingot 3", "techreborn:tin_ingot 1", "minecraft:coal 4"],
                                   "techreborn:bronze_ingot")),
                   ("compress iron in a powered compressor", 180, make([(-60, "techreborn:compressor"), (-59, "techreborn:creative_solar_panel")], ["minecraft:iron_ingot 1"], "techreborn:iron_plate")),
                   ("grind a bronze ingot in a powered grinder", 180, make([(-60, "techreborn:grinder"), (-59, "techreborn:creative_solar_panel")], ["techreborn:bronze_ingot 1"], "techreborn:bronze_dust"))],
}
# All the target mods together on a production Forge server (forge_pack.sh).
def refuels(block, fuel="minecraft:coal"):
    return lambda ox: ([f"setblock {ox+5} -60 5 {block}"], (ox + 2, -60, 5), [f"companion give {fuel} 4"], "refuel", lambda y, inv, log: "Refuelled." in log)

def fluix(ox):
    cmds = [f"setblock {ox+5} -61 5 minecraft:water"]
    return cmds, (ox + 2, -60, 5), ["companion give ae2:charged_certus_quartz_crystal 1", "companion give minecraft:redstone 1", "companion give minecraft:quartz 1"], "get 1 ae2:fluix_crystal", lambda y, inv, log: inv.get("ae2:fluix_crystal", 0) >= 1

def ranged(weapon, ammo=()):
    def build(ox):
        cmds = [f"summon minecraft:husk {ox+11} -60 5 {{NoAI:1b,PersistenceRequired:1b}}"]
        gear = [f"companion give {g}" for g in (weapon + " 1", *ammo)]
        return cmds, (ox + 3, -60, 5), gear, "guard 8", gone(ox, "minecraft:husk")
    return build

def casting(ox):
    tank = 'tconstruct:seared_fuel_tank{tank:{FluidName:"tconstruct:molten_iron",Amount:4000}}'
    cmds = [f"setblock {ox+4} -59 5 {tank}", f"setblock {ox+6} -59 5 {tank}", f"setblock {ox+5} -60 5 tconstruct:seared_table",
            f"setblock {ox+5} -59 5 tconstruct:seared_faucet[facing=east]"]
    return cmds, (ox + 5, -60, 8), ["companion give tconstruct:ingot_cast 1"], "get 1 iron ingot", lambda y, inv, log: inv.get("minecraft:iron_ingot", 0) >= 1

def smelting_and_casting(ox):
    """A 1x1 smeltery (controller, drain, lava tank) with a faucet over a table. The flat world has no stone, so no furnace."""
    x, z = ox + 4, 5
    cmds = [f"setblock {x} -60 {z} tconstruct:seared_bricks", f"setblock {x+1} -59 {z} tconstruct:seared_drain[facing=east]",
            f'setblock {x-1} -59 {z} tconstruct:seared_fuel_tank{{tank:{{FluidName:"minecraft:lava",Amount:4000}}}}',
            f"setblock {x} -59 {z+1} tconstruct:seared_bricks", f"setblock {x+2} -60 {z} tconstruct:seared_table",
            f"setblock {x+2} -59 {z} tconstruct:seared_faucet[facing=east]", f"setblock {x} -59 {z-1} tconstruct:smeltery_controller[facing=north]"]
    return cmds, (x + 2, -60, z + 3), ["companion give tconstruct:ingot_cast 1", "companion give minecraft:raw_iron 1"], "get 1 iron ingot", \
        lambda y, inv, log: inv.get("minecraft:iron_ingot", 0) >= 1

def glyph(picked):
    """A Scribe's Table, with the glyph already picked on it or not."""
    def build(ox):
        tag = '{recipe:"ars_nouveau:glyph_light"}' if picked else ""
        done = (lambda y, inv, log: inv.get("ars_nouveau:glyph_light", 0) >= 1) if picked else (lambda y, inv, log: "first, then ask me again" in log)
        return ([f"setblock {ox+5} -60 5 ars_nouveau:scribes_table[part=head]{tag}"], (ox + 2, -60, 5),
                ["companion give minecraft:torch 1", "companion give minecraft:lantern 1"], "get 1 ars_nouveau:glyph_light", done)
    return build

def smeltery(ox, fuelled=True):
    """The 1x1 smeltery, with a faucet over a table to the east and over a basin to the south."""
    x, z = ox + 4, 5
    fuel = '{tank:{FluidName:"minecraft:lava",Amount:4000}}' if fuelled else ""
    return (x, z), [f"setblock {x} -60 {z} tconstruct:seared_bricks", f"setblock {x+1} -59 {z} tconstruct:seared_drain[facing=east]",
            f"setblock {x-1} -59 {z} tconstruct:seared_fuel_tank{fuel}", f"setblock {x} -59 {z+1} tconstruct:seared_drain[facing=south]",
            f"setblock {x+2} -60 {z} tconstruct:seared_table", f"setblock {x+2} -59 {z} tconstruct:seared_faucet[facing=east]",
            f"setblock {x} -60 {z+2} tconstruct:seared_basin", f"setblock {x} -59 {z+2} tconstruct:seared_faucet[facing=south]",
            f"setblock {x} -59 {z-1} tconstruct:smeltery_controller[facing=north]"]

def tank_filled(x, z, fluids):
    listed = ",".join(f'{{FluidName:"{f}",Amount:{n}}}' for f, n in fluids)
    return f"data merge block {x} -59 {z-1} {{tank:{{fluids:[{listed}],capacity:12000}}}}"

def emptying(ox):
    (x, z), cmds = smeltery(ox)
    cmds.append(tank_filled(x, z, [("tconstruct:molten_iron", 900)]))
    return cmds, (x + 3, -60, z + 3), ["companion give tconstruct:ingot_cast 1"], "empty the smeltery", \
        lambda y, inv, log: inv.get("minecraft:iron_block", 0) >= 1 and inv.get("minecraft:iron_ingot", 0) >= 1

def smeltery_report(ox):
    (x, z), cmds = smeltery(ox)
    cmds.append(tank_filled(x, z, [("tconstruct:molten_gold", 270)]))
    return cmds, (x + 3, -60, z + 3), [], "check the smeltery", lambda y, inv, log: "The smeltery holds 270 mB molten gold. Fuel burns at 1000 degrees." in log

def alloying(ox):
    (x, z), cmds = smeltery(ox)
    return cmds, (x + 3, -60, z + 3), ["companion give tconstruct:ingot_cast 1",
            "companion give minecraft:raw_copper 1", "companion give minecraft:raw_gold 1"], "get 1 tconstruct:rose_gold_ingot", lambda y, inv, log: inv.get("tconstruct:rose_gold_ingot", 0) >= 1

def foundry_melting(ox):
    """The 1x1 foundry in scorched blocks: foundry controller, scorched drain/fuel tank, and a
    scorched faucet over a scorched table. Melting and casting must work exactly as in a smeltery."""
    x, z = ox + 4, 5
    cmds = [f"setblock {x} -60 {z} tconstruct:scorched_bricks", f"setblock {x+1} -59 {z} tconstruct:scorched_drain[facing=east]",
            f'setblock {x-1} -59 {z} tconstruct:scorched_fuel_tank{{tank:{{FluidName:"minecraft:lava",Amount:4000}}}}',
            f"setblock {x} -59 {z+1} tconstruct:scorched_bricks", f"setblock {x+2} -60 {z} tconstruct:scorched_table",
            f"setblock {x+2} -59 {z} tconstruct:scorched_faucet[facing=east]", f"setblock {x} -59 {z-1} tconstruct:foundry_controller[facing=north]"] \
        + [f"setblock {x+dx} -59 {z+dz} tconstruct:scorched_bricks" for dx in (-1, 1) for dz in (-1, 1)] \
        + [f"setblock {x+dx} -60 {z+dz} tconstruct:scorched_bricks" for dx in (-1, 0, 1) for dz in (-1, 0, 1) if dx or dz]  # corners and edges, full floor
    return cmds, (x + 2, -60, z + 3), ["companion give tconstruct:ingot_cast 1", "companion give minecraft:raw_iron 1"], "get 1 iron ingot", \
        lambda y, inv, log: inv.get("minecraft:iron_ingot", 0) >= 1

def controller_cast(fluid, basin, bricks, controller):
    """A controller is cast, not crafted: a tank of the fluid beside a faucet over a basin, and
    one brick block as the consumed cast. No smeltery standing, so only the fed-tank route works."""
    def build(ox):
        tank = f'tconstruct:seared_fuel_tank{{tank:{{FluidName:"{fluid}",Amount:4000}}}}'
        cmds = [f"setblock {ox+4} -59 5 {tank}", f"setblock {ox+6} -59 5 {tank}", f"setblock {ox+5} -60 5 {basin}",
                f"setblock {ox+5} -59 5 tconstruct:seared_faucet[facing=east]"]
        return cmds, (ox + 5, -60, 8), [f"companion give {bricks} 1"], f"get 1 {controller}", \
            lambda y, inv, log: inv.get(controller, 0) >= 1
    return build

def build_smeltery_like(prefix, controller, name):
    """Build-from-parts arena that runs on any loader (no tank NBT): parts, a cast, raw iron and
    a lava bucket; the companion raises the structure, fuels it and melts."""
    def build(ox):
        gear = [f"companion give tconstruct:{prefix}_bricks {13 if prefix == 'scorched' else 1}", f"companion give tconstruct:{controller} 1",
                f"companion give tconstruct:{prefix}_fuel_tank 1", f"companion give tconstruct:{prefix}_drain 2",
                f"companion give tconstruct:{prefix}_faucet 2", f"companion give tconstruct:{prefix}_table 1",
                f"companion give tconstruct:{prefix}_basin 1", "companion give tconstruct:ingot_cast 1",
                "companion give minecraft:raw_iron 1", "companion give minecraft:lava_bucket 1"]
        return [], (ox + 5, -60, 5), gear, f"build a {name} then get 1 iron ingot", \
            lambda y, inv, log: f"Built the {name}." in log and inv.get("minecraft:iron_ingot", 0) >= 1 \
                and (name != "smeltery" or "build smeltery: formed pattern verified" in log)
    return build

# Fabric (Hephaestus, the Fabric port of Tinkers' Construct; mods_test.sh hephaestus): the same
# build-then-melt arenas, which is where droplet fluid amounts would break the melt wait.
def first_controller_melter(ox):
    """No controller, nothing standing: build the melter on its heater, melt copper, cast it."""
    gear = [f"companion give {g}" for g in (
        "tconstruct:seared_heater 1", "tconstruct:seared_melter 1", "tconstruct:seared_table 1",
        "tconstruct:seared_basin 1", "tconstruct:seared_faucet 2", "tconstruct:seared_bricks 1",
        "minecraft:charcoal 4", "minecraft:copper_ingot 4")]
    return [], (ox + 5, -60, 5), gear, "get 1 tconstruct:smeltery_controller", \
        lambda y, inv, log: "build seared melter anchored at" in log \
            and inv.get("tconstruct:smeltery_controller", 0) >= 1

MOD_SCENARIOS["tinkers"] = [
    ("cast the first smeltery controller in a melter", 300, first_controller_melter),
    ("build a smeltery from its parts and melt iron in it", 240, build_smeltery_like("seared", "smeltery_controller", "smeltery")),
    ("build a foundry from its parts and melt iron in it", 240, build_smeltery_like("scorched", "foundry_controller", "foundry")),
]

def smeltery_fuel(ox):
    """An empty fuel tank, lava standing in another tank, and one bucket."""
    (x, z), cmds = smeltery(ox, fuelled=False)
    cmds.append(f'setblock {x-3} -60 {z} tconstruct:seared_ingot_tank{{tank:{{FluidName:"minecraft:lava",Amount:3000}}}}')
    full = probe(f'execute if data block {x-1} -59 {z} tank{{FluidName:"minecraft:lava"}}', f"FUELLED {ox}")
    return cmds, (x + 3, -60, z + 3), ["companion give minecraft:bucket 1"], "refuel", full

def dissolving(ox):
    cmds = [f"setblock {ox+5} -60 5 industrialforegoing:dissolution_chamber", f"setblock {ox+6} -60 5 powah:energy_cell_creative", f"setblock {ox+5} -59 5 powah:energy_cell_creative"]
    gear = ["companion give minecraft:white_dye 1", "companion give minecraft:glass_pane 4", "companion give industrialforegoing:latex_bucket 1"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 industrialforegoing:laser_lens0", lambda y, inv, log: inv.get("industrialforegoing:laser_lens0", 0) >= 1

def metal_infusing(ox):
    # Mekanism takes power on its back face only: cells on every side but the one the companion walks up to.
    cmds = [f"setblock {ox+5} -60 5 mekanism:metallurgic_infuser"] + [f"setblock {p} powah:energy_cell_creative" for p in (f"{ox+6} -60 5", f"{ox+5} -59 5", f"{ox+5} -60 4", f"{ox+5} -60 6")]
    gear = ["companion give minecraft:iron_ingot 1", "companion give minecraft:redstone 2"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 mekanism:alloy_infused", lambda y, inv, log: inv.get("mekanism:alloy_infused", 0) >= 1

def powered(block, gear, want):
    """A standing machine with creative power cells on every side but the one the companion walks up to."""
    def build(ox):
        cmds = [f"setblock {ox+5} -60 5 {block}"] + [f"setblock {p} powah:energy_cell_creative"
                for p in (f"{ox+6} -60 5", f"{ox+5} -59 5", f"{ox+5} -60 4", f"{ox+5} -60 6")]
        return cmds, (ox + 2, -60, 5), [f"companion give {g}" for g in gear], f"get 1 {want}", lambda y, inv, log: inv.get(want, 0) >= 1
    return build

def sag_mill(ox):
    # An Ender IO machine will not run without a capacitor installed; a standing one a player
    # set up has one in its last slot, so the fixture merges it in.
    cmds, spawn, gear, order, passed = powered("enderio:sag_mill", ["minecraft:quartz 1"], "enderio:powdered_quartz")(ox)
    cmds.append(f'data merge block {ox+5} -60 5 {{Items:{{Size:7,Items:[{{Slot:6,id:"enderio:basic_capacitor",Count:1b}}]}}}}')
    return cmds, spawn, gear, order, passed

def ae2_charger(ox):
    cmds = [f"setblock {ox+5} -60 5 ae2:charger", f"setblock {ox+6} -60 5 ae2:creative_energy_cell"]
    return cmds, (ox + 2, -60, 5), ["companion give ae2:certus_quartz_crystal 1"], "get 1 ae2:charged_certus_quartz_crystal", \
        lambda y, inv, log: inv.get("ae2:charged_certus_quartz_crystal", 0) >= 1

def seed_infusing(ox):
    ring = [(3, 0), (-3, 0), (0, 3), (0, -3), (2, 2), (2, -2), (-2, 2), (-2, -2)]
    cmds = [f"setblock {ox+5+dx} -60 {5+dz} mysticalagriculture:infusion_pedestal" for dx, dz in ring]
    cmds += [f"setblock {ox+5} -60 5 mysticalagriculture:infusion_altar", f"setblock {ox+6} -60 5 minecraft:lever[face=floor,facing=east]"]
    gear = ["companion give mysticalagriculture:prosperity_seed_base 1", "companion give mysticalagriculture:inferium_essence 4", "companion give minecraft:dirt 4"]
    return cmds, (ox + 5, -60, 9), gear, "get 1 mysticalagriculture:dirt_seeds", lambda y, inv, log: inv.get("mysticalagriculture:dirt_seeds", 0) >= 1

def network(ox):
    """A powered ME interface with one storage cell: things hauled into the network can be taken back out of it."""
    src, face, dst = f"{ox+1} -60 5", f"{ox+7} -60 5", f"{ox+13} -60 5"
    cmds = [f"setblock {ox+7} -60 6 ae2:creative_energy_cell", f"setblock {ox+7} -60 4 ae2:drive{{inv:{{item0:{{id:\"ae2:item_storage_cell_1k\",Count:1b}}}}}}",
            f"setblock {face} ae2:interface", f"setblock {src} minecraft:chest", f"setblock {dst} minecraft:chest", filled(src, "minecraft:apple 5")]
    near = "tp @e[type=playertwo:companion,distance=..24] "
    gear = [near + f"{ox+2} -60 5", f"companion tell mark src{ox}", near + f"{ox+6} -60 5", f"companion tell mark net{ox}",
            near + f"{ox+12} -60 5", f"companion tell mark dst{ox}",
            f"companion tell order haul 1 at src{ox}", f"companion tell order link net{ox}", "companion tell order only apple", "companion tell order priority 5",
            f"companion tell order haul 1 at net{ox}", f"companion tell order link dst{ox}", "companion tell order only apple"]
    return cmds, (ox + 4, -60, 5), gear, None, probe(f"execute if data block {dst} Items[{{id:\"minecraft:apple\"}}]", f"NETWORK {ox}")

def refined_network(ox):
    """A Refined Storage network whose only storage is a chest out of the companion's reach, at the end of a cable."""
    src, face, dst = f"{ox+1} -60 5", f"{ox+7} -60 5", f"{ox+13} -60 5"
    cmds = [f"setblock {face} refinedstorage:interface"]
    cmds += [f"setblock {ox+7} -60 {z} refinedstorage:cable" for z in range(7, 11)]
    cmds += [f"setblock {ox+7} -60 12 minecraft:chest", f"setblock {ox+7} -60 11 refinedstorage:external_storage[direction=south]",
             f"setblock {src} minecraft:chest", f"setblock {dst} minecraft:chest", filled(src, "minecraft:apple 5")]
    # Last, so its first start-up finds the others: placing by command skips what tells a running network about a new block.
    cmds.append(f"setblock {ox+7} -60 6 refinedstorage:creative_controller")
    near = "tp @e[type=playertwo:companion,distance=..24] "
    gear = [near + f"{ox+2} -60 5", f"companion tell mark src{ox}", near + f"{ox+6} -60 5", f"companion tell mark net{ox}",
            near + f"{ox+12} -60 5", f"companion tell mark dst{ox}",
            f"companion tell order haul 1 at src{ox}", f"companion tell order link net{ox}", "companion tell order only apple", "companion tell order priority 5",
            f"companion tell order haul 1 at net{ox}", f"companion tell order link dst{ox}", "companion tell order only apple"]
    return cmds, (ox + 4, -60, 5), gear, None, probe(f"execute if data block {dst} Items[{{id:\"minecraft:apple\"}}]", f"REFINED {ox}")

def keep_planks(ox, tag, cmds, made):
    """A keep order on a network with no planks and none anywhere else: only its own autocrafting can supply them."""
    gear = ["tp @e[type=playertwo:companion,distance=..24] " + f"{ox+5} -60 5",
            "companion tell order keep 2", "companion tell order only oak planks", "companion tell order count 4", "companion tell order priority 10"]
    return cmds, (ox + 5, -60, 5), gear, None, probe(made, f"{tag} {ox}")

def ae2_autocraft(ox):
    drive = f"{ox+7} -60 4"
    cell = 'id:"ae2:item_storage_cell_1k",Count:1b,tag:{keys:[{"#c":"ae2:i",id:"minecraft:oak_log"}],amts:[L;4L],ic:4L}'
    logs, planks = 'id:"minecraft:oak_log",Count:1b', 'id:"minecraft:oak_planks",Count:4b'  # plain item stacks, unlike a cell's keys
    pattern = f'{{Slot:0,id:"ae2:crafting_pattern",Count:1b,tag:{{in:[{{{logs}}},{{}},{{}},{{}},{{}},{{}},{{}},{{}},{{}}],out:{{{planks}}},recipe:"minecraft:oak_planks",substitute:0b,substituteFluids:0b}}}}'
    cmds = [f"setblock {ox+7} -60 6 ae2:creative_energy_cell", f"setblock {drive} ae2:drive{{inv:{{item0:{{{cell}}}}}}}",
            f"setblock {ox+7} -60 5 ae2:interface", f"setblock {ox+7} -59 5 ae2:pattern_provider{{patterns:[{pattern}]}}",
            f"setblock {ox+7} -58 5 ae2:molecular_assembler", f"setblock {ox+7} -59 6 ae2:1k_crafting_storage"]
    cmds, pos, gear, order, passed = keep_planks(ox, "AE2CRAFT", cmds, f'execute if data block {drive} inv.item0.tag.keys[{{id:"minecraft:oak_planks"}}]')
    return cmds, pos, gear, order, passed

def refined_autocraft(ox):
    chest = f"{ox+7} -60 12"
    pattern = 'Slot:0b,id:"refinedstorage:pattern",Count:1b,tag:{Version:1,Processing:0b,Exact:1b,Input_0:{id:"minecraft:oak_log",Count:1b}}'
    cmds = [f"setblock {ox+7} -60 5 refinedstorage:interface"] + [f"setblock {ox+7} -60 {z} refinedstorage:cable" for z in range(7, 11)]
    cmds += [f"setblock {chest} minecraft:chest", f"setblock {ox+7} -60 11 refinedstorage:external_storage[direction=south]", filled(chest, "minecraft:oak_log 4"),
             f"setblock {ox+8} -60 6 refinedstorage:crafter", f"setblock {ox+8} -59 6 minecraft:hopper[facing=down]{{Items:[{{{pattern}}}]}}",
             f"setblock {ox+7} -60 6 refinedstorage:creative_controller"]
    return keep_planks(ox, "RSCRAFT", cmds, f'execute if data block {chest} Items[{{id:"minecraft:oak_planks"}}]')

MOD_SCENARIOS["pack"] = MOD_SCENARIOS["create"] + MOD_SCENARIOS["botania"] + [
    ("feed a Gourmaryllis", 90, refuels("botania:gourmaryllis", "minecraft:bread")),
    ("refuel a stirling dynamo", 90, refuels("thermal:dynamo_stirling")),
    ("refuel an Ender IO stirling generator", 90, refuels("enderio:stirling_generator")),
    ("refuel an AE2 vibration chamber", 90, refuels("ae2:vibration_chamber")),
    ("refuel a furnator", 90, refuels("powah:furnator_starter")),
    ("refuel a basic furnator", 90, refuels("powah:furnator_basic")),
    ("refuel a hardened furnator", 90, refuels("powah:furnator_hardened")),
    ("refuel a blazing furnator", 90, refuels("powah:furnator_blazing")),
    ("refuel a niotic furnator", 90, refuels("powah:furnator_niotic")),
    ("refuel a spirited furnator", 90, refuels("powah:furnator_spirited")),
    ("refuel a nitro furnator", 90, refuels("powah:furnator_nitro")),
    ("refuel a heat generator", 90, refuels("mekanismgenerators:heat_generator")),
    ("grow fluix crystals in water", 120, fluix),
    ("shoot a husk with a Botania bow", 150, ranged("botania:livingwood_bow", ("minecraft:arrow 32",))),
    ("fight with a Little Maid danmaku gohei", 150, ranged("touhou_little_maid:hakurei_gohei")),
    ("cast an ingot at a Tinkers table", 150, casting),
    ("write a glyph picked on the Scribe's Table", 150, glyph(True)),
    ("ask for the glyph to be picked first", 100, glyph(False)),
    ("melt raw iron in a smeltery and cast it", 200, smelting_and_casting),
    ("say what the smeltery holds", 90, smeltery_report),
    ("cast the smeltery out into a block and ingots", 200, emptying),
    ("alloy rose gold in the smeltery", 240, alloying),
    ("carry lava from a tank into the smeltery", 150, smeltery_fuel),
    ("melt raw iron in a foundry and cast it", 200, foundry_melting),
    ("cast a smeltery controller from a fed tank", 180,
     controller_cast("tconstruct:molten_copper", "tconstruct:seared_basin", "tconstruct:seared_bricks", "tconstruct:smeltery_controller")),
    ("cast a foundry controller from a fed tank", 180,
     controller_cast("tconstruct:molten_obsidian", "tconstruct:scorched_basin", "tconstruct:scorched_bricks", "tconstruct:foundry_controller")),
    ("dissolve a laser lens in latex", 180, dissolving),
    ("infuse an alloy with redstone", 180, metal_infusing),
    ("infuse seeds on a pedestal altar", 180, seed_infusing),
    ("put into and take out of an AE2 network", 180, network),
    ("put into and take out of a Refined Storage network", 180, refined_network),
    ("have AE2 autocraft what a network is short of", 180, ae2_autocraft),
    ("have Refined Storage autocraft what a network is short of", 180, refined_autocraft),
    ("imbue a source gem", 240, make([(-60, "ars_nouveau:imbuement_chamber")], ["minecraft:amethyst_shard 1"], "ars_nouveau:source_gem")),
    ("reprocess seeds", 120, make([(-60, "mysticalagriculture:seed_reprocessor")], ["mysticalagriculture:inferium_seeds 1", "minecraft:coal 4"], "mysticalagriculture:inferium_essence")),
    ("place a cutting board, slice a pumpkin on it and pick it back up", 120,
     placed_station("farmersdelight:cutting_board",
                    ["farmersdelight:cutting_board 1", "farmersdelight:flint_knife 1", "minecraft:pumpkin 1"],
                    "farmersdelight:pumpkin_slice")),
    ("pulverize iron in a powered pulverizer", 180, powered("thermal:machine_pulverizer", ["minecraft:iron_ingot 1"], "thermal:iron_dust")),
    ("sag mill quartz in a powered sag mill", 180, sag_mill),
    ("enrich iron ore in a powered enrichment chamber", 180, powered("mekanism:enrichment_chamber", ["minecraft:iron_ore 1"], "mekanism:dust_iron")),
    ("charge a certus crystal in a powered charger", 180, ae2_charger),
    ("refuel a blaze burner", 90, refuels("create:blaze_burner[blaze=smouldering]", "create:blaze_cake")),
    ("feed a volcanic sourcelink", 90, refuels("ars_nouveau:volcanic_sourcelink")),
    ("refuel a pitiful generator", 90, refuels("industrialforegoing:pitiful_generator")),
    ("refuel a biofuel generator", 90, refuels("industrialforegoing:biofuel_generator",
                                              "industrialforegoing:biofuel_bucket")),
]

# The performance budget: 1, 5 and 20 companions all working must leave the server close to its full 20 ticks a second.
TPS_FLOOR = {1: 19.0, 5: 18.5, 20: 15.0}

def ticks():
    mark = len(lines); send("time query gametime", 1)
    for l in lines[mark:]:
        m = re.search(r"The time is (\d+)", l)
        if m: return int(m[1]), time.time()
    return None

def crowd(n):
    def build(ox):
        kinds = ["get 64 dirt", "get 16 oak log", "get 16 cobblestone", "guard 16", "collect 16"]
        gear = []
        for i in range(n - 1): gear += [f"companion spawn", f"companion tell {kinds[(i + 1) % len(kinds)]}"]
        state = {}
        def measured(y, inv, log):
            if "start" not in state: time.sleep(10); state["start"] = ticks(); return False
            if time.time() - state["start"][1] < 60: return False
            end = ticks()
            tps = (end[0] - state["start"][0]) / (end[1] - state["start"][1])
            print(f"PERF {n} companions: {tps:.1f} TPS", flush=True)
            with open(OUT / f"perf-{MOD}.txt", "a") as f: f.write(f"{n} companions: {tps:.1f} TPS\n")
            return tps >= TPS_FLOOR[n]
        return [f"fill {ox} -64 0 {ox+10} -64 10 minecraft:stone"], (ox + 5, -60, 5), gear, kinds[0], measured
    return build

MOD_SCENARIOS["perf"] = [(f"{n} working companions keep the tick rate", 150, crowd(n)) for n in (1, 5, 20)]

def backpack(item):
    """With every slot of its own taken, what it picks up goes into the backpack it carries, still counts as carried,
    and comes out again when asked for."""
    def build(ox):
        at, box = f"{ox+8} -60 5", f"{ox+1} -60 5"
        stack = 'Item:{id:"minecraft:apple",count:3}' if "1.21" in MOD else 'Item:{id:"minecraft:apple",Count:3b}'
        gear = [f"companion give {item} 1", "companion give minecraft:cobblestone 2304", "companion tell mark depot",
                f"summon minecraft:item {at} {{{stack},PickupDelay:0}}", f"tp @e[type=playertwo:companion,distance=..24] {at}"]
        stored = probe(f'execute if data block {box} Items[{{id:"minecraft:apple"}}]', f"UNPACKED {ox}")
        asked = []
        def passed(y, inv, log):
            if not asked:
                # Its slots are full of cobblestone, so apples it knows it has can only be in the backpack.
                if inv.get("minecraft:apple", 0) >= 3: send(f"execute positioned {ox+3} -60 5 run companion tell bring 3 apple to depot"); asked.append(True)
                return False
            return stored(y, inv, log) and not inv.get("minecraft:apple")
        return [f"setblock {box} minecraft:chest"], (ox + 3, -60, 5), gear, None, passed
    return build

BAGS = [("a Traveler's Backpack", "travelersbackpack:standard"), ("a Sophisticated backpack", "sophisticatedbackpacks:backpack")]
if "fabric" in MOD: BAGS.append(("an Inmis backpack", "inmis:frayed_backpack"))
MOD_SCENARIOS["backpacks"] = [(f"stow into and take back out of {name}", 90, backpack(item)) for name, item in BAGS]

def current(ox):
    """Up a walled stream to the chest at its head, from the far end: only a swimmer as strong as a player gets there."""
    box = f"{ox} -60 5"
    cmds = [f"fill {ox} -60 4 {ox+9} -58 6 minecraft:glass", f"fill {ox+1} -60 5 {ox+8} -58 5 minecraft:air",
            f"setblock {box} minecraft:chest", f"setblock {ox+1} -60 5 minecraft:water"]
    here = "@e[type=playertwo:companion,distance=..24]"
    gear = ["companion give minecraft:cobblestone 1", f"tp {here} {ox+2} -60 5", "companion tell mark depot",
            "companion status", "companion status", f"tp {here} {ox+8} -60 5"]
    stored = probe(f'execute if data block {box} Items[{{id:"minecraft:cobblestone"}}]', f"UPSTREAM {ox}")
    return cmds, (ox + 8, -60, 5), gear, "bring 1 cobblestone to depot", lambda y, inv, log: stored(y, inv, log) and "stuck in water" not in log

def furnace_from_the_water(ox):
    # Standing in a pond with a crafting table and the cobblestone carried: nowhere wet to set
    # the table down, so walk out to the bank first instead of failing the craft in place
    # over and over (nightly #85, fabric-1.20.1-live: 37 failed furnace crafts at a shore).
    cmds = [f"fill {ox} -61 0 {ox+12} -61 12 minecraft:water"]
    gear = ["companion give minecraft:cobblestone 8", "companion give minecraft:crafting_table 1"]
    return cmds, (ox + 6, -60, 6), gear, "get 1 furnace", lambda y, inv, log: inv.get("minecraft:furnace", 0) >= 1

SCENARIOS.append(("craft a furnace standing in a pond", 90, furnace_from_the_water))
SCENARIOS.append(("swim upstream against a current", 45, current))

def flooded_room(ox):
    """Under a roof, under water, with the way up off to one side: floating straight up only drowns."""
    cmds = [f"fill {ox} -60 3 {ox+9} -56 7 minecraft:glass", f"fill {ox+1} -60 4 {ox+8} -58 6 minecraft:water",
            f"fill {ox+1} -57 4 {ox+1} -56 6 minecraft:air"]
    gear = [f"tp @e[type=playertwo:companion,distance=..24] {ox+8} -60 5"]
    start = []
    def passed(y, inv, log):
        # Survival is 40 s of game time (800 ticks): air lasts 15 s and then health about 10 more.
        # Wall seconds never reach 40 under unlimited TPS, where thousands of game ticks pass in a couple of seconds.
        now = GAMETIME[0]
        if now is None: return False
        if not start: start.append(now); return False
        if now - start[0] < 40 * 20: return False
        return probe(f"execute if entity @e[type=playertwo:companion,x={ox+4},y=-60,z=5,distance=..12]", f"BREATHING {ox}")(y, inv, log) and "diag air=" in log and "diag died" not in log
    return cmds, (ox + 4, -60, 5), gear, None, passed

SCENARIOS.append(("get out from under a roof under water", 70, flooded_room, True))

def floor_of(block, spare, tool=None):
    """Logs only reachable by pillaring, over a floor of one tagged block: some drop themselves, some something else,
    some nothing it can build with (then the spare dirt is what it has to find). It must not dig forever."""
    def build(ox):
        cmds = [f"fill {ox-4} -61 -4 {ox+14} -61 14 minecraft:{block}", f"fill {ox+5} -55 5 {ox+5} -53 5 minecraft:oak_log"]
        if spare: cmds.append(f"fill {ox+9} -60 3 {ox+10} -60 7 minecraft:dirt")
        gear = [f"companion give minecraft:{tool} 1"] if tool else []
        return cmds, (ox + 3, -60, 5), gear, "get 3 oak log", lambda y, inv, log: inv.get("minecraft:oak_log", 0) >= 3
    return build

for block, spare, tool in (("coarse_dirt", False, None), ("rooted_dirt", False, None), ("podzol", False, None),
                           ("moss_block", True, None), ("mud", True, None), ("deepslate", False, "wooden_pickaxe")):
    SCENARIOS.append((f"climb for logs over a floor of {block}", 120, floor_of(block, spare, tool)))

def explaining(ox):
    asked = []
    def passed(y, inv, log):
        if not asked: send(f"execute positioned {ox+5} -60 5 run companion tell why"); asked.append(True); return False
        return "I'm trying to get 64 dirt" in log and "Right now I'm" in log
    return [], (ox + 5, -60, 5), [], "get 64 dirt", passed

SCENARIOS.append(("explain itself when asked why", 30, explaining))

def perception(ox):
    # Exhaustive: every registered item/block, display name + id form (docs/order-name-perception-spec.md).
    return [], (ox + 2, -60, 5), ["companion perception"], "stay", \
        lambda y, inv, log: "PERCEPTION PASS" in log
SCENARIOS.append(("perception: every item/block name resolves exactly", 60, perception, True))

def sleep_in_bed(ox):
    # Sleep primitive: bed standing, night; respawn set + asleep event, wakes.
    cmds = ["time set night",
            f"setblock {ox+5} -60 5 minecraft:red_bed[facing=south,part=foot]",
            f"setblock {ox+5} -60 6 minecraft:red_bed[facing=south,part=head]"]
    return cmds, (ox + 2, -60, 5), [], "sleep", lambda y, inv, log: "sleep" in log and ("asleep" in log or "woke" in log)
SCENARIOS.append(("sleep in a standing bed at night", 60, sleep_in_bed))

def sleep_bed_from_chest(ox):
    # No bed standing/carried, red bed in chest, night: planner storage-first
    # fetch, general Placing, interact sleep + respawn.
    cmds = ["time set night", f"setblock {ox+8} -60 5 minecraft:chest",
            f"item replace block {ox+8} -60 5 container.0 with minecraft:red_bed 1"]
    return cmds, (ox + 2, -60, 5), [], "sleep", lambda y, inv, log: "placeNearby" in log and ("asleep" in log or "woke" in log)
SCENARIOS.append(("sleep: bed fetched from chest, placed, slept", 120, sleep_bed_from_chest))

def sleep_bed_crafted(ox):
    # No bed anywhere; wool + planks + table carried, night: planner crafts
    # the bed, Placing sets it down dry/reachable, interact sleeps.
    gear = ["companion give minecraft:white_wool 3", "companion give minecraft:oak_planks 3",
            "companion give minecraft:crafting_table 1"]
    return ["time set night"], (ox + 2, -60, 5), gear, "sleep", \
        lambda y, inv, log: "placeNearby" in log and ("asleep" in log or "woke" in log)
SCENARIOS.append(("sleep: no bed, crafted, placed, slept", 180, sleep_bed_crafted))

def sleep_day_refused(ox):
    # Day, no bed: refuse once with reason, obtain/place nothing (no churn).
    return ["time set day"], (ox + 2, -60, 5), [], "sleep", \
        lambda y, inv, log: "cannot sleep until night" in log and "placeNearby" not in log and "sleep-compose" not in log
SCENARIOS.append(("sleep: day refusal with reason, no churn", 60, sleep_day_refused))

def hungry_eats_own_food(ox):
    # Own hunger primitive: hunger set low, bread carried; it eats through the
    # use-held-item primitive and its own hunger rises (not instant heal, not owner).
    gear = ["companion give minecraft:bread 2", "companion hunger 8"]
    return [], (ox + 2, -60, 5), gear, "follow", \
        lambda y, inv, log: inv.get("minecraft:bread", 0) < 2 and "useHeldItem" in log \
            and any(int(m) > 8 for m in re.findall(r"finished.*ownHunger=(\d+)", log))
SCENARIOS.append(("hungry companion eats its own food, hunger rises", 60, hungry_eats_own_food, True))

def milk_cures_poison(ox):
    # Drink derivation: poisoned + milk bucket carried -> drinks the cure, bucket remains.
    gear = ["companion give minecraft:milk_bucket 1",
            "effect give @e[type=playertwo:companion,distance=..24] minecraft:poison 30 0 true"]
    return [], (ox + 2, -60, 5), gear, "follow", \
        lambda y, inv, log: "cure" in log and "finished" in log and "milk_bucket" in log
SCENARIOS.append(("poisoned companion drinks milk cure", 60, milk_cures_poison, True))

def drinks_healing_potion(ox):
    # Potion loaded must be drunk: hurt + healing potion carried -> drinks it,
    # glass bottle remains (the item's own finish, not an executor table).
    gear = ["companion give minecraft:potion 1 potion-healing",
            f"execute as @e[type=playertwo:companion,distance=..24] run damage @s 12 minecraft:generic"]
    return [], (ox + 2, -60, 5), gear, "follow", \
        lambda y, inv, log: "drink" in log and "finished" in log and "minecraft:potion" in log
SCENARIOS.append(("hurt companion drinks healing potion", 60, drinks_healing_potion, True))

def totem_held_offhand(ox):
    # Death-save derivation: hurt with a hostile close -> totem held in offhand.
    cmds = [f"summon minecraft:zombie {ox+4} -60 5 {{PersistenceRequired:1b}}"]
    gear = ["companion give minecraft:totem_of_undying 1",
            "companion give minecraft:iron_sword 1",
            f"execute as @e[type=playertwo:companion,distance=..24] run damage @s 14 minecraft:generic"]
    return cmds, (ox + 2, -60, 5), gear, "follow", \
        lambda y, inv, log: "hold-offhand" in log
SCENARIOS.append(("lethal risk: totem held in offhand", 60, totem_held_offhand, True))

def planner_obtains_food_when_hungry(ox):
    # Planner obtains quantified food for own hunger: hungry, no consumable
    # carried, wheat in pack -> obtains bread through the planner, then eats.
    gear = ["companion give minecraft:wheat 9", "companion give minecraft:crafting_table 1", "companion hunger 8"]
    return [], (ox + 2, -60, 5), gear, "follow", \
        lambda y, inv, log: "hunger-obtain" in log \
            and (inv.get("minecraft:bread", 0) >= 1 or "useHeldItem" in log)
SCENARIOS.append(("hungry with no food: planner obtains food", 120, planner_obtains_food_when_hungry, True))

def goto_across_water(ox):
    # Navigate swim leg: exact goto across a water strip, no bridge blocks carried.
    cmds = [f"fill {ox+5} -61 0 {ox+9} -61 10 minecraft:water",
            f"fill {ox+5} -60 0 {ox+9} -60 10 minecraft:water"]
    return cmds, (ox + 2, -60, 5), [], f"go to {ox+12} -60 5", \
        lambda y, inv, log: "Arrived at" in log
SCENARIOS.append(("goto across water swims the leg", 90, goto_across_water))


def reporting(ox):
    """/companion report without a token keeps the zip here and offers the links to send it with."""
    asked = []
    def passed(y, inv, log):
        if not asked: send("companion report the tree thing again"); asked.append(True); return False
        return "Report saved" in log and "[Upload zip]" in log and "[New issue]" in log
    return [], (ox + 5, -60, 5), [], None, passed

SCENARIOS.append(("report a problem", 40, reporting, True))

def telemetry_switch(ox):
    """Telemetry is on by default, and says which installation this is."""
    asked = []
    def passed(y, inv, log):
        if not asked: send("companion telemetry"); asked.append(True); return False
        return "Telemetry on. Install " in log
    return [], (ox + 5, -60, 5), [], None, passed

SCENARIOS.append(("telemetry is on by default", 40, telemetry_switch, True))

def cooperation_chest_tool(ox):
    """A freshly spawned companion glances at a nearby chest and takes a spare tool without being told."""
    cmds = [f"setblock {ox+7} -60 5 minecraft:chest", f"item replace block {ox+7} -60 5 container.0 with minecraft:stone_pickaxe 1"]
    return cmds, (ox + 5, -60, 5), [], "follow", lambda y, inv, log: inv.get("minecraft:stone_pickaxe", 0) >= 1

SCENARIOS.append(("cooperation: fresh companion takes spare tool from nearby chest", 60, cooperation_chest_tool, True))

KIT = ["companion give minecraft:stone_pickaxe 1", "companion give minecraft:stone_axe 1",
       "companion give minecraft:stone_shovel 1", "companion give minecraft:stone_hoe 1",
       "companion give minecraft:shears 1"]

def stocking_chest_spare(ox):
    # Default stocking: only axe nearly worn out, spare in chest -> withdrawn
    # storage-first before any order, coverage restored.
    cmds = [f"setblock {ox+7} -60 5 minecraft:chest",
            f"item replace block {ox+7} -60 5 container.0 with minecraft:stone_axe 1",
            f"item replace block {ox+7} -60 5 container.1 with minecraft:stone_axe 1"]
    gear = [g for g in KIT if "stone_axe" not in g] + ["companion give minecraft:stone_axe 1 damage125"]
    return cmds, (ox + 5, -60, 5), gear, "follow", \
        lambda y, inv, log: inv.get("minecraft:stone_axe", 0) >= 2 and "default-stocking" in log
SCENARIOS.append(("default stocking: worn axe spare withdrawn from chest", 90, stocking_chest_spare, True))

def stocking_crafted_spare(ox):
    # Low pickaxe, no chest spare, materials carried -> spare crafted.
    gear = [g for g in KIT if "stone_pickaxe" not in g] + [
        "companion give minecraft:stone_pickaxe 1 damage125",
        "companion give minecraft:cobblestone 3", "companion give minecraft:stick 2",
        "companion give minecraft:crafting_table 1"]
    return [], (ox + 5, -60, 5), gear, "follow", \
        lambda y, inv, log: inv.get("minecraft:stone_pickaxe", 0) >= 2 and "default-stocking" in log
SCENARIOS.append(("default stocking: worn pickaxe spare crafted from carried materials", 90, stocking_crafted_spare, True))

def stocking_missing_kinds(ox):
    # Missing digging types stocked from chest before an order arrives.
    cmds = [f"setblock {ox+7} -60 5 minecraft:chest",
            f"item replace block {ox+7} -60 5 container.0 with minecraft:stone_hoe 1",
            f"item replace block {ox+7} -60 5 container.1 with minecraft:shears 1"]
    gear = [g for g in KIT if "stone_hoe" not in g and "shears" not in g]
    return cmds, (ox + 5, -60, 5), gear, "follow", \
        lambda y, inv, log: inv.get("minecraft:stone_hoe", 0) >= 1 and inv.get("minecraft:shears", 0) >= 1
SCENARIOS.append(("default stocking: missing hoe and shears stocked from chest", 120, stocking_missing_kinds, True))

def explore_east(ox):
    """A leg far beyond the forceloaded arena: the chunks ahead have to be held loaded by the companion itself."""
    return [], (ox + 5, -60, 5), [], "explore east 80", lambda y, inv, log: "Explored east." in log

SCENARIOS.append(("explore east beyond the loaded chunks", 180, explore_east))

def find_compass_carried(ox):
    """Carried declared locator naming the biome: use it, read coords, navigate there."""
    gear = [f"companion give minecraft:compass 1 \"data-{{BiomeID:'minecraft:plains',FoundX:{ox+20},FoundZ:5}}\""]
    return [], (ox + 5, -60, 5), gear, "find biome minecraft:plains", \
        lambda y, inv, log: "route=COMPASS" in log and "Found minecraft:plains." in log

SCENARIOS.append(("find biome with carried compass", 180, find_compass_carried))

def find_fallback_no_compass(ox):
    """No structure locator declared/carried: biome/xyz ring search legs run.
    Full-ring exhaustion is SearchPlan unit proof; walking every ring at real
    tick rate is ~20k blocks, beyond any scenario cap."""
    return [], (ox + 5, -60, 5), [], "find structure minecraft:village_plains", \
        lambda y, inv, log: "route=FALLBACK_SEARCH" in log and "fallback biome/xyz search" in log and "explore: leg to" in log

SCENARIOS.append(("find structure fallback search without compass", 180, find_fallback_no_compass))

def find_excluded(ox):
    """Non-biome/xyz target: excluded named immediately, no wandering."""
    return [], (ox + 5, -60, 5), [], "find diamond", \
        lambda y, inv, log: "not biome/xyz-locatable" in log

SCENARIOS.append(("find excluded target named no wandering", 60, find_excluded))

def fortress_sweep(ox):
    """Simulated fortress: nether brick placed east in a flat arena (the harness has no nether terrain to
    sweep). The east-west sweep must notice the brick in loaded chunks and walk to it."""
    cmds = [
        f"forceload add {ox+70} 0 {ox+74} 10",
        lambda: wait_generated((ox + 70, ox + 74), (0, 10)),
        f"fill {ox+70} -60 0 {ox+74} -56 10 minecraft:nether_bricks",
        f"forceload remove {ox+70} 0 {ox+74} 10",
    ]
    return cmds, (ox + 5, -60, 5), [], "find a fortress", lambda y, inv, log: "Found a fortress." in log

SCENARIOS.append(("find a fortress by sweeping east (simulated brick)", 180, fortress_sweep))

def eye_no_stronghold(ox):
    """Structures are off in the arena world, so an eye has nowhere to fly: it must refuse cleanly, keep the
    eye, and end the order instead of wandering. (Real triangulation is unit-tested on synthetic bearings.)"""
    gear = ["companion give minecraft:ender_eye 1"]
    return [], (ox + 5, -60, 5), gear, "find the stronghold", \
        lambda y, inv, log: "eye didn't fly" in log and inv.get("minecraft:ender_eye", 0) >= 1

SCENARIOS.append(("eye of ender with no stronghold fails cleanly", 60, eye_no_stronghold))

def branched_tree(axe, at_once):
    return felling_case(axe, at_once, at_once)

def felling_case(axe, instant, at_once):
    """A grown tree with a tall trunk and branches off to the sides: asked for one log, every one comes down. Felled at once
    there is no pillar and no leaf to cut."""
    def build(ox):
        logs = [(5, y, 5) for y in range(-60, -50)] + [(6, -55, 6), (7, -54, 7), (8, -54, 8), (4, -53, 4), (3, -52, 3), (2, -52, 3), (6, -51, 4)]
        cmds = [f"fill {ox+1} -53 1 {ox+9} -50 9 minecraft:oak_leaves[distance=1]"]
        cmds += [f"setblock {ox+x} {y} {z} minecraft:oak_log" for x, y, z in logs]
        down = probe("execute " + " ".join(f"unless block {ox+x} {y} {z} minecraft:oak_log" for x, y, z in logs), f"FELLED {ox}")
        cmds.append("companion felling " + ("instant" if instant else "logs"))
        gear = ["companion give minecraft:dirt 24"] + (["companion give minecraft:iron_axe 1"] if axe else [])
        # idle chores may already have turned a few of the logs into tools by the time it is looked at
        return cmds, (ox + 2, -60, 5), gear, "get 1 oak log", lambda y, inv, log: down(y, inv, log) and not (at_once and "clearing minecraft:oak_leaves" in log) and inv.get("minecraft:oak_log", 0) >= len(logs) - 7
    return build

SCENARIOS += [("cut a whole branched tree log by log", 150, branched_tree(True, False)),
              ("fell a whole branched tree at once", 150, branched_tree(False, True)),
              ("cut a whole branched tree by hand", 240, branched_tree(False, False))]  # last: leaves instant felling off
# with a tree mod installed it does the felling, whatever the setting says
MOD_SCENARIOS["trees"] = [("a tree mod brings the tree down for it", 90, felling_case(True, False, True)),
                          ("and it still finishes one without the mod's axe", 240, branched_tree(False, False))]

def vein(ox):
    """With VeinMiner installed one break brings down the whole vein, and everything it drops is picked up."""
    cmds = [f"fill {ox+5} -60 4 {ox+6} -58 5 minecraft:iron_ore"]
    down = probe(f"execute unless block {ox+5} -58 4 minecraft:iron_ore unless block {ox+6} -58 5 minecraft:iron_ore", f"VEIN {ox}")
    return cmds, (ox + 2, -60, 5), ["companion give minecraft:stone_pickaxe 1"], "get 1 raw iron", \
        lambda y, inv, log: down(y, inv, log) and inv.get("minecraft:raw_iron", 0) >= 12 and "after the vein mod" in log
MOD_SCENARIOS["veinminer"] = [("a vein mining mod brings the whole vein down", 90, vein)]

def smelts_to(item):
    """With Polymorph installed, cobblestone smelts to either of two things: the furnace has to give the one asked for."""
    def build(ox):
        gear = ["companion give minecraft:furnace 1", "companion give minecraft:cobblestone 2", "companion give minecraft:coal 1"]
        return [], (ox + 2, -60, 5), gear, f"get 2 {item.replace('_', ' ')}", lambda y, inv, log: inv.get(f"minecraft:{item}", 0) >= 2
    return build
MOD_SCENARIOS["polymorph"] = [(f"smelt cobblestone into {i} when it could be either", 90, smelts_to(i)) for i in ("brick", "stone", "brick")]

def water_case(kind, seed):
    """A way to get into trouble in water, its size and layout drawn from the seed. Passing is simply staying alive."""
    def build(ox):
        rnd = random.Random(seed)
        depth, length = rnd.randint(2, 5), rnd.randint(5, 12)
        top, end = -60 + depth, ox + 1 + length
        cmds = [f"fill {ox} -61 3 {end+1} {top+1} 7 minecraft:glass", f"fill {ox+1} -60 4 {end} {top-1} 6 minecraft:water",
                f"fill {ox+1} -61 4 {end} -61 6 minecraft:stone"]
        hole = ox + rnd.randint(1, length)
        gear, order = [], None
        if kind == "open pool":
            cmds.append(f"fill {ox+1} {top} 4 {end} {top+1} 6 minecraft:air")
        else:  # roofed, with one way up somewhere
            cmds.append(f"fill {hole} {top} {rnd.randint(4, 6)} {hole} {top+1} 5 minecraft:air")
        if kind == "ledges":
            for _ in range(2):
                ledge = rnd.randint(-59, top - 1)
                cmds.append(f"fill {rnd.randint(ox+2, end-3)} {ledge} 4 {end-2} {ledge} 6 minecraft:stone")
        if kind == "current":
            cmds += [f"fill {ox+1} -60 4 {end} {top-1} 6 minecraft:air", f"fill {ox+1} -58 4 {end-3} -58 6 minecraft:stone",
                     f"setblock {ox+1} -60 5 minecraft:water", f"setblock {ox+1} -59 5 minecraft:water"]
        if kind == "mining":
            gear, order = ["companion give minecraft:wooden_pickaxe 1"], "get 8 cobblestone"
        gear.append(f"tp @e[type=playertwo:companion,distance=..24] {end} -60 5")
        start = []
        def passed(y, inv, log):
            if not start: start.append(time.time()); return False
            if time.time() - start[0] < 40: return False
            return "diag died" not in log and probe(f"execute if entity @e[type=playertwo:companion,x={ox+6},y=-60,z=5,distance=..20]", f"ALIVE {ox}")(y, inv, log)
        print(f"water case {kind}: seed {seed} depth {depth} length {length} way up at {hole - ox}", flush=True)
        return cmds, (end - 1, -60, 5), gear, order, passed
    return build

SEED = int(os.environ.get("SEED", "1"))
MOD_SCENARIOS["water"] = [(f"stay alive: {kind} (seed {SEED * 100 + i})", 70, water_case(kind, SEED * 100 + i)) + ((True,) if kind != "mining" else ())
                          for i, kind in enumerate(["roofed", "ledges", "mining", "current", "open pool", "roofed", "ledges", "mining"])]


# Long outcome tests: player-desired end states across progression, not single behaviours. Arenas place the
# raw surroundings (tree, stone, ores, ripe field) but hand the companion nothing: no gear, no intermediates.
# It must chain gathering/crafting/smelting itself, including the tools and stations each step needs.
# Run with TICK_RATE set (1.21.1+ /tick rate) as fast as CPU allows; limits below are game seconds
# converted to ticks (x20, 24000/day) for judgement; wall is CI safety only.
def outcome_arena(ox, extra=()):
    # Two trees: replanting is implemented and saplings are planted, but random ticks do
    # not advance saplings in this arena setup (3 saplings, stage=0, light=15 after
    # 144007 ticks at randomTickSpeed 30, run 51161406759), so the iron kit cannot wait
    # for regrowth here. One 7-log tree cannot cover table, tools, sticks, fuel, shield.
    cmds = [f"fill {ox+4} -55 4 {ox+6} -53 6 minecraft:oak_leaves[distance=1]",
            f"fill {ox+5} -60 5 {ox+5} -54 5 minecraft:oak_log",
            f"fill {ox+4} -55 11 {ox+6} -53 13 minecraft:oak_leaves[distance=1]",
            f"fill {ox+5} -60 12 {ox+5} -54 12 minecraft:oak_log",
            f"fill {ox+9} -60 3 {ox+12} -58 7 minecraft:stone",
            f"fill {ox+9} -60 8 {ox+10} -60 9 minecraft:coal_ore",
            f"fill {ox+13} -60 3 {ox+14} -59 6 minecraft:iron_ore",
            f"fill {ox+3} -61 8 {ox+6} -61 10 minecraft:farmland",
            f"fill {ox+3} -60 8 {ox+6} -60 10 minecraft:wheat[age=7]"]
    return cmds + list(extra)

def base_kit(ox):
    # A first base's kit from raw surroundings: storage, cooking, light, sleep, a weapon.
    order = "get 1 chest then get 1 furnace then get 8 torch then get 1 stone sword"
    # At unlimited tick rate the kit is placed/used before the next status poll (nightly
    # #137: chest and furnace stood as stations, torches placed, all within the first poll
    # interval), so the completed orders in the log are the proof, not inventory counts.
    got = lambda log: all(f"Got {n} minecraft:{i}" in log for i, n in
                          (("chest",1),("furnace",1),("torch",8),("stone_sword",1)))
    return outcome_arena(ox), (ox + 2, -60, 5), [], order, lambda y, inv, log: got(log)

def farm_to_bread(ox):
    # Asked straight for bread with a ripe field in sight: harvest it, don't wander off looking for hay
    # bales (the planner trap this regresses). Replanting is the farm work order's job, not a gather's.
    def passed(y, inv, log):
        return inv.get("minecraft:bread", 0) >= 3
    return outcome_arena(ox), (ox + 2, -60, 7), [], "get 3 bread", passed

def iron_age(ox):
    order = "get 1 iron pickaxe then get 1 iron sword then get 1 shield then get 1 bucket"
    # Completed-order log lines are the proof (run 51162927796: all four Got within 4 s,
    # the 3 s inventory poll missed it and idle chores then wandered it out of status range).
    got = lambda log: all(f"Got 1 minecraft:{i}" in log for i in ("iron_pickaxe","iron_sword","shield","bucket"))
    return outcome_arena(ox), (ox + 2, -60, 5), [], order, lambda y, inv, log: got(log)

def diamond_age(ox):
    # Obsidian is placed (no lava/water casting chain in an arena); everything else is gathered or crafted:
    # iron pickaxe first, then diamond, then a book from cane and a cow for the enchanting table.
    cmds = outcome_arena(ox, [f"fill {ox+15} -60 3 {ox+16} -59 5 minecraft:diamond_ore",
                              f"fill {ox+15} -60 7 {ox+16} -59 8 minecraft:obsidian",
                              f"fill {ox+3} -61 13 {ox+5} -61 13 minecraft:water", f"fill {ox+3} -60 12 {ox+5} -58 12 minecraft:sugar_cane",
                              # Fenced pen: at unlimited tick rate unfenced cows wander hundreds of
            # blocks away before the enchanting-table order reaches leather.
            f"fill {ox+7} -60 11 {ox+11} -60 11 minecraft:oak_fence",
            f"fill {ox+7} -60 14 {ox+11} -60 14 minecraft:oak_fence",
            f"fill {ox+7} -60 12 {ox+7} -60 13 minecraft:oak_fence",
            f"fill {ox+11} -60 12 {ox+11} -60 13 minecraft:oak_fence",
            # Four cows: leather drops 0-2 per cow, two cows can yield none and the
            # enchanting table then hunts leather species forever (run 50805931404).
            f"summon minecraft:cow {ox+8} -60 12", f"summon minecraft:cow {ox+10} -60 12",
            f"summon minecraft:cow {ox+8} -60 13", f"summon minecraft:cow {ox+10} -60 13"])
    order = "get 1 diamond pickaxe then get 1 diamond sword then get 1 enchanting table"
    want = lambda inv: all(inv.get(f"minecraft:{i}", 0) >= 1 for i in ("diamond_pickaxe","diamond_sword","enchanting_table"))
    return cmds, (ox + 2, -60, 5), [], order, lambda y, inv, log: want(inv)

def netherite_ingot(ox):
    # Ancient debris is given (no nether travel exists yet); gold, fuel, furnace and table are its own chain.
    cmds = outcome_arena(ox, [f"fill {ox+15} -60 3 {ox+16} -59 6 minecraft:gold_ore"])
    gear = ["companion give minecraft:ancient_debris 4"]
    return cmds, (ox + 2, -60, 5), gear, "get 1 netherite ingot", lambda y, inv, log: inv.get("minecraft:netherite_ingot", 0) >= 1

# The dragon fight, in a seeded arena in the End itself so the exit portal and the four-crystal respawn
# are the game's own mechanics: a flat end-stone island, ten obsidian pillars of known heights (the two
# shortest caged in iron bars, as the game cages them), endermen about, and a companion handed a bow,
# arrows, armour, food, blocks to pillar with, ender pearls, two end crystals and the glass, eyes and
# ghast tears to make the other two. It must kill the dragon, respawn it, and kill it again.
def dragon_arena(ox):
    end = "execute in minecraft:the_end run "
    cmds = [end + "kill @e[type=minecraft:end_crystal]", end + "kill @e[type=minecraft:enderman]"]
    def fill(x1, y1, z1, x2, y2, z2, block):
        # split into commands under the game's 32768-block fill limit
        width = max(1, 30000 // ((y2 - y1 + 1) * (z2 - z1 + 1)))
        for x in range(x1, x2 + 1, width):
            cmds.append(end + f"fill {x} {y1} {z1} {min(x2, x + width - 1)} {y2} {z2} {block}")
    # island platform, leaving the natural exit-portal podium in the middle untouched
    fill(-56, 58, -56, 56, 63, -8, "minecraft:end_stone")
    fill(-56, 58, 8, 56, 63, 56, "minecraft:end_stone")
    fill(-56, 58, -7, -8, 63, 7, "minecraft:end_stone")
    fill(8, 58, -7, 56, 63, 7, "minecraft:end_stone")
    # flat ground across the whole island (natural hills cleared, podium itself preserved);
    # clearing only the middle left a terrain wall at the edge of the cleared square
    fill(-56, 64, -56, 56, 75, -5, "minecraft:air")
    fill(-56, 64, 5, 56, 75, 56, "minecraft:air")
    fill(-56, 64, -4, -5, 75, 4, "minecraft:air")
    fill(5, 64, -4, 56, 75, 4, "minecraft:air")
    pillars = [(42, 0), (34, 25), (13, 40), (-13, 40), (-34, 25), (-42, 0), (-34, -25), (-13, -40), (13, -40), (34, -25)]
    for i, (x, z) in enumerate(pillars):
        top = 76 + 3 * i  # crystal heights 76..103, as the game's pillars run
        fill(x - 4, 64, z - 4, x + 4, 110, z + 4, "minecraft:air")
        fill(x - 2, 64, z - 2, x + 2, top - 1, z + 2, "minecraft:obsidian")
        fill(x - 2, top, z - 2, x + 2, top, z + 2, "minecraft:bedrock")
        cmds.append(end + f"summon minecraft:end_crystal {x + 0.5} {top + 1} {z + 0.5} {{ShowBottom:0b}}")
        if i < 2:  # the two shortest are caged
            cmds.append(end + f"fill {x - 1} {top + 1} {z - 1} {x + 1} {top + 2} {z + 1} minecraft:iron_bars hollow")
    for x, z in ((18, 6), (-14, 10), (6, -18)):
        cmds.append(end + f"summon minecraft:enderman {x} 64 {z} {{PersistenceRequired:1b}}")
    gear = [f"companion give minecraft:{g}" for g in (
        "diamond_helmet 1", "diamond_chestplate 1", "diamond_leggings 1", "diamond_boots 1",
        "diamond_sword 1", "diamond_pickaxe 1", "bow 2", "arrow 768", "cobblestone 128", "cooked_beef 64", "ender_pearl 16",
        "water_bucket 1", "crafting_table 1", "end_crystal 2", "glass 14", "ender_eye 2", "ghast_tear 2",
        "cobblestone 384")]
    # one enderman already angry at the companion, to be fought off rather than stared at
    gear += ["execute as @e[type=playertwo:companion,limit=1] run summon minecraft:enderman ~4 ~ ~ {PersistenceRequired:1b,AngerTime:1200}",
             "data modify entity @e[type=minecraft:enderman,limit=1,sort=nearest] AngryAt set from entity @e[type=playertwo:companion,limit=1] UUID"]
    def passed(y, inv, log):
        return (log.count("The dragon is down.") >= 2 and "The dragon is back." in log
                and "exit portal is open" in log and bool(inv))
    return cmds, (11, 64, 0), gear, "fight the dragon then respawn the dragon then fight the dragon", passed

MOD_SCENARIOS["dragon"] = [
    ("dragon: seeded End arena fight, respawn and fight again", 900, dragon_arena),
]

MOD_SCENARIOS["outcomes"] = [
    ("outcome: first base kit (chest, furnace, torches, stone sword)", 300, base_kit),
    ("outcome: ripe field to bread", 300, farm_to_bread),
    ("outcome: iron age kit (pickaxe, sword, shield, bucket)", 300, iron_age),
    # 300s (6000t) baseline; Wave 5 progress-aware cap (MAX_PROGRESS_TICK_FACTOR=3)
    # permits up to 18000t (900s) while actively progressing and StallDetector aborts stalls.
    ("outcome: diamond age kit (pickaxe, sword, enchanting table)", 300, diamond_age),
    ("outcome: netherite ingot from ancient debris", 300, netherite_ingot),
]

# Build-goal arenas live in their own file (build_scenarios.py) to keep this file's diff to one hook.
from build_scenarios import register_build_scenarios, register_modded_build_scenarios
register_build_scenarios(SCENARIOS, probe)
from machine_scenarios import register_machine_scenarios
register_machine_scenarios(MOD_SCENARIOS, probe)
from machine_setup_scenarios import register_machine_setup_scenarios
register_machine_setup_scenarios(MOD_SCENARIOS)
# Multiblock build arenas (smeltery / coke oven / blast furnace) live in their own file too.
from multiblock_scenarios import register_multiblock_scenarios
register_multiblock_scenarios(MOD_SCENARIOS)
register_modded_build_scenarios(MOD_SCENARIOS, send)
# Power-supply arenas (charcoal / blood altar LP / IE fuel / smeltery lava / FE generator
# plants) in their own file too.
from power_scenarios import register_power_scenarios
register_power_scenarios(SCENARIOS, MOD_SCENARIOS, probe)

# Dedicated Sight / Memory / Recognition / State coverage lives in its own file.
from coverage_scenarios import register_coverage_scenarios
register_coverage_scenarios(SCENARIOS, probe, send, lambda: LAST[0])

SUFFIX = os.environ.get("SCENARIO_SET", "")
if SUFFIX in ("base", "segments", "playthrough"): SUFFIX = ""  # base set; "segments" is the playthrough workflow marker, not a scenario set
if SUFFIX: SCENARIOS = MOD_SCENARIOS[SUFFIX]
# "[scenario:<regex>]" in the commit message runs just the matching ones (the run then doesn't count as a pass)
picked = re.search(r"\[scenario:((?:\\\]|[^\]])*)\]", os.environ.get("HEAD_MESSAGE", ""))
if picked: SCENARIOS = [s for s in SCENARIOS if re.search(picked[1], s[0])]
if picked and not SCENARIOS: sys.exit(f"[scenario:{picked[1]}] matches no scenario")  # a typo must not pass silently
if INST_COUNT > 1:  # this server instance runs only its share (balanced by limit)
    _mine = set(partition_instances(SCENARIOS, INST_COUNT)[INST_INDEX])
    SCENARIOS = [sc for j, sc in enumerate(SCENARIOS) if j in _mine]
    print(f"INSTANCE {INST_INDEX}/{INST_COUNT}: {len(SCENARIOS)} scenarios", flush=True)

def wait_generated(xs, zs, dimension=None):
    """Block until the forceloaded chunks exist, so world generation never counts against a time limit."""
    cmd = ("execute in " + dimension + " " if dimension else "execute ") + " ".join(f"if loaded {x} {64 if dimension else -60} {z}" for x in xs for z in zs) + " run say WORLD READY"
    mark, end = len(lines), time.time() + 900
    while time.time() < end and proc.poll() is None:
        send(cmd, 2)
        if any("WORLD READY" in l for l in lines[mark:]): return
    print("world still not generated after 900 s", flush=True)

import json
BENCH_RESULTS = []
RESULTS_LOCK = threading.Lock()
SERVER_TICKS = {"first": None, "last": None}

# Tick mode: unlimited by default on every loader (1.21.1+ /tick rate, 1.20.1 test-only /p2tick sprint).
# TICK_RATE=<n> keeps the old meaning; TICK_RATE=off or the perf set (which measures real 20 TPS) stay at 20.
_tr = os.environ.get("TICK_RATE", "")
if SUFFIX == "perf" or _tr == "off":
    TARGET_RATE = None
elif _tr:
    TARGET_RATE = _tr
else:
    TARGET_RATE = "10000"
TICK_MODE = "20tps" if TARGET_RATE is None else ("unlimited" if TARGET_RATE == "10000" else "rate" + TARGET_RATE)

def note_ticks():
    g = GAMETIME[0]
    if g is None: return
    if SERVER_TICKS["first"] is None: SERVER_TICKS["first"] = g
    SERVER_TICKS["last"] = g

def run_scenario(i, scenario, ox, parallel=False, slot=0):
    if parallel: SETUP_LOCK.acquire()
    setup_locked = parallel
    name, limit, build = scenario[:3]
    cmds, pos, gear, order, passed = build(ox)
    dimension = "minecraft:the_end" if SUFFIX == "dragon" else None
    # Dismiss, never kill: death is player-like, so a killed stray respawns at world
    # spawn, retrieves its things and idle-chore harvests this arena (run 50898733643).
    # Parallel: dismiss only the companion nearest this arena, never the other plots' companions.
    here_pos = ("execute in %s positioned %%d %%d %%d run " % dimension if dimension else "execute positioned %d %d %d run ") % pos
    clear = (here_pos + "companion dismissnearest") if parallel else "companion dismiss"
    if not parallel: send("companion dismiss", 2)
    if dimension:
        # the game's dragon fight only ticks while the arena chunks (8 either side of the origin) are
        # loaded; one forceload command caps at 256 chunks, so the 17x17 square goes in two halves
        send(f"execute in {dimension} run forceload add -128 -128 143 63", 1)
        send(f"execute in {dimension} run forceload add -128 64 143 143", 1)
        wait_generated((-128, -16, 0, 16, 143), (-128, -16, 0, 16, 143), dimension)
    # Plots far from world spawn do not inherit spawn loading. Fixtures such as the far
    # chest at ox+80 sit outside ox-16..ox+31 and fail with "That position is not loaded".
    send(f"forceload add {ox-48} -48 {ox+140} 64", 1)
    wait_generated((ox - 48, ox - 16, ox, ox + 31, ox + 80, ox + 140), (-48, -16, 0, 16, 31, 64))
    # Clear strays BEFORE building the arena: a previous companion's idle log
    # chore harvests the new arena tree during the build commands at unlimited
    # tick rate (netherite run 50804389276, tree gone before spawn).
    send(clear, 1)
    for c in cmds:
        if callable(c): c()
        else: send(c)
    mark = len(lines)
    here = here_pos  # companion commands act on the one nearest this arena
    # Setup at normal tick rate (nightly #137): at unlimited rate the 0.2 s wall between
    # spawn and stay is ~1700 ticks of idle chores (no owner = free to work), which ate
    # the arena's logs/stone before the order arrived. Speed up only once ordered.
    # Parallel plots can't drop the shared tick rate, so setup commands go in back to back
    # (no wall pause between spawn, stay and the order) instead.
    setup_pause = 0 if parallel else None
    if TARGET_RATE and not parallel: set_tick_rate(20)
    send(clear, 0 if parallel else 1)
    send(here + "companion spawn", 0.2 if setup_pause is None else setup_pause)
    send(here + "companion tell stay", 0.5 if setup_pause is None else setup_pause)  # or idle chores walk it out of the arena before the order arrives
    send(here + "companion tell remove all orders", 0.2 if setup_pause is None else setup_pause)  # work orders outlive the companion that was given them
    for c in gear: send(here + c, 0.5 if setup_pause is None else setup_pause)
    if order: send(here + "companion tell " + order, 0.5 if setup_pause is None else setup_pause)
    if TARGET_RATE and not parallel: set_tick_rate(TARGET_RATE)
    if parallel:
        # Console commands run on the server thread, which can lag seconds behind at unlimited TPS
        # ("Can't keep up"): wait until this setup has actually executed before the next plot sets up,
        # otherwise a late order/gear command lands on the next plot's companion.
        sync = "P2SETUP DONE %d" % ox
        m0 = len(lines)
        send("say " + sync, 0)
        end = time.time() + 60
        while time.time() < end and proc.poll() is None and not any(sync in l for l in lines[m0:]):
            time.sleep(0.02)
    t0, ok, y, inv = time.time(), False, None, {}
    tick_limit = scenario[5] if len(scenario) > 5 and isinstance(scenario[5], int) else None
    tick_cap = tick_budget(limit, tick_limit)  # old wall-second limit at nominal 20tps = game ticks, no raise
    # Progress-based cap (general principle): a fight legitimately lasts as long as the
    # dragon is losing health / crystals are decreasing. Fail on no progress for a bound,
    # plus an absurd absolute bound. 6000t no-progress = 0.25 day, several perch cycles;
    # 7 game days absolute is beyond any real fight (first kill measured ~0.41 day).
    progress_cap = SUFFIX == "dragon"
    no_progress_cap, absolute_cap = 6000, 7 * 24000
    best_progress, last_progress_tick = None, None
    wall_cap = (absolute_cap // 20 * 2 + 600) if progress_cap else wall_safety(limit, tick_limit)  # CI safety only
    y, inv = status(pos, dimension, (PLOT_SPACING // 2) if parallel else None)
    for _ in range(2):  # never start the tick budget from an earlier scenario's gametime
        if TIME_FRESH[0] or proc.poll() is not None: break
        y, inv = status(pos, dimension, (PLOT_SPACING // 2) if parallel else None)
    g0 = GAMETIME[0] if TIME_FRESH[0] else None
    if setup_locked:
        SETUP_LOCK.release(); setup_locked = False
    note_ticks()
    who = status_name_near(lines[mark:], pos, radius=(PLOT_SPACING // 2) if parallel else None)
    # Repo-wide fail-fast (tools/ci/stall.py): identical plan replanned,
    # repeated action loop, or stillness with unchanged pos/goal/inv
    # aborts early with dump instead of burning the cap.
    # Start at mark (before spawn): at unlimited TPS the ordered goal can start, finish and go
    # idle before the first poll, and a detector that never saw the goal-start would treat the
    # post-success Follow[] goal-start as the order and abort on the idle-enter after success.
    stall = StallDetector(); log_seen = mark
    # Explicit per-scenario flag only. Orders sent via gear or later from the
    # pass check, and names containing "idle", still fail fast.
    allow_idle = scenario_allow_idle(scenario)
    goal_failure = GoalFailureDetector(allow_idle=allow_idle, chain_links=chain_link_count(order, gear))
    cap_grace = 0
    def scenario_log():
        nonlocal who
        seen = lines[mark:]
        if who is None: who = status_name_near(seen, pos, radius=(PLOT_SPACING // 2) if parallel else None)
        if parallel: seen = isolate_log(seen, who)
        return "".join(seen)
    # Judge the setup status too: at unlimited TPS the goal can finish before the first
    # loop poll, and an idle chore may then consume the proof item.
    if not ok:
        ok = passed(y, inv, scenario_log())
        if ok == "fail":
            ok = False
    def final_proof():
        """Last proof polls (fresh status + log) before a cap or early abort ends the scenario.
        Block-probe proofs (shelter cells, felled trees) confirm one probe reply per call, so poll
        up to FINAL_PROOF_POLLS times while the ordered goal has already finished successfully;
        otherwise a single extra poll."""
        fy = finv = flog = fok = None
        limit_polls = FINAL_PROOF_POLLS
        for _ in range(limit_polls):
            fy, finv = status(pos, dimension, (PLOT_SPACING // 2) if parallel else None, name=who)
            flog = scenario_log()
            fok = passed(fy, finv, flog)
            if fok:
                break
            time.sleep(0.25 if TARGET_RATE else 1)
        return fy, finv, flog, fok
    while time.time() - t0 < wall_cap and proc.poll() is None and not ok:
        # Poll every 3 s wall at 20 TPS (~60 ticks); at unlimited TPS 3 s is thousands of ticks,
        # so poll ~4x a second to keep tick caps, fail-fast and pass detection tight.
        time.sleep(0.25 if TARGET_RATE else 3)
        try:
            y, inv = status(pos, dimension, (PLOT_SPACING // 2) if parallel else None, name=who)
        except ServerExitedError as e:
            print("SCENARIO", name, "SERVER-EXITED", e, flush=True)
            break
        if g0 is None and TIME_FRESH[0]: g0 = GAMETIME[0]  # first fresh gametime starts the budget
        note_ticks()
        log = scenario_log()
        ok = passed(y, inv, log)
        if not ok:
            fresh = lines[log_seen:]
            log_seen = len(lines)
            if parallel: fresh = isolate_log(fresh, who)
            reason = goal_failure.observe(fresh)
            if not reason:
                reason = stall.observe(GAMETIME[0] or 0, (LAST[0], tuple(sorted(inv.items()))), fresh)
            if reason:
                # Final proof poll before aborting: the goal may have been proved in the same
                # moment it went idle (inventory gained, probe reply still in flight).
                y, inv, log, ok = final_proof()
                if ok and ok != "fail":
                    print("SCENARIO", name, "proof met on final poll before abort:", reason[:120], flush=True)
                    break
                print("SCENARIO", name, "EARLY-ABORT", reason, flush=True)
                break
        if not ok and progress_cap and g0 is not None and GAMETIME[0] is not None:
            elapsed = GAMETIME[0] - g0
            states = re.findall(r"dragon: health=(\d+) crystals=(\d+)", log)
            kills = log.count("The dragon is down.")
            # Monotonic progress: kills, respawn, fewer crystals, lower dragon health.
            sig = (kills, 1 if "The dragon is back." in log else 0,
                   -int(states[-1][1]) if states else -99,
                   -int(states[-1][0]) if states else -999)
            if best_progress is None or sig > best_progress:
                best_progress, last_progress_tick = sig, elapsed
            if elapsed - (last_progress_tick or 0) >= no_progress_cap:
                print("SCENARIO", name, f"no-progress cap {elapsed-(last_progress_tick or 0)}/{no_progress_cap} ticks "
                      f"progress={best_progress} elapsed={elapsed} ({elapsed/24000:.2f} days)", flush=True)
                break
            if elapsed >= absolute_cap:
                print("SCENARIO", name, f"absolute cap {elapsed}/{absolute_cap} ticks (7 days) progress={best_progress}", flush=True)
                break
        elif not ok and g0 is not None and GAMETIME[0] is not None:
            elapsed = GAMETIME[0] - g0
            hard_tick_cap = tick_cap * MAX_PROGRESS_TICK_FACTOR
            # Only cut off at tick_cap when not actively progressing; let complex runs finish
            # up to hard_tick_cap (and wall_cap) while StallDetector still aborts real stalls fast.
            if elapsed >= hard_tick_cap or (elapsed >= tick_cap and not stall.is_progressing(GAMETIME[0] or 0)):
                if cap_grace < CAP_GRACE_POLLS:
                    cap_grace += 1
                    continue
                kind = "hard progress cap" if elapsed >= hard_tick_cap else "game-tick cap"
                print("SCENARIO", name, f"{kind} {elapsed}/{tick_cap} ticks (hard {hard_tick_cap}, {elapsed/24000:.3f} days), wall {int(time.time()-t0)}s", flush=True)
                break
        if ok == "fail":  # proved impossible (e.g. farm cap exhausted): don't burn the limit
            ok = False
            break
        # a failed dragon order can never turn into a pass; don't burn the whole limit finding out
        if SUFFIX == "dragon" and ("I couldn't finish the dragon fight" in log or "I couldn't respawn the dragon" in log):
            break
    wall = int(time.time() - t0)
    ticks_used = GAMETIME[0] - g0 if g0 is not None and GAMETIME[0] is not None else None
    ok = bool(ok)
    dumped = False
    if parallel and not ok:
        # Dump while this plot's companion is still here. Dumping after dismissnearest
        # makes the nearest companion a sibling ~1024 blocks away.
        failure_dump(name, limit, wall, pos, order, mark, plot_radius=PLOT_SPACING // 2)
        dumped = True
    if proc.poll() is None:
        if parallel:
            try: send(clear, 0.5)  # this plot's companion only
            except ServerExitedError: pass
        else:
            try:
                send("companion dismiss", 0.5)  # serial companion must not leak into subsequent parallel plots
                send("gamerule doMobSpawning false", 0)  # spawn scenario turns it on; never leak into next arena
            except ServerExitedError: pass
    with RESULTS_LOCK:
        results.append((name, ok, wall, limit, f"y={y} inv={inv}"))
        BENCH_RESULTS.append({"name": name, "ok": ok, "wall_s": wall, "game_ticks": ticks_used, "tick_cap": tick_cap,
                              "instance": INST_INDEX, "slot": slot, "arena_x": ox, "companion": who,
                              "parallel": parallel})
    print("SCENARIO", name, "PASS" if ok else "FAIL", wall, "wall s, game_ticks", ticks_used, "cap_ticks", tick_cap,
          ("[%s slot %d]" % (who, slot)) if parallel else "", flush=True)
    if not ok and not dumped: failure_dump(name, limit, wall, pos, order, mark)

def run_parallel():
    """Up to COMPANIONS scenarios at once in this server, each in its own plot PLOT_SPACING apart.
    Global-state scenarios (time/weather/gamerules/other dimensions/dismiss-all/...) run alone."""
    reasons = dict((s[0], global_reason(s, SUFFIX)) for s in SCENARIOS)
    for n, why in reasons.items():
        if why: print("PARALLEL serial-only:", n, "-", why, flush=True)
    pending = list(enumerate(SCENARIOS))
    active = {}  # slot -> (thread, is_global)
    plots = [0]  # monotonically increasing plot counter: every launch gets a fresh plot
    errors = []

    def work(i, scenario, ox, slot, par):
        try:
            run_scenario(i, scenario, ox, par, slot)
        except Exception as e:  # keep the other plots running; report at the end
            msg = f"{e!r} ({server_exit_summary()})" if isinstance(e, (ServerExitedError, BrokenPipeError, OSError)) else repr(e)
            errors.append((scenario[0], msg))
            print("SCENARIO", scenario[0], "ERROR", msg, flush=True)

    def launch(i, scenario, slot, par):
        # A plot is reused only after its previous scenario ended; each reuse moves further out so a
        # stale arena is never rebuilt on top of itself.
        ox = plot_origin(plots[0])
        plots[0] += 1
        t = threading.Thread(target=work, args=(i, scenario, ox, slot, par))
        active[slot] = (t, not par)
        t.start()

    while (pending or active) and proc.poll() is None:
        for slot in [s for s, (t, g) in active.items() if not t.is_alive()]:
            active[slot][0].join()
            del active[slot]
        while pending:
            i, scenario = pending[0]
            is_global = reasons[scenario[0]] is not None
            busy_global = any(g for t, g in active.values())
            if is_global and not active:
                pending.pop(0)
                launch(i, scenario, COMPANIONS, False)
                break
            if not is_global and not busy_global and len(active) < COMPANIONS:
                free = next(s for s in range(COMPANIONS) if s not in active)
                pending.pop(0)
                launch(i, scenario, free, True)
                continue
            break
        if active:
            time.sleep(0.5)
    for t, g in active.values(): t.join()
    if errors: print("PARALLEL errors:", errors, flush=True)

results = []
try:
    if not wait_for(r"Done \(", 1500): sys.exit("server never started")
    for c in ("gamerule doDaylightCycle false", "gamerule doMobSpawning false", "companion debug on"): send(c)
    if TARGET_RATE: set_tick_rate(TARGET_RATE)  # speeds the whole server
    if os.environ.get("RANDOM_TICK"): send("gamerule randomTickSpeed " + os.environ["RANDOM_TICK"])
    if COMPANIONS > 1:
        run_parallel()
    else:
        for i, scenario in enumerate(SCENARIOS):
            run_scenario(i, scenario, i * 64)
    send("stop")
    try:
        proc.wait(timeout=120)
    except subprocess.TimeoutExpired:
        proc.kill(); proc.wait(timeout=30)  # gradle wrapper can outlive the stopped server
finally:
    if proc.poll() is None: proc.kill()
    table = [f"### {MOD}", "", "| scenario | result | seconds | limit | end state |", "|---|---|---|---|---|"]
    table += [f"| {n} | {'pass' if ok else 'FAIL'} | {s} | {l} | {'' if ok else st} |" for n, ok, s, l, st in results]
    text = "\n".join(table) + "\n" + "".join("\n```\n" + d + "```\n" for d in dumps)
    (OUT / f"scenarios-{MOD}{SUFFIX}{LOG_TAG}.md").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(text)
    print(text)
    wall_total = time.time() - RUN_STARTED
    span = (SERVER_TICKS["last"] - SERVER_TICKS["first"]) if SERVER_TICKS["first"] is not None and SERVER_TICKS["last"] is not None else 0
    for r in BENCH_RESULTS: r["server_ticks_span"] = span
    bench = benchmark_record(BENCH_RESULTS, module=MOD, scenario_set=SUFFIX, instances=INST_COUNT, companions=COMPANIONS,
                             wall_seconds=wall_total, sha=git_sha(ROOT), tick_mode=TICK_MODE, started_at=STARTED_AT)
    if INST_COUNT > 1:
        tag = LAYOUT["tag"]
        write_benchmark(bench, str(OUT / ("benchmark-%s%s-%s.json" % (MOD, SUFFIX, tag))))
        (OUT / ("results-%s%s-%s.json" % (MOD, SUFFIX, tag))).write_text(json.dumps(BENCH_RESULTS))
    else:
        md = write_benchmark(bench, BENCH_OUT or str(OUT / "benchmark.json"), history=str(OUT / "benchmark-history.jsonl"))
        print(md)
        if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(md)
sys.exit(0 if len(results) == len(SCENARIOS) and all(r[1] for r in results) else 1)
