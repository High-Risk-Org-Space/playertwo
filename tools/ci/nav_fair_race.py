#!/usr/bin/env python3
"""SPIKE ONLY: fair-race navigation benchmark, Automatone lane
(spike/nav-fair-race-automatone). Benchmark only, nothing merges.

Fair-race rules: arena rebuilt before every sample; fresh companion, identical
kit verified from inventory; exact teleport to start cell centre + rotation
(yaw -90 facing +x, pitch 0) verified from precise state; arrival = exact
target cell; 3 samples per arena (1 for expected-FAIL cliff/water/underground
denominator); caps in game ticks; deterministic arena hash (SHA-256 over
non-air blocks in region, computed server-side) + spec hash logged per sample;
per-tick FAIRTRACE (pos/rotation/velocity/pathing/inventory/nearby block
changes) in the artifact log, pos every 20 ticks summarised inline.

Phase breakdown is derived externally from the per-tick trace only:
 (a) pause after dig/place: stationary episodes starting within 5 ticks after
     a nearby block-change event (proxy; water flow/gravity would also count,
     and the upstream dummy controller cannot dig/place, so 0 events expected)
 (b) path length (summed per-tick displacement, 3D and XZ) vs straight line
 (c) speed while moving: path length / moving ticks + median moving tick speed
 (d) planning/replan wait: goto->first-move ticks, plus later stationary
     episodes not after a block change (replan/stuck proxy; externally these
     cannot be distinguished, and pathing= flag is the only internal hint)
Limits: goto tick known to +-1 tick (last trace tick before the command);
movement threshold 0.02 blocks/tick; no Automatone internals instrumented.
"""
import hashlib, json, math, os, pathlib, re, statistics, subprocess, sys, threading, time

ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / "fabric-1.20.1" / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text(
    "level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\n"
    "generate-structures=false\nserver-port=25567\nsimulation-distance=10\nview-distance=10\n")

lines = []; lock = threading.Lock(); t_proc = time.time()
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", ":fabric-1.20.1:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT, text=True, errors="replace")
def pump():
    with open(OUT / "nav-fair-race-automatone.log", "w") as f:
        for line in proc.stdout:
            with lock: lines.append(line)
            f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.3):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def snapshot():
    with lock: return list(lines)

def wait_for(pattern, secs, since=0):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in snapshot()[since:]): return True
        time.sleep(0.3)
    return False

def last_match(pattern, since=0):
    for l in reversed(snapshot()[since:]):
        m = re.search(pattern, l)
        if m: return m
    return None

KIT = [("minecraft:stone_pickaxe", 1), ("minecraft:stone_axe", 1),
       ("minecraft:stone_shovel", 1), ("minecraft:dirt", 64),
       ("minecraft:cobblestone", 64), ("minecraft:water_bucket", 2)]
KIT_DICT = dict(KIT)

def fill(x1, y1, z1, x2, y2, z2, block):
    """fill commands chunked under the 32768-block vanilla limit."""
    cmds = []; h = abs(y2 - y1) + 1; w = abs(z2 - z1) + 1
    step = max(1, 30000 // (h * w)); x = x1
    while x <= x2:
        xe = min(x + step - 1, x2)
        cmds.append(f"fill {x} {y1} {z1} {xe} {y2} {z2} {block}")
        x = xe + 1
    return cmds

def plat(ox, x1): return fill(ox - 4, 63, -8, ox + x1, 63, 18, "minecraft:stone")
def clear_above(ox, x1): return fill(ox - 4, 64, -8, ox + x1, 72, 18, "minecraft:air")

# City course (documented here; no shared spec existed in the checkpoint when
# this lane ran): platform x1996..2072 z-8..18 at y63. Building rows
# z-4..0 and z10..14, x segments 2008-2016/2024-2032/2040-2048/2056-2064,
# y64..68 stone_bricks, leaving street z1..9 with cross-alleys. Street
# barriers (y64..66 stone_bricks): x2020 z1..6 (gap z7..9), x2036 z4..9
# (gap z1..3), x2052 z1..6 (gap z7..9) -> alternating slalom, walkable,
# no dig/place needed. Start (2002,64,5), target (2068,64,5), straight 66.
def city_setup():
    cmds = clear_above(2000, 72) + plat(2000, 72)
    for x1, x2 in [(2008, 2016), (2024, 2032), (2040, 2048), (2056, 2064)]:
        cmds += fill(x1, 64, -4, x2, 68, 0, "minecraft:stone_bricks")
        cmds += fill(x1, 64, 10, x2, 68, 14, "minecraft:stone_bricks")
    cmds += fill(2020, 64, 1, 2020, 66, 6, "minecraft:stone_bricks")
    cmds += fill(2036, 64, 4, 2036, 66, 9, "minecraft:stone_bricks")
    cmds += fill(2052, 64, 1, 2052, 66, 6, "minecraft:stone_bricks")
    return cmds

ARENAS = [
    # name, samples, cap_ticks, start, target, setup, hash_region, forceload_x
    ("wall", 3, 2400, (2, 64, 5), (14, 64, 5),
     clear_above(0, 48) + plat(0, 48) + fill(8, 64, -4, 8, 67, 14, "minecraft:stone"),
     (-4, 60, -8, 48, 72, 18), (-16, 64)),
    ("traverse40", 3, 2400, (302, 64, 5), (342, 64, 5),
     clear_above(300, 48) + plat(300, 48)
     + fill(312, 62, -4, 313, 63, 14, "minecraft:air")
     + fill(324, 64, -4, 324, 66, 14, "minecraft:dirt"),
     (296, 60, -8, 348, 72, 18), (284, 364)),
    ("city", 3, 2400, (2002, 64, 5), (2068, 64, 5), city_setup(),
     (1996, 60, -8, 2072, 72, 18), (1984, 2088)),
    ("long500", 3, 6000, (1002, 64, 5), (1502, 64, 5),
     clear_above(1000, 560) + fill(996, 63, -8, 1560, 63, 18, "minecraft:stone"),
     (996, 60, -8, 1560, 72, 18), (984, 1576)),
    ("cliff", 1, 2400, (102, 64, 5), (115, 70, 5),
     clear_above(100, 48) + plat(100, 48) + fill(110, 64, -4, 120, 69, 14, "minecraft:stone"),
     (96, 60, -8, 148, 72, 18), (84, 164)),
    ("water", 1, 2400, (202, 64, 5), (219, 64, 5),
     clear_above(200, 48) + plat(200, 48)
     + fill(208, 61, -4, 215, 63, 14, "minecraft:stone")
     + fill(208, 64, -4, 215, 66, 14, "minecraft:water"),
     (196, 58, -8, 248, 72, 18), (184, 264)),
    ("underground", 1, 2400, (403, -60, 5), (421, -60, 5),
     fill(400, -64, 0, 424, -55, 10, "minecraft:stone")
     + fill(402, -60, 4, 404, -58, 6, "minecraft:air")
     + fill(420, -60, 4, 422, -58, 6, "minecraft:air"),
     (400, -64, 0, 424, -55, 10), (384, 448)),
]

TRACE_RE = re.compile(
    r"FAIRTRACE tick=(\d+) pos=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) cell=(-?\d+),(-?\d+),(-?\d+) "
    r"yaw=(-?[\d.]+) pitch=(-?[\d.]+) vel=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) "
    r"ground=(\w+) pathing=(\w+) inv=(\S+) changes=\[(.*?)\]")

def parse_trace(since):
    out = {}
    for l in snapshot()[since:]:
        m = TRACE_RE.search(l)
        if m:
            tick = int(m[1])
            out[tick] = dict(tick=tick, pos=tuple(float(m[i]) for i in (2, 3, 4)),
                             cell=tuple(int(m[i]) for i in (5, 6, 7)),
                             pathing=m[14] == "true", changes=m[16])
    return [out[k] for k in sorted(out)]

def analyse(trace, goto_tick, start, target, arrived):
    trace = [t for t in trace if t["tick"] >= goto_tick]
    if not trace: return {"error": "no trace"}
    end_tick = trace[-1]["tick"]
    total = end_tick - goto_tick
    speeds = []  # (tick, blocks/tick 3d, xz)
    path3 = pathxz = 0.0
    for a, b in zip(trace, trace[1:]):
        dt = max(1, b["tick"] - a["tick"])
        d3 = math.dist(a["pos"], b["pos"]); dxz = math.hypot(b["pos"][0] - a["pos"][0], b["pos"][2] - a["pos"][2])
        path3 += d3; pathxz += dxz
        speeds.append((b["tick"], d3 / dt, dxz / dt))
    moving = [s for s in speeds if s[1] > 0.02]
    first_move = moving[0][0] if moving else None
    change_ticks = [t["tick"] for t in trace if t["changes"]]
    # stationary episodes after first move
    episodes = []
    if first_move is not None:
        run = None
        for tick, sp, _ in speeds:
            if tick <= first_move: continue
            if sp <= 0.02:
                run = [tick, tick] if run is None else [run[0], tick]
            elif run: episodes.append(run); run = None
        if run: episodes.append(run)
    dig_pause = replan_wait = 0; dig_eps = replan_eps = 0
    for s, e in episodes:
        length = e - s + 1
        if any(s - 5 <= ct <= s for ct in change_ticks):
            dig_pause += length; dig_eps += 1
        else:
            replan_wait += length; replan_eps += 1
    straight = math.dist((start[0] + .5, start[1], start[2] + .5),
                         (target[0] + .5, target[1], target[2] + .5))
    return dict(
        ticks=total if arrived else None, cap_reached=not arrived, end_tick=end_tick,
        planning_wait_ticks=(first_move - goto_tick) if first_move else None,
        first_move_tick=first_move,
        moving_ticks=len(moving),
        path_len_3d=round(path3, 2), path_len_xz=round(pathxz, 2),
        straight_len=round(straight, 2),
        path_ratio_3d=round(path3 / straight, 3) if straight else None,
        mean_speed_moving_bpt=round(path3 / len(moving), 4) if moving else None,
        mean_speed_moving_bps=round(path3 / len(moving) * 20, 2) if moving else None,
        median_speed_moving_bpt=round(statistics.median([s[1] for s in moving]), 4) if moving else None,
        block_change_events=len(change_ticks),
        pause_after_digplace_ticks=dig_pause if change_ticks else None,
        pause_after_digplace_episodes=dig_eps,
        replan_wait_proxy_ticks=replan_wait, replan_episodes=replan_eps,
        replan_max_episode=max([e - s + 1 for s, e in episodes], default=0),
        pathing_ticks=sum(1 for t in trace if t["pathing"]),
        end_cell=trace[-1]["cell"],
        trace20=[f"{t['tick'] - goto_tick}:{t['cell'][0]},{t['cell'][1]},{t['cell'][2]}"
                 for t in trace if (t["tick"] - goto_tick) % 20 == 0],
    )

def run_sample(arena, idx, forceloaded):
    name, samples, cap, start, target, setup, region, fx = arena
    send("automatone trace off", 0.2); send("automatone stop", 0.2)
    send("execute as @e[type=playertwo:companion] run tp @s ~ -120 ~", 0.5)
    send("kill @e[type=playertwo:companion]", 0.5)
    if name not in forceloaded:
        x = fx[0]
        while x < fx[1]:
            send(f"forceload add {x} -16 {min(x + 191, fx[1])} 16", 0.4); x += 192
        forceloaded.add(name)
    for c in setup: send(c, 0.12)
    time.sleep(0.5)
    mark = len(snapshot())
    send(f"automatone hash {region[0]} {region[1]} {region[2]} {region[3]} {region[4]} {region[5]}", 0.8)
    hm = last_match(r"hash=([0-9a-f]{64}) nonair=(\d+)", mark)
    arena_hash = hm[1] if hm else None; nonair = int(hm[2]) if hm else None
    spec_hash = hashlib.sha256(json.dumps(
        dict(setup=setup, start=start, target=target, kit=KIT), sort_keys=True).encode()).hexdigest()
    here = f"execute positioned {start[0]} {start[1]} {start[2]} run "
    send(here + "companion spawn", 1)
    send(here + "companion tell stay", 0.4)
    send(here + "companion tell remove all orders", 0.4)
    for item, n in KIT: send(here + f"companion give {item} {n}", 0.2)
    send(f"tp @e[type=playertwo:companion] {start[0] + 0.5} {start[1]} {start[2] + 0.5} -90 0", 0.8)
    mark = len(snapshot()); send("automatone state", 0.8)
    sm = last_match(r"state pos=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) cell=(-?\d+),(-?\d+),(-?\d+) "
                    r"yaw=(-?[\d.]+) pitch=(-?[\d.]+) health=([\d.]+) inv=(\S+)", mark)
    verified = False; state = None
    if sm:
        pos = tuple(float(sm[i]) for i in (1, 2, 3)); yaw, pitch = float(sm[7]), float(sm[8])
        inv = dict((k, int(v)) for k, v in (p.rsplit(":", 1) for p in sm[10].split(","))) if sm[10] != "empty" else {}
        state = dict(pos=pos, yaw=yaw, pitch=pitch, inv=inv)
        verified = (abs(pos[0] - (start[0] + .5)) < 0.02 and abs(pos[1] - start[1]) < 0.02
                    and abs(pos[2] - (start[2] + .5)) < 0.02
                    and abs(yaw + 90) < 0.5 and abs(pitch) < 0.5 and inv == KIT_DICT)
    print(f"FAIRSETUP {name} sample={idx} arena_hash={arena_hash} nonair={nonair} "
          f"spec_hash={spec_hash} start_verified={verified} state={state}", flush=True)
    mark = len(snapshot())
    send("automatone trace on", 0.6)
    trace0 = parse_trace(mark)
    goto_tick = trace0[-1]["tick"] if trace0 else None
    t0 = time.time()
    send(f"automatone goto {target[0]} {target[1]} {target[2]}", 0.2)
    arrived = False; trace = []
    while proc.poll() is None:
        time.sleep(0.5)
        trace = parse_trace(mark)
        if goto_tick is None and trace: goto_tick = trace[0]["tick"]
        if trace and goto_tick is not None:
            if any(t["cell"] == target and t["tick"] >= goto_tick for t in trace):
                arrived = True; break
            if trace[-1]["tick"] - goto_tick >= cap: break
        if time.time() - t0 > cap / 20 * 1.6 + 90: break  # wall safety only
    wall = round(time.time() - t0, 1)
    # trim trace to arrival tick
    if arrived:
        arr = min(t["tick"] for t in trace if t["cell"] == target and t["tick"] >= goto_tick)
        trace = [t for t in trace if t["tick"] <= arr]
    send("automatone trace off", 0.2); send("automatone stop", 0.2)
    result = analyse(trace, goto_tick, start, target, arrived) if goto_tick is not None else {"error": "no goto tick"}
    result.update(arena=name, sample=idx, pass_=arrived, cap_ticks=cap, wall_s=wall,
                  arena_hash=arena_hash, spec_hash=spec_hash, start_verified=verified,
                  start=start, target=target)
    print("FAIRRESULT " + json.dumps(result), flush=True)
    if not arrived:
        tail = [l.rstrip()[:300] for l in snapshot()[-800:]
                if any(k in l for k in ("Exception", "ERROR", "pathing", "automatone:"))]
        print("\n".join(tail[-15:]), flush=True)
    return result

if not wait_for(r"Done \(", 900):
    print("FAIR automatone FAIL server never started"); print("\n".join(snapshot()[-60:])); sys.exit(1)
print(f"FAIR automatone startup_wall_s={round(time.time() - t_proc, 1)}", flush=True)
send("gamerule doDaylightCycle false", 0.3); send("time set day", 0.3)
send("gamerule doMobSpawning false", 0.3)

forceloaded = set(); all_results = []
for arena in ARENAS:
    for i in range(1, arena[1] + 1):
        all_results.append(run_sample(arena, i, forceloaded))

print("FAIRSUMMARY automatone")
for arena in ARENAS:
    rs = [r for r in all_results if r["arena"] == arena[0]]
    passes = [r for r in rs if r["pass_"] and r["ticks"] is not None]
    ticks = [r["ticks"] for r in passes]
    hashes = sorted(set(r["arena_hash"] for r in rs))
    print(f"FAIRARENA {arena[0]} pass={len(passes)}/{len(rs)} cap={arena[2]} "
          f"ticks={ticks} median={statistics.median(ticks) if ticks else None} "
          f"range={(min(ticks), max(ticks)) if ticks else None} "
          f"hash_consistent={len(hashes) == 1} hash={hashes[0] if hashes else None} "
          f"start_verified={[r['start_verified'] for r in rs]}", flush=True)
send("stop", 2)
sys.exit(0)
