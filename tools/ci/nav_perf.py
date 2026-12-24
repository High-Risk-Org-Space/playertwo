#!/usr/bin/env python3
"""SPIKE ONLY: shared navigation performance benchmark, identical on
spike/nav-perf-{pe,automatone,approach}. Same arenas, same kit, caps in
game ticks. Engine from NAV_ENGINE env or branch name. Benchmark only."""
import os, re, subprocess, sys, threading, time, pathlib, math
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from stall import StallDetector, GoalFailureDetector

BRANCH = os.environ.get("GITHUB_REF_NAME", "")
ENGINE = os.environ.get("NAV_ENGINE") or (
    "pe" if "nav-perf-pe" in BRANCH else
    "automatone" if "automatone" in BRANCH else "approach")
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / "fabric-1.20.1" / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text(
    "level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\n"
    "generate-structures=false\nserver-port=25567\nsimulation-distance=10\nview-distance=10\n")

lines = []; t_proc = time.time()
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", ":fabric-1.20.1:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT, text=True, errors="replace")
def pump():
    with open(OUT / f"nav-perf-{ENGINE}.log", "w") as f:
        for line in proc.stdout:
            lines.append(line); f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.4):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def wait_for(pattern, secs):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in lines): return True
        time.sleep(0.5)
    return False

def gametime():
    mark = len(lines); send("time query gametime", 0.7)
    for l in reversed(lines[mark:]):
        m = re.search(r"The time is (\d+)", l)
        if m: return int(m[1])
    return None

def pos(near=None):
    mark = len(lines)
    send("pespike status" if ENGINE == "pe" else "companion status", 0.4)
    cands = []
    for l in lines[mark:]:
        m = re.search(r"@ (-?\d+), (-?\d+), (-?\d+)", l)
        if m: cands.append((int(m[1]), int(m[2]), int(m[3])))
    if not cands: return None
    if near: return min(cands, key=lambda c: math.dist(c, near))
    return cands[-1]

KIT = [("minecraft:stone_pickaxe", 1), ("minecraft:stone_axe", 1),
       ("minecraft:stone_shovel", 1), ("minecraft:dirt", 64),
       ("minecraft:cobblestone", 64), ("minecraft:water_bucket", 2)]

def arena(name, ox, setup, start, target, cap_ticks):
    if ENGINE == "pe": send("kill @e[type=playertwo:pe_companion]", 1)
    else: send("companion dismiss", 1)
    x1 = ox + (560 if name == "long500" else 48)
    fx = ox - 16
    while fx < x1:
        send(f"forceload add {fx} -16 {min(fx+191, x1)} 16", 0.5); fx += 192
    for c in setup: send(c, 0.25)
    if ENGINE == "pe":
        send(f"pespike spawn {start[0]} {start[1]} {start[2]}", 2)
        for item, n in KIT: send(f"pespike give {item} {n}", 0.25)
    else:
        here = f"execute positioned {start[0]} {start[1]} {start[2]} run "
        send(here + "companion spawn", 1)
        send(here + "companion tell stay", 0.5)
        send(here + "companion tell remove all orders", 0.5)
        for item, n in KIT: send(here + f"companion give {item} {n}", 0.25)
    p0 = pos(start)
    if p0 is None or math.dist(p0, start) > 6:
        print(f"NAVPERF {ENGINE} {name} spawn-check p0={p0} start={start}", flush=True)
    g0 = gametime(); t0 = time.time()
    if ENGINE == "pe": send(f"pespike order goto {target[0]} {target[1]} {target[2]}", 0.5)
    elif ENGINE == "automatone": send(f"automatone goto {target[0]} {target[1]} {target[2]}", 0.5)
    else: send(f"execute positioned {start[0]} {start[1]} {start[2]} run companion tell go to {target[0]} {target[1]} {target[2]}", 0.5)
    first_move = None; ok = False; p = p0; g = g0
    stall = StallDetector(stall_ticks=1200); log_seen = len(lines); abort = None
    goal_failure = GoalFailureDetector()
    while proc.poll() is None:
        time.sleep(0.5)
        p = pos(target); g = gametime()
        if g is not None and p is not None:
            abort = goal_failure.observe(lines[log_seen:]) or stall.observe(g, (p, tuple(target)), lines[log_seen:]); log_seen = len(lines)
            if abort: break
        if p and p0 and first_move is None and p != p0:
            first_move = round(time.time() - t0, 1)
        if p and math.dist(p, target) <= 2.5: ok = True; break
        if g is not None and g0 is not None and g - g0 >= cap_ticks: break
        if time.time() - t0 > cap_ticks / 20 * 2 + 120: break  # wall safety only
    wall = round(time.time() - t0, 1)
    ticks = (g - g0) if (g is not None and g0 is not None) else None
    tps = round(ticks / wall, 2) if ticks and wall else None
    if abort: print(f"NAVPERF {ENGINE} {name} EARLY-ABORT {abort}", flush=True)
    print(f"NAVPERF {ENGINE} {name} {'PASS' if ok else 'FAIL'} ticks={ticks} wall_s={wall} "
          f"eff_tps={tps} first_move_s={first_move} start={p0} end={p} target={target} cap_ticks={cap_ticks}", flush=True)
    if not ok:
        tail = [l.rstrip()[:300] for l in lines[-600:]
                if any(k in l for k in ("snapshot pos", "goal=", "Exception", "ERROR", "pathing", "stuck", "no reachable"))]
        print("\n".join(tail[-25:]), flush=True)
    return ok

if not wait_for(r"Done \(", 900):
    print(f"NAVPERF {ENGINE} FAIL server never started"); print("\n".join(lines[-60:])); sys.exit(1)
startup = round(time.time() - t_proc, 1)
print(f"NAVPERF {ENGINE} startup_wall_s={startup} (process start to Done, includes Gradle)", flush=True)
for l in lines:
    if any(k in l for k in ("ModIntelligence", "mods scanned", "entries", "RAG")):
        print("NAVPERF startup-line:", l.rstrip()[:250], flush=True)
send("gamerule doDaylightCycle false", 0.3); send("time set day", 0.3)
send("gamerule doMobSpawning false", 0.3)
g_a, t_a = gametime(), time.time(); time.sleep(10); g_b = gametime()
if g_a is not None and g_b is not None:
    print(f"NAVPERF {ENGINE} idle_eff_tps={round((g_b-g_a)/(time.time()-t_a),2)}", flush=True)

plat = lambda ox, x1: [f"fill {ox-4} 63 -8 {ox+x1} 63 18 minecraft:stone"]
results = []
results.append(arena("wall", 0, plat(0, 48) + ["fill 8 64 -4 8 67 14 minecraft:stone"],
                     (2, 64, 5), (14, 64, 5), 2400))
results.append(arena("cliff", 100, plat(100, 48) + ["fill 110 64 -4 120 69 14 minecraft:stone"],
                     (102, 64, 5), (115, 70, 5), 2400))
results.append(arena("water", 200, plat(200, 48) + ["fill 208 61 -4 215 63 14 minecraft:stone",
                     "fill 208 64 -4 215 66 14 minecraft:water"],
                     (202, 64, 5), (219, 64, 5), 2400))
results.append(arena("traverse40", 300, plat(300, 48) + ["fill 312 62 -4 313 63 14 minecraft:air",
                     "fill 324 64 -4 324 66 14 minecraft:dirt"],
                     (302, 64, 5), (342, 64, 5), 2400))
results.append(arena("underground", 400,
                     ["fill 400 -64 0 424 -55 10 minecraft:stone",
                      "fill 402 -60 4 404 -58 6 minecraft:air",
                      "fill 420 -60 4 422 -58 6 minecraft:air"],
                     (403, -60, 5), (421, -60, 5), 2400))
results.append(arena("long500", 1000, [f"fill 996 63 -8 1560 63 18 minecraft:stone"],
                     (1002, 64, 5), (1502, 64, 5), 6000))
print(f"NAVPERF {ENGINE} SUMMARY {sum(results)}/{len(results)} pass")
send("stop", 2)
sys.exit(0)
