#!/usr/bin/env python3
"""BENCHMARK ONLY: fair-race nav benchmark, OURS engine lane
(spike/nav-fair-race-ours, off feat/whole-chain-playthrough).
Same spec the other engine lanes implement identically:
- Deterministic arena builder: identical fill list every run/sample; sha256 of
  the canonical builder commands + in-world probe cells logged per sample.
  Arena region cleared and rebuilt between samples.
- Companion teleported to EXACT start coords+rotation (tp, yaw -90 east,
  pitch 0), Motion zeroed via data modify, verified via data get Pos/
  Rotation/Motion + companion status. Identical kit: fresh spawn (empty
  inventory) + stone pick/axe/shovel, dirt64, cobble64, water bucket2.
  Identical goal cell per arena.
- Timer: gametime at goal-issue tick (first goTo call, NAVGOAL) to exact
  arrival (companion block pos == goal cell, per-tick NAVTRACE). Caps in
  game ticks. Declared-arrival (engine says arrived short of the cell) is
  recorded separately and ends the sample after motion settles: exact
  arrival is the pass criterion, declared-but-short is an exact FAIL cause.
- 3 samples per arena; each + median + range reported.
- Arenas: wall, cliff, water, traverse40, underground (neg-Y), long500
  (existing nav-perf layouts/starts/goals) + city (~120 blocks A->B:
  streets, alley, stairs up/down, rooftop/plaza gap, doorways, stalls).
- Trace: per-tick NAVTRACE (pos/vel/ground/water/sprint/mining/approach)
  + event-stamped NAVEVENT (dig progress/broken, place, plan, arrived)
  + NAVPLAN (planning call wall ms). Phase breakdown per sample:
  (a) post-dig/place pause ticks: idle ticks after a broken/placed event
      before next move/dig/place tick;
  (b) diagonal movement: diagonal ticks + path length travelled vs
      straight-line start->goal distance (ratio);
  (c) movement speed while moving: blocks/tick median/p90/max/mean;
  (d) planning/replan wait: goal->first move/dig ticks, idle ticks not
      explained by (a), plan call count + total plan wall ms, route/
      splice/replan event counts.
  Plus moving/idle/digging/vertical/in-water tick counts, dig/place counts.
Benchmark only: nothing merged to dev/main/PR80, no release jar.
"""
import hashlib, json, math, os, pathlib, re, statistics, subprocess, sys, threading, time

ENGINE = "ours"
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / "fabric-1.20.1" / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "nav-fair-trace.on").write_text("on\n")  # enables NAVTRACE in EntityBody
(RUN / "server.properties").write_text(
    "level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\n"
    "generate-structures=false\nserver-port=25567\nsimulation-distance=10\nview-distance=10\n")

lines = []; lines_lock = threading.Lock(); t_proc = time.time()
env = dict(os.environ); env["NAV_FAIR_TRACE"] = "1"
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", ":fabric-1.20.1:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT, text=True, errors="replace", env=env)
def pump():
    with open(OUT / f"nav-fair-{ENGINE}.log", "w") as f:
        for line in proc.stdout:
            with lines_lock: lines.append(line)
            f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.3):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)
def snapshot():
    with lines_lock: return list(lines)
def wait_for(pattern, secs, since=0):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in snapshot()[since:]): return True
        time.sleep(0.3)
    return False
def gametime():
    mark = len(snapshot()); send("time query gametime", 0.6)
    for l in reversed(snapshot()[mark:]):
        m = re.search(r"The time is (\d+)", l)
        if m: return int(m[1])
    return None

KIT = [("minecraft:stone_pickaxe", 1), ("minecraft:stone_axe", 1),
       ("minecraft:stone_shovel", 1), ("minecraft:dirt", 64),
       ("minecraft:cobblestone", 64), ("minecraft:water_bucket", 2)]

# ---- deterministic arena builder -------------------------------------------
# A fill is (x1,y1,z1,x2,y2,z2,block). Builder emits vanilla fill commands,
# split so no command exceeds the 32768-block fill limit.
def fill_cmds(fills):
    cmds = []
    for (x1, y1, z1, x2, y2, z2, block) in fills:
        x1, x2 = min(x1, x2), max(x1, x2); y1, y2 = min(y1, y2), max(y1, y2); z1, z2 = min(z1, z2), max(z1, z2)
        dy, dz = y2 - y1 + 1, z2 - z1 + 1
        step = max(1, 32768 // (dy * dz))
        x = x1
        while x <= x2:
            xe = min(x + step - 1, x2)
            cmds.append(f"fill {x} {y1} {z1} {xe} {y2} {z2} {block}")
            x = xe + 1
    return cmds

def F(x1, y1, z1, x2, y2, z2, b): return (x1, y1, z1, x2, y2, z2, b)
def plat(ox, x1): return [(ox - 4, 63, -8, ox + x1, 63, 18, "minecraft:stone")]

def city_fills():
    """City course, origin (2000,64,0), start (2002,64,5), goal (2122,64,5):
    120 blocks east. Perimeter walls z=-8 and z=18 (y64-70, BEDROCK boundary; run 51241061697 showed PE digging through stone-brick perimeter and bypassing the course outside). Market stalls
    x10-27 (counters z2-3/z8-9 y64, posts, roofs y67, barrels in street
    z4-7). Cross wall x30 (z-7..17,y64-69) doorway z5 y64-65. Alley x31-51
    between solid buildings z-7..1 and z9..17 (y64-70), barrels/cobble in
    alley z2-8. Cross wall x52 doorway z6. Stairs x54-58 z4-6 up 1/step to
    rooftop A x59-78 (solid y64-68, stand y69). Rooftop gap x79-82 (street
    y64 below, enclosed pocket). Rooftop B x83-100 (stand y69). Stairs down
    x101-104 z4-6 to street. Cross wall x112 doorway z8. Market stalls
    x114-120. Goal x122. All coords relative +2000 x, y/z absolute."""
    ox = 2000; f = []
    R = lambda x1, y1, z1, x2, y2, z2, b: f.append(F(ox+x1, y1, z1, ox+x2, y2, z2, b))
    R(-4, 63, -12, 128, 63, 22, "minecraft:stone")                    # ground
    R(-4, 64, -8, 128, 70, -8, "minecraft:bedrock")                   # perimeter S (boundary)
    R(-4, 64, 18, 128, 70, 18, "minecraft:bedrock")                   # perimeter N (boundary)
    def stall(x1, x2):
        for z1, z2 in ((2, 3), (8, 9)):
            R(x1, 64, z1, x2, 64, z2, "minecraft:oak_planks")         # counter
            for px in (x1, x2):
                for pz in (z1, z2): R(px, 65, pz, px, 66, pz, "minecraft:oak_log")
            R(x1-1, 67, z1-1, x2+1, 67, z2+1, "minecraft:oak_planks") # roof
    stall(10, 16); stall(20, 26); stall(114, 120)
    for bx, bz in ((14, 5), (18, 6), (23, 5), (38, 3), (42, 7), (46, 4), (110, 6), (117, 5)):
        R(bx, 64, bz, bx, 64, bz, "minecraft:barrel")                 # crates
    R(30, 64, -7, 30, 69, 17, "minecraft:stone_bricks")               # cross wall 1
    R(30, 64, 5, 30, 65, 5, "minecraft:air")                          # doorway z5
    R(31, 64, -7, 51, 70, 1, "minecraft:stone_bricks")                # alley bldg S
    R(31, 64, 9, 51, 70, 17, "minecraft:stone_bricks")                # alley bldg N
    R(40, 64, 5, 40, 64, 5, "minecraft:cobblestone")                  # alley block
    R(52, 64, -7, 52, 69, 17, "minecraft:stone_bricks")               # cross wall 2
    R(52, 64, 6, 52, 65, 6, "minecraft:air")                          # doorway z6
    for i, x in enumerate(range(54, 59)):                             # stairs up
        R(x, 64, 4, x, 64+i, 6, "minecraft:stone")
    R(59, 64, -7, 78, 68, 17, "minecraft:stone_bricks")               # rooftop A (stand 69)
    # gap x79-82: street at y64 between rooftops
    R(83, 64, -7, 100, 68, 17, "minecraft:stone_bricks")              # rooftop B (stand 69)
    for i, x in enumerate(range(101, 105)):                           # stairs down
        R(x, 64, 4, x, 67-i, 6, "minecraft:stone")
    R(112, 64, -7, 112, 69, 17, "minecraft:stone_bricks")             # cross wall 3
    R(112, 64, 8, 112, 65, 8, "minecraft:air")                        # doorway z8
    return f

# name, origin_x, fills, start, goal, cap_ticks, clear_box, probes[(pos,block)]
ARENAS = [
    ("wall", 0, plat(0, 48) + [(8, 64, -4, 8, 67, 14, "minecraft:stone")],
     (2, 64, 5), (14, 64, 5), 2400, (-4, 64, -8, 48, 80, 18),
     [((8, 65, 5), "minecraft:stone"), ((2, 63, 5), "minecraft:stone"), ((14, 64, 5), "minecraft:air")]),
    ("cliff", 100, plat(100, 48) + [(110, 64, -4, 120, 69, 14, "minecraft:stone")],
     (102, 64, 5), (115, 70, 5), 2400, (96, 64, -8, 148, 82, 18),
     [((115, 69, 5), "minecraft:stone"), ((115, 70, 5), "minecraft:air")]),
    ("water", 200, plat(200, 48) + [(208, 61, -4, 215, 63, 14, "minecraft:stone"),
                                     (208, 64, -4, 215, 66, 14, "minecraft:water")],
     (202, 64, 5), (219, 64, 5), 2400, (196, 60, -8, 248, 80, 18),
     [((211, 65, 5), "minecraft:water"), ((219, 64, 5), "minecraft:air")]),
    ("traverse40", 300, plat(300, 48) + [(312, 62, -4, 313, 63, 14, "minecraft:air"),
                                          (324, 64, -4, 324, 66, 14, "minecraft:dirt")],
     (302, 64, 5), (342, 64, 5), 2400, (296, 60, -8, 348, 80, 18),
     [((324, 65, 5), "minecraft:dirt"), ((342, 64, 5), "minecraft:air")]),
    ("underground", 400, [(400, -64, 0, 424, -55, 10, "minecraft:stone"),
                          (402, -60, 4, 404, -58, 6, "minecraft:air"),
                          (420, -60, 4, 422, -58, 6, "minecraft:air")],
     (403, -60, 5), (421, -60, 5), 2400, (400, -64, 0, 424, -50, 10),
     [((412, -59, 5), "minecraft:stone"), ((421, -60, 5), "minecraft:air")]),
    ("long500", 1000, [(996, 63, -8, 1560, 63, 18, "minecraft:stone")],
     (1002, 64, 5), (1502, 64, 5), 6000, (996, 64, -8, 1560, 80, 18),
     [((1502, 63, 5), "minecraft:stone"), ((1502, 64, 5), "minecraft:air")]),
    ("city", 2000, city_fills(),
     (2002, 64, 5), (2122, 64, 5), 6000, (1996, 62, -12, 2128, 72, 22),
     [((2030, 64, 5), "minecraft:air"), ((2060, 68, 5), "minecraft:stone_bricks"),
      ((2080, 64, 5), "minecraft:air"), ((2122, 64, 5), "minecraft:air"),
      ((2122, 63, 5), "minecraft:stone")]),
]

TRACE_RE = re.compile(r"NAVTRACE gt=(\d+) tick=(\d+) pos=([-\d.]+),([-\d.]+),([-\d.]+) block=(-?\d+), (-?\d+), (-?\d+) "
                      r"vel=([-\d.]+),([-\d.]+),([-\d.]+) ground=(\w+) water=(\w+) sprint=(\w+) navDone=(\w+) mining=([-\d.]+) approach=(\d+)/(\d+)")
EVENT_RE = re.compile(r"NAVEVENT gt=(\d+) tick=(\d+) (\S+)/(\S+)/(\S+) at=([-\d, ]*) pos=([-\d, ]*) mining=([-\d.]+)->([-\d.]+) reason=(.*)")
PLAN_RE = re.compile(r"NAVPLAN gt=(\d+) tick=(\d+) kind=(\S+) ms=([-\d.]+) nodes=(-?\d+) reached=(\w+)(?: cost=[-\d.]+ placements=-?\d+ route=(\S+))?")
# Fail-fast bounds (city doorway 51274020802: identical route x5 every ~102t,
# then 4909 idle ticks to cap; fixed city legit same-block span ~220t):
# 3rd identical plan route, runtime identical-replan abort event, or 400t
# in one block with goal active = FAIL immediately with reason, not cap.
IDENTICAL_PLAN_LIMIT = 3
NAV_IDLE_BLOCK_TICKS = 400
GOAL_RE = re.compile(r"NAVGOAL gt=(\d+) tick=(\d+) target=(-?\d+), (-?\d+), (-?\d+)")

def parse_segment(seg_lines):
    trace, events, plans, goal = [], [], [], None
    for l in seg_lines:
        m = TRACE_RE.search(l)
        if m:
            trace.append(dict(gt=int(m[1]), tick=int(m[2]),
                              pos=(float(m[3]), float(m[4]), float(m[5])),
                              block=(int(m[6]), int(m[7]), int(m[8])),
                              vel=(float(m[9]), float(m[10]), float(m[11])),
                              ground=m[12] == "true", water=m[13] == "true",
                              sprint=m[14] == "true", mining=float(m[16])))
            continue
        m = EVENT_RE.search(l)
        if m:
            events.append(dict(gt=int(m[1]), tick=int(m[2]), sub=m[3], caller=m[4],
                               action=m[5], at=m[6].strip(), reason=m[10].strip()))
            continue
        m = PLAN_RE.search(l)
        if m:
            plans.append(dict(gt=int(m[1]), tick=int(m[2]), kind=m[3], ms=float(m[4]),
                              nodes=int(m[5]), reached=m[6] == "true", route=m[7]))
            continue
        m = GOAL_RE.search(l)
        if m and goal is None:
            goal = dict(gt=int(m[1]), tick=int(m[2]), target=(int(m[3]), int(m[4]), int(m[5])))
    return trace, events, plans, goal

def analyse(trace, events, plans, goal, start, target, end_gt):
    """Phase breakdown (a)-(d) from per-tick trace + event stamps.
    Trace tick t is pos after physics, before brain decision t; an event at
    tick t happened in brain tick t, so its effect shows in displacement
    trace[t]->trace[t+1]. Moving tick = displacement into that tick >0.01."""
    if goal is None or not trace:
        return dict(error="no goal/trace")
    g0 = goal["gt"]
    tr = [t for t in trace if g0 <= t["gt"] <= end_gt]
    if not tr: return dict(error="empty trace window")
    disp = {}   # gt -> (dist, dx, dy, dz) displacement into gt
    for a, b in zip(tr, tr[1:]):
        if b["gt"] != a["gt"] + 1: continue
        dx, dy, dz = (b["pos"][i] - a["pos"][i] for i in range(3))
        disp[b["gt"]] = (math.sqrt(dx*dx + dy*dy + dz*dz), dx, dy, dz)
    dig_ticks = {e["gt"] for e in events if e["action"] == "progress" and e["sub"] == "mining"}
    broken = [e for e in events if e["action"] == "broken"]
    placed = [e for e in events if e["action"] == "placed"]
    moving = {gt for gt, (d, *_ ) in disp.items() if d > 0.01}
    speeds = sorted(disp[gt][0] for gt in moving)
    def pct(v, q): return round(v[min(len(v) - 1, int(q * len(v)))], 4) if v else None
    # (a) post-dig/place pause: consecutive gt after event gt with no move
    # into gt, no dig progress, no place, until first active gt.
    active = moving | dig_ticks | {e["gt"] for e in placed}
    pauses = []
    for e in broken + placed:
        n, gt = 0, e["gt"] + 1
        while gt <= end_gt and gt not in active:
            n += 1; gt += 1
        pauses.append(n)
    idle = [gt for gt in disp if gt not in moving and gt not in dig_ticks]
    first_active = min([gt for gt in active if gt >= g0], default=None)
    straight = math.dist(start, target)
    path_len = sum(d for d, *_ in disp.values())
    path_h = sum(math.hypot(dx, dz) for _, dx, dy, dz in disp.values())
    diag = [gt for gt, (d, dx, dy, dz) in disp.items() if abs(dx) > 0.01 and abs(dz) > 0.01]
    return dict(
        ticks_total=end_gt - g0,
        planning_wait_ticks=(first_active - g0) if first_active is not None else None,
        moving_ticks=len(moving), idle_ticks=len(idle),
        digging_ticks=len([g for g in dig_ticks if g0 <= g <= end_gt]),
        dig_count=len(broken), place_count=len(placed),
        post_dig_place_pause_ticks=sum(pauses),
        post_dig_place_pause_per_event=pauses,
        post_dig_place_pause_median=statistics.median(pauses) if pauses else None,
        post_dig_place_pause_max=max(pauses) if pauses else None,
        idle_not_post_dig_place=max(0, len(idle) - sum(pauses)),
        vertical_ticks=len([1 for d, dx, dy, dz in disp.values() if abs(dy) > 0.01]),
        in_water_ticks=len([t for t in tr if t["water"]]),
        sprint_ticks=len([t for t in tr if t["sprint"]]),
        diagonal_ticks=len(diag),
        diagonal_share_of_moving=round(len(diag) / len(moving), 3) if moving else None,
        path_length=round(path_len, 2), path_length_horizontal=round(path_h, 2),
        straight_line=round(straight, 2),
        path_over_straight=round(path_len / straight, 3) if straight else None,
        speed_moving_median=pct(speeds, 0.5), speed_moving_p90=pct(speeds, 0.9),
        speed_moving_max=round(speeds[-1], 4) if speeds else None,
        speed_moving_mean=round(statistics.mean(speeds), 4) if speeds else None,
        plan_calls=len(plans), plan_ms_total=round(sum(p["ms"] for p in plans), 2),
        plan_ms_max=round(max((p["ms"] for p in plans), default=0), 2),
        plan_kinds={k: len([p for p in plans if p["kind"] == k]) for k in ("segment", "splice", "approach")},
        route_events=len([e for e in events if e["action"] in ("astar-route", "astar-splice")]),
        trace_every_20=[(t["gt"] - g0, t["block"]) for t in tr if (t["gt"] - g0) % 20 == 0],
        end_block=tr[-1]["block"], y_range=(min(t["pos"][1] for t in tr), max(t["pos"][1] for t in tr)),
    )

def run_sample(name, ox, fills, start, target, cap, clear_box, probes, sample_idx):
    send("companion dismiss", 1.0)
    # forceload arena span in slices (long500/city exceed one call's useful span)
    x1 = clear_box[3]
    fx = ox - 16
    while fx < x1:
        send(f"forceload add {fx} -16 {min(fx + 191, x1)} 16", 0.4); fx += 192
    # reset arena: clear region, rebuild deterministic layout
    for c in fill_cmds([clear_box + ("minecraft:air",)]): send(c, 0.25)
    build_cmds = fill_cmds(fills)
    # shared-spec hash: final applied cells (PE lane method, identical both lanes)
    cells = {}
    for x1, y1, z1, x2, y2, z2, b in fills:
        for x in range(min(x1, x2), max(x1, x2) + 1):
            for y in range(min(y1, y2), max(y1, y2) + 1):
                for z in range(min(z1, z2), max(z1, z2) + 1):
                    if b == "minecraft:air": cells.pop((x, y, z), None)
                    else: cells[(x, y, z)] = b
    _h = hashlib.sha256()
    for k in sorted(cells): _h.update(f"{k[0]},{k[1]},{k[2]}={cells[k]}\n".encode())
    arena_blocks, arena_hash = len(cells), _h.hexdigest()[:16]
    for c in build_cmds: send(c, 0.25)
    # in-world probe verification of the built layout
    mark = len(snapshot())
    for i, ((px, py, pz), block) in enumerate(probes):
        send(f"execute if block {px} {py} {pz} {block} run say NAVPROBE {name} ok {i}", 0.25)
    time.sleep(0.5)
    probe_ok = len([l for l in snapshot()[mark:] if f"NAVPROBE {name} ok" in l])
    # fresh companion (empty inventory = kit clear), stay, no orders, exact kit
    here = f"execute positioned {start[0]} {start[1]} {start[2]} run "
    send(here + "companion spawn", 1.5)
    send(here + "companion tell stay", 0.5)
    send(here + "companion tell remove all orders", 0.5)
    # kit clear: roster restore can carry dug cobble into the next sample
    # (run 51241090081: cobble 66 on wall/underground repeats); clear the
    # entity Inventory NBT, then give the identical kit.
    send("data modify entity @e[type=playertwo:companion,limit=1] Inventory set value []", 0.5)
    for item, n in KIT: send(here + f"companion give {item} {n}", 0.25)
    # exact start: tp coords+rotation, zero velocity, verify
    sel = "@e[type=playertwo:companion,limit=1]"
    send(f"tp {sel} {start[0] + 0.5} {start[1]} {start[2] + 0.5} -90 0", 0.5)
    send(f"data modify entity {sel} Motion set value [0.0d, 0.0d, 0.0d]", 0.5)
    mark = len(snapshot())
    send(f"data get entity {sel} Pos", 0.4)
    send(f"data get entity {sel} Rotation", 0.4)
    send(f"data get entity {sel} Motion", 0.4)
    send("companion status", 0.6)
    verify = [l.rstrip()[-400:] for l in snapshot()[mark:]
              if any(k in l for k in ("entity data", "has the following", "goal="))]
    kit_exact = any("inv={minecraft:stone_axe=1, minecraft:stone_shovel=1, minecraft:dirt=64, "
                    "minecraft:cobblestone=64, minecraft:water_bucket=2, minecraft:stone_pickaxe=1}" in v
                    for v in verify)
    g_pre = gametime()
    seg_mark = len(snapshot()); t0 = time.time()
    send(f"execute positioned {start[0]} {start[1]} {start[2]} run companion tell go to {target[0]} {target[1]} {target[2]}", 0.3)
    # watch trace: exact arrival / declared arrival + settle / cap
    outcome, end_gt, declared_gt = None, None, None
    settle = 0
    while proc.poll() is None:
        time.sleep(0.4)
        seg = snapshot()[seg_mark:]
        trace, events, plans, goal = parse_segment(seg)
        if goal is None:
            if time.time() - t0 > 60: outcome = "FAIL no-goal-issued"; break
            continue
        g0 = goal["gt"]
        died = next((l for l in seg if "diag died of" in l), None)
        if died:
            outcome, end_gt = "FAIL death: " + died.strip()[-300:], g0
            break
        abort = next((e for e in events if e["action"] in ("identical-replan-loop", "skipped") and e["gt"] >= g0), None)
        if abort:
            outcome = f"FAIL {abort['action']}: {abort['reason']}"
            end_gt = abort["gt"]
            break
        routes = [p["route"] for p in plans if p.get("route") and p["gt"] >= g0]
        repeated = next((r for r in set(routes) if routes.count(r) >= IDENTICAL_PLAN_LIMIT), None)
        if repeated:
            outcome = f"FAIL identical-replan-loop: identical plan route x{routes.count(repeated)} route={repeated[:120]}"
            end_gt = max(p["gt"] for p in plans if p.get("route") == repeated)
            break
        idle_run, idle_block = 0, None
        for t in trace:
            if t["gt"] < g0:
                continue
            idle_run = idle_run + 1 if t["block"] == idle_block else 1
            idle_block = t["block"]
            if idle_run >= NAV_IDLE_BLOCK_TICKS:
                outcome = f"FAIL nav-idle-loop: same block {idle_block} for {idle_run} ticks with goal active"
                end_gt = t["gt"]
                break
        if outcome:
            break
        exact = next((t for t in trace if t["gt"] >= g0 and t["block"] == target), None)
        if exact:
            outcome, end_gt = "PASS exact-arrival", exact["gt"]; break
        decl = next((e for e in events if e["action"] == "arrived" and e["gt"] >= g0), None)
        if decl:
            declared_gt = decl["gt"]
            recent = [t for t in trace if t["gt"] > declared_gt]
            still = 0
            for a, b in zip(recent, recent[1:]):
                still = still + 1 if math.dist(a["pos"], b["pos"]) <= 0.01 else 0
            if still >= 10 or (trace and trace[-1]["gt"] - declared_gt > 80):
                outcome = "FAIL declared-arrival-short-of-exact-cell"
                end_gt = declared_gt; break
        if trace and trace[-1]["gt"] - g0 >= cap:
            outcome, end_gt = "FAIL cap", g0 + cap; break
        if time.time() - t0 > cap / 20 * 2 + 180:
            outcome = "FAIL wall-safety"; end_gt = trace[-1]["gt"] if trace else g0; break
    seg = snapshot()[seg_mark:]
    trace, events, plans, goal = parse_segment(seg)
    if goal is not None and end_gt is None:
        end_gt = trace[-1]["gt"] if trace else goal["gt"]
    phases = analyse(trace, events, plans, goal, start, target, end_gt) if goal else {"error": "no goal"}
    result = dict(engine=ENGINE, arena=name, sample=sample_idx, outcome=outcome,
                   start=start, target=target, cap_ticks=cap,
                   arena_hash=arena_hash, arena_blocks=arena_blocks, probes=f"{probe_ok}/{len(probes)}",
                   gametime_pre_goal=g_pre,
                   goal_gt=goal["gt"] if goal else None,
                   exact_ticks=(end_gt - goal["gt"]) if (goal and outcome and outcome.startswith("PASS")) else None,
                   declared_ticks=(declared_gt - goal["gt"]) if (goal and declared_gt) else None,
                   end_block=phases.get("end_block"),
                   verify=verify, kit_exact=kit_exact, phases=phases)
    print("NAVFAIR " + json.dumps(result, default=str), flush=True)
    return result

if not wait_for(r"Done \(", 900):
    print(f"NAVFAIR {ENGINE} FAIL server never started"); print("\n".join(snapshot()[-60:])); sys.exit(1)
print(f"NAVFAIR {ENGINE} startup_wall_s={round(time.time() - t_proc, 1)}", flush=True)
send("gamerule doDaylightCycle false", 0.3); send("time set day", 0.3)
send("gamerule doMobSpawning false", 0.3)

only = os.environ.get("NAV_ARENAS", "").split(",") if os.environ.get("NAV_ARENAS") else None
samples_n = int(os.environ.get("NAV_SAMPLES", "3"))
all_results = []
for (name, ox, fills, start, target, cap, clear_box, probes) in ARENAS:
    if only and name not in only: continue
    for i in range(1, samples_n + 1):
        all_results.append(run_sample(name, ox, fills, start, target, cap, clear_box, probes, i))

summary = {}
for name in dict.fromkeys(r["arena"] for r in all_results):
    rs = [r for r in all_results if r["arena"] == name]
    exact = [r["exact_ticks"] for r in rs if r["exact_ticks"] is not None]
    decl = [r["declared_ticks"] for r in rs if r["declared_ticks"] is not None]
    summary[name] = dict(
        outcomes=[r["outcome"] for r in rs],
        exact_ticks=exact,
        exact_median=statistics.median(exact) if exact else None,
        exact_range=(min(exact), max(exact)) if exact else None,
        declared_ticks=decl,
        declared_median=statistics.median(decl) if decl else None,
        declared_range=(min(decl), max(decl)) if decl else None)
    print(f"NAVFAIR SUMMARY {name} outcomes={summary[name]['outcomes']} "
          f"exact={exact} median={summary[name]['exact_median']} range={summary[name]['exact_range']} "
          f"declared={decl} declared_median={summary[name]['declared_median']} "
          f"declared_range={summary[name]['declared_range']}", flush=True)
(OUT / f"nav-fair-{ENGINE}.json").write_text(json.dumps(
    dict(summary=summary, samples=all_results), indent=1, default=str))
send("stop", 2)
sys.exit(0)
