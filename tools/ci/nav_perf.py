#!/usr/bin/env python3
"""SPIKE ONLY: fair-race navigation benchmark (spike/nav-fair-race-*).
SHARED SPEC: the arena builder below is engine-agnostic and identical for
every engine lane; only spawn/give/status/goal-issue commands differ by
engine. Deterministic arenas (block count + sha256 of the applied fill spec
logged), arena rebuilt between samples, companion placed at EXACT start
block centre + rotation (yaw -90 = facing +X/east, pitch 0) and verified,
identical kit, timer = game ticks from goal-issue tick to the tick the
companion's block position first equals the goal cell exactly, caps in
game ticks, 3 samples/arena, each + median + range reported.

Per-tick trace: the spike entity logs [navtrace] every tick (gametime,
decimal pos, in-water) and [navblock] for block changes within 5x5x5 of
itself (dig/place observation; PE internals are NOT instrumented, it stays
a dependency). Phase breakdown is derived from that trace + block events:
planning wait (goal-issue -> first movement), replan-wait proxy (idle
episodes >=10t not adjacent to a dig/place; cannot distinguish replan from
stuck/waiting dependency-only), pause-after-dig/place (event tick -> next
movement/dig/place), diagonal fraction + path length vs straight line,
speed while moving, vertical / in-water / idle tick counts.
Pos trace every 20t printed per sample; full per-tick trace in log artifact.
"""
import os, re, subprocess, sys, threading, time, pathlib, math, hashlib, statistics

BRANCH = os.environ.get("GITHUB_REF_NAME", "")
ENGINE = os.environ.get("NAV_ENGINE") or (
    "pe" if "nav-fair-race-pe" in BRANCH or "nav-perf-pe" in BRANCH else
    "automatone" if "automatone" in BRANCH else "approach")
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / "fabric-1.20.1" / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text(
    "level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\n"
    "generate-structures=false\nserver-port=25567\nsimulation-distance=10\nview-distance=10\n")

lines = []; lock = threading.Lock()
trace = []        # (tick, x, y, z, inwater) decimal pos, from [navtrace]
block_events = [] # (tick, x, y, z, old, new) from [navblock]
order_tick_box = [None]
TRACE_RE = re.compile(r"\[navtrace\] tick=(\d+) pos=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) water=(\d)")
BLOCK_RE = re.compile(r"\[navblock\] tick=(\d+) at (-?\d+),(-?\d+),(-?\d+) (\S+)->(\S+)")
ORDER_RE = re.compile(r"\[(?:pespike|automatone)\] order-tick=(\d+)")

env = dict(os.environ, NAV_TRACE="1")
t_proc = time.time()
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", ":fabric-1.20.1:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT, text=True, errors="replace", env=env)
def pump():
    with open(OUT / f"nav-perf-{ENGINE}.log", "w") as f:
        for line in proc.stdout:
            with lock: lines.append(line)
            f.write(line); f.flush()
            m = TRACE_RE.search(line)
            if m: trace.append((int(m[1]), float(m[2]), float(m[3]), float(m[4]), int(m[5])))
            m = BLOCK_RE.search(line)
            if m: block_events.append((int(m[1]), int(m[2]), int(m[3]), int(m[4]), m[5], m[6]))
            m = ORDER_RE.search(line)
            if m: order_tick_box[0] = int(m[1])
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.3):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def wait_for(pattern, secs):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        with lock: snap = list(lines)
        if any(re.search(pattern, l) for l in snap): return True
        time.sleep(0.5)
    return False

def gametime():
    with lock: mark = len(lines)
    send("time query gametime", 0.7)
    with lock: tail = lines[mark:]
    for l in reversed(tail):
        m = re.search(r"The time is (\d+)", l)
        if m: return int(m[1])
    return None

def status():
    """Returns (blockpos, posf, rot, inv_str) or None. PE: pespike status."""
    with lock: mark = len(lines)
    send("pespike status" if ENGINE == "pe" else "automatone state", 0.5)
    with lock: tail = lines[mark:]
    for l in reversed(tail):
        ma = re.search(r"state pos=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) cell=(-?\d+),(-?\d+),(-?\d+) "
                       r"yaw=(-?[\d.]+) pitch=(-?[\d.]+) health=[\d.]+ inv=(\S+)", l)
        if ma:
            inv = re.sub(r":(\d+)(,|$)", r"=\1\2", ma[9]) if ma[9] != "empty" else ""
            return ((int(ma[4]), int(ma[5]), int(ma[6])),
                    tuple(float(ma[i]) for i in (1, 2, 3)),
                    (float(ma[7]), float(ma[8])), inv)
        m = re.search(r"@ (-?\d+), (-?\d+), (-?\d+)", l)
        if m:
            mf = re.search(r"posf=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) rot=(-?[\d.]+),(-?[\d.]+)", l)
            mi = re.search(r"inv=\{([^}]*)\}", l)
            return ((int(m[1]), int(m[2]), int(m[3])),
                    tuple(float(mf[i]) for i in (1, 2, 3)) if mf else None,
                    (float(mf[4]), float(mf[5])) if mf else None,
                    mi[1] if mi else "")
    return None

KIT = [("minecraft:stone_pickaxe", 1), ("minecraft:stone_axe", 1),
       ("minecraft:stone_shovel", 1), ("minecraft:dirt", 64),
       ("minecraft:cobblestone", 64), ("minecraft:water_bucket", 2)]
START_YAW, START_PITCH = -90, 0  # facing +X (east), level

# ---------------------------------------------------------------------------
# ARENA BUILDER — shared spec, engine-agnostic. A fill is
# (x1,y1,z1,x2,y2,z2,block). Applied in order; hash/count over final cells.
# ---------------------------------------------------------------------------
def F(x1, y1, z1, x2, y2, z2, b): return (x1, y1, z1, x2, y2, z2, b)
plat = lambda ox, x1: [F(ox-4, 63, -8, ox+x1, 63, 18, "minecraft:stone")]

def city_fills():
    """City course, origin (2000,64,0), start (2002,64,5), goal (2122,64,5):
    120 blocks east. Perimeter walls z=-8 and z=18 (y64-70). Market stalls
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

# name: (fills, clear_box, start, goal, cap_ticks, forceload (x1,x2,z1,z2))
ARENAS = [
    ("wall", plat(0, 48) + [F(8, 64, -4, 8, 67, 14, "minecraft:stone")],
     (-4, 62, -8, 48, 80, 18), (2, 64, 5), (14, 64, 5), 2400, (-16, 48, -16, 16)),
    ("cliff", plat(100, 48) + [F(110, 64, -4, 120, 69, 14, "minecraft:stone")],
     (96, 62, -8, 148, 80, 18), (102, 64, 5), (115, 70, 5), 2400, (84, 148, -16, 16)),
    ("water", plat(200, 48) + [F(208, 61, -4, 215, 63, 14, "minecraft:stone"),
                               F(208, 64, -4, 215, 66, 14, "minecraft:water")],
     (196, 60, -8, 248, 80, 18), (202, 64, 5), (219, 64, 5), 2400, (184, 248, -16, 16)),
    ("traverse40", plat(300, 48) + [F(312, 62, -4, 313, 63, 14, "minecraft:air"),
                                    F(324, 64, -4, 324, 66, 14, "minecraft:dirt")],
     (296, 61, -8, 348, 80, 18), (302, 64, 5), (342, 64, 5), 2400, (284, 348, -16, 16)),
    ("underground", [F(400, -64, 0, 424, -55, 10, "minecraft:stone"),
                     F(402, -60, 4, 404, -58, 6, "minecraft:air"),
                     F(420, -60, 4, 422, -58, 6, "minecraft:air")],
     (396, -65, -2, 428, -54, 12), (403, -60, 5), (421, -60, 5), 2400, (384, 448, -16, 16)),
    ("long500", [F(996, 63, -8, 1560, 63, 18, "minecraft:stone")],
     (996, 62, -8, 1560, 72, 18), (1002, 64, 5), (1502, 64, 5), 6000, (992, 1568, -16, 16)),
    ("city", city_fills(),
     (1996, 62, -12, 2128, 72, 22), (2002, 64, 5), (2122, 64, 5), 6000, (1984, 2144, -16, 32)),
]

def arena_hash(fills):
    cells = {}
    for x1, y1, z1, x2, y2, z2, b in fills:
        for x in range(min(x1, x2), max(x1, x2)+1):
            for y in range(min(y1, y2), max(y1, y2)+1):
                for z in range(min(z1, z2), max(z1, z2)+1):
                    if b == "minecraft:air": cells.pop((x, y, z), None)
                    else: cells[(x, y, z)] = b
    h = hashlib.sha256()
    for k in sorted(cells): h.update(f"{k[0]},{k[1]},{k[2]}={cells[k]}\n".encode())
    return len(cells), h.hexdigest()[:16]

def send_fill(x1, y1, z1, x2, y2, z2, block, pause=0.12):
    """Vanilla fill limit 32768 blocks: slice along x."""
    vol_per_x = (abs(y2-y1)+1) * (abs(z2-z1)+1)
    step = max(1, 30000 // max(1, vol_per_x))
    x = x1
    while x <= x2:
        xe = min(x+step-1, x2)
        send(f"fill {x} {y1} {z1} {xe} {y2} {z2} {block}", pause)
        x = xe + 1

def build_arena(spec):
    name, fills, clear, start, goal, cap, fl = spec
    send("forceload remove all", 0.5)
    fx = fl[0]
    while fx <= fl[1]:
        send(f"forceload add {fx} {fl[2]} {min(fx+191, fl[1])} {fl[3]}", 0.4); fx += 192
    send_fill(*clear, "minecraft:air")          # wipe previous sample's edits
    for f in fills: send_fill(*f)
    n, h = arena_hash(fills)
    print(f"NAVPERF {ENGINE} {name} arena blocks={n} hash={h} start={start} goal={goal} cap_ticks={cap}", flush=True)
    return n, h

def kill_companion():
    if ENGINE == "pe": send("kill @e[type=playertwo:pe_companion]", 0.8)
    else:
        send("automatone stop", 0.3)
        send("execute as @e[type=playertwo:companion] run tp @s ~ -120 ~", 0.5)
        send("kill @e[type=playertwo:companion]", 0.8)
    send("kill @e[type=item]", 0.4)

def place_companion(start):
    """Fresh companion (exact kit, no leftover orders), teleported to exact
    start centre + rotation, verified. Returns status tuple or None."""
    kill_companion()
    if ENGINE == "pe":
        send(f"pespike spawn {start[0]} {start[1]} {start[2]}", 1.5)
        for item, n in KIT: send(f"pespike give {item} {n}", 0.2)
        send(f"tp @e[type=playertwo:pe_companion] {start[0]+0.5} {start[1]} {start[2]+0.5} {START_YAW} {START_PITCH}", 0.8)
    else:
        here = f"execute positioned {start[0]} {start[1]} {start[2]} run "
        send(here + "companion spawn", 1)
        send(here + "companion tell stay", 0.5)
        send(here + "companion tell remove all orders", 0.5)
        for item, n in KIT: send(here + f"companion give {item} {n}", 0.2)
        send(f"tp @e[type=playertwo:companion] {start[0]+0.5} {start[1]} {start[2]+0.5} {START_YAW} {START_PITCH}", 0.8)
    st = status()
    ok = st and st[0] == start
    kit_ok = st and all(f"{i}={n}" in st[3] for i, n in KIT)
    print(f"NAVPERF {ENGINE} place-check block={st[0] if st else None} posf={st[1] if st else None} "
          f"rot={st[2] if st else None} want_block={start} yaw={START_YAW} kit_ok={bool(kit_ok)} inv={{{st[3] if st else ''}}}", flush=True)
    if not ok or not kit_ok:
        print(f"NAVPERF {ENGINE} WARN place/kit verification failed (continuing, sample flagged)", flush=True)
    return st

def issue_goal(start, goal):
    order_tick_box[0] = None
    g_before = gametime()
    if ENGINE == "pe": send(f"pespike order goto {goal[0]} {goal[1]} {goal[2]}", 0.3)
    elif ENGINE == "automatone": send(f"automatone goto {goal[0]} {goal[1]} {goal[2]}", 0.3)
    else: send(f"execute positioned {start[0]} {start[1]} {start[2]} run companion tell go to {goal[0]} {goal[1]} {goal[2]}", 0.3)
    for _ in range(20):
        if order_tick_box[0] is not None: break
        time.sleep(0.1)
    return order_tick_box[0] if order_tick_box[0] is not None else g_before

def phases(name, start, goal, t_order, t_end, ok):
    tr = [t for t in trace if t_order <= t[0] <= t_end]
    ev = [e for e in block_events if t_order <= e[0] <= t_end]
    # trace every 20t
    pts = []
    nxt = t_order
    for t in tr:
        if t[0] >= nxt:
            pts.append(f"{t[0]-t_order}:({t[1]:.1f},{t[2]:.1f},{t[3]:.1f})"); nxt = t[0] + 20
    print(f"NAVPERF {ENGINE} {name} trace20 {' '.join(pts)}", flush=True)
    iv = []  # (end_tick, dx, dy, dz, horiz, inwater)
    for a, b in zip(tr, tr[1:]):
        if b[0] - a[0] > 5: continue
        dx, dy, dz = b[1]-a[1], b[2]-a[2], b[3]-a[3]
        iv.append((b[0], dx, dy, dz, math.hypot(dx, dz), b[4]))
    moving = [i for i in iv if i[4] > 0.02]
    vert_only = [i for i in iv if i[4] <= 0.02 and abs(i[2]) > 0.02]
    idle = [i for i in iv if i[4] <= 0.02 and abs(i[2]) <= 0.02]
    diag = [i for i in moving if abs(i[1]) > 0.02 and abs(i[3]) > 0.02]
    path_h = sum(i[4] for i in iv)
    straight = math.hypot(goal[0]-start[0], goal[2]-start[2])
    first_move = (moving[0][0] - 1 - t_order) if moving else None
    speeds = sorted(i[4] for i in moving)
    med_speed = round(statistics.median(speeds), 3) if speeds else None
    # dig/place classification (fluid changes separate, excluded)
    digs = [e for e in ev if e[5] == "minecraft:air" and "water" not in e[4] and "lava" not in e[4]]
    places = [e for e in ev if e[4] in ("minecraft:air",) and "water" not in e[5]]
    fluid = [e for e in ev if "water" in e[4] or "water" in e[5]]
    _ids = {id(e) for e in digs+places+fluid}
    other = [e for e in ev if id(e) not in _ids]
    action_ticks = sorted([i[0]-1 for i in moving] + [e[0] for e in digs+places])
    pauses = []
    for e in digs + places:
        nxt_act = next((a for a in action_ticks if a > e[0]), None)
        if nxt_act is not None: pauses.append(max(0, nxt_act - e[0] - 1))
    # idle episodes >=10t, not initial, not starting within 2t after dig/place
    ev_ticks = sorted(e[0] for e in digs+places)
    episodes, run = [], []
    for i in iv:
        if i[4] <= 0.02 and abs(i[2]) <= 0.02: run.append(i)
        else:
            if run: episodes.append(run); run = []
    if run: episodes.append(run)
    replan = [r for r in episodes if len(r) >= 10 and moving and r[0][0] > moving[0][0]
              and not any(0 <= r[0][0]-e <= 3 for e in ev_ticks)]
    print(f"NAVPERF {ENGINE} {name} PHASE total_t={t_end-t_order} planning_wait_t={first_move} "
          f"replan_proxy_t={sum(len(r) for r in replan)} replan_eps={len(replan)} "
          f"moving_t={len(moving)} vertical_only_t={len(vert_only)} vertical_any_t={sum(1 for i in iv if abs(i[2])>0.02)} "
          f"idle_t={len(idle)} inwater_t={sum(1 for i in iv if i[5])} "
          f"dig_events={len(digs)} place_events={len(places)} fluid_changes={len(fluid)} other_block_changes={len(other)} "
          f"pause_after_digplace_total_t={sum(pauses)} pause_mean_t={round(statistics.mean(pauses),1) if pauses else None} "
          f"pause_max_t={max(pauses) if pauses else None} "
          f"path_h={round(path_h,1)} straight_h={round(straight,1)} path_ratio={round(path_h/straight,2) if straight else None} "
          f"diagonal_t={len(diag)} diagonal_frac={round(len(diag)/len(moving),2) if moving else None} "
          f"speed_moving_bpt={round(path_h/len(moving),3) if moving else None} speed_moving_med_bpt={med_speed} "
          f"trace_pts={len(tr)}", flush=True)
    if digs or places:
        print(f"NAVPERF {ENGINE} {name} digplace_events " +
              " ".join(f"{e[0]-t_order}:{'dig' if e[5]=='minecraft:air' else 'place'}@{e[1]},{e[2]},{e[3]} {e[4]}->{e[5]}"
                       for e in sorted(digs+places)[:60]), flush=True)

def sample(spec, idx):
    name, fills, clear, start, goal, cap, fl = spec
    build_arena(spec)  # rebuilt between samples
    place_companion(start)
    trace.clear(); block_events.clear()
    t_order = issue_goal(start, goal)
    t0 = time.time(); ok = False; t_end = None; last = None
    while proc.poll() is None:
        time.sleep(0.2)
        if trace:
            last = trace[-1]
            bx, by, bz = math.floor(last[1]), math.floor(last[2]), math.floor(last[3])
            if (bx, by, bz) == goal and last[0] >= t_order:
                ok, t_end = True, last[0]; break
            if last[0] - t_order >= cap:
                t_end = last[0]; break
        if time.time() - t0 > cap/20*1.5 + 90:  # wall safety only
            t_end = last[0] if last else t_order; break
    ticks = t_end - t_order
    print(f"NAVPERF {ENGINE} {name} sample{idx} {'PASS' if ok else 'FAIL'} ticks={ticks} cap_ticks={cap} "
          f"order_tick={t_order} end_tick={t_end} end_pos={last[1:4] if last else None} goal={goal}", flush=True)
    phases(f"{name}/s{idx}", start, goal, t_order, t_end, ok)
    if not ok:
        with lock: tail = list(lines[-800:])
        print("\n".join([l.rstrip()[:300] for l in tail
                         if any(k in l for k in ("Exception", "ERROR", "stuck", "no reachable"))][-15:]), flush=True)
    kill_companion()
    return ok, ticks

if not wait_for(r"Done \(", 900):
    print(f"NAVPERF {ENGINE} FAIL server never started"); print("\n".join(lines[-60:])); sys.exit(1)
print(f"NAVPERF {ENGINE} startup_wall_s={round(time.time()-t_proc,1)} (process start to Done, includes Gradle)", flush=True)
send("gamerule doDaylightCycle false", 0.3); send("time set day", 0.3)
send("gamerule doMobSpawning false", 0.3)
if ENGINE == "automatone": send("automatone trace on", 0.5)

only = os.environ.get("NAV_ARENAS", "").split(",") if os.environ.get("NAV_ARENAS") else None
summary = {}
ORDER = ["wall", "traverse40", "city", "long500", "cliff", "water", "underground"]
SAMPLES = {"cliff": 1, "water": 1, "underground": 1}  # expected FAIL (dummy controller / negative-Y)
for spec in sorted(ARENAS, key=lambda a: ORDER.index(a[0])):
    if only and spec[0] not in only: continue
    res = [sample(spec, i+1) for i in range(SAMPLES.get(spec[0], 3))]
    passes = [t for ok, t in res if ok]
    med = statistics.median(passes) if passes else None
    rng = (min(passes), max(passes)) if passes else None
    summary[spec[0]] = (res, med, rng)
    print(f"NAVPERF {ENGINE} {spec[0]} RESULT samples={[t if ok else f'FAIL@{t}' for ok,t in res]} "
          f"pass={len(passes)}/{len(res)} median_ticks={med} range={rng}", flush=True)
print(f"NAVPERF {ENGINE} SUMMARY " + " | ".join(
    f"{k}: {len([1 for ok,_ in v[0] if ok])}/{len(v[0])} median={v[1]} range={v[2]}" for k, v in summary.items()), flush=True)
send("stop", 2)
sys.exit(0)
