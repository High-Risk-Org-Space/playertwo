#!/usr/bin/env python3
"""SPIKE ONLY (spike/playerengine): exercise PlayerEngine end to end on a superflat dev server.
Each task: arena, spawn PE entity, order via its command executor, poll /pespike status.
Pass/fail + wall time + game ticks are the benchmark evidence. Not part of the normal suite."""
import os, re, subprocess, sys, threading, time, pathlib

ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / "fabric-1.20.1" / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
(RUN / "server.properties").write_text(
    "level-type=minecraft\\:flat\nonline-mode=false\nspawn-protection=0\ndifficulty=easy\n"
    "generate-structures=false\nserver-port=25566\n")

lines = []
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", ":fabric-1.20.1:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT, text=True, errors="replace")
def pump():
    with open(OUT / "pe-spike.log", "w") as f:
        for line in proc.stdout:
            lines.append(line); f.write(line); f.flush()
threading.Thread(target=pump, daemon=True).start()

def send(cmd, pause=0.5):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def wait_for(pattern, secs):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in lines): return True
        time.sleep(1)
    return False

def status():
    mark = len(lines); send("pespike status", 1.2)
    for l in reversed(lines[mark:]):
        m = re.search(r"\[pespike\] status @ (-?\d+), (-?\d+), (-?\d+) health=([\d.]+) inv=\{([^}]*)\}", l)
        if m:
            inv = dict((k, int(v)) for k, v in (p.split("=") for p in m[5].split(", ") if p))
            return (int(m[1]), int(m[2]), int(m[3])), inv
    return None, {}

def gametime():
    mark = len(lines); send("time query gametime", 0.8)
    for l in reversed(lines[mark:]):
        m = re.search(r"The time is (\d+)", l)
        if m: return int(m[1])
    return -1

results = []
ONLY = os.environ.get("PE_ONLY", "")
def task(name, ox, setup, gear, order, check, limit_secs):
    if ONLY and name not in ONLY.split(","): return True
    send("kill @e[type=playertwo:pe_companion]", 1)
    send(f"forceload add {ox-16} -16 {ox+32} 16", 1)
    for c in setup: send(c, 0.3)
    send(f"pespike spawn {ox+1} -60 5", 2)
    for g in gear: send(g, 0.3)
    t0, g0 = time.time(), gametime()
    send(f"pespike order {order}", 1)
    ok, pos, inv = False, None, {}
    while time.time() - t0 < limit_secs and proc.poll() is None:
        pos, inv = status()
        if pos and check(pos, inv): ok = True; break
        time.sleep(3)
    dt, dg = time.time() - t0, gametime() - g0
    results.append((name, ok, round(dt), dg, pos, inv))
    print(f"PE-SPIKE {'PASS' if ok else 'FAIL'} {name}: {dt:.0f}s wall, {dg} game ticks, pos={pos}, inv={inv}", flush=True)
    if not ok:
        tail = [l.rstrip()[:300] for l in lines[-400:] if "pespike" in l or "ERROR" in l or "Exception" in l]
        print("\n".join(tail[-40:]), flush=True)
    return ok

if not wait_for(r"Done \(", 600):
    print("PE-SPIKE FAIL server never started"); print("\n".join(lines[-60:])); sys.exit(1)
print("PE-SPIKE server up", flush=True)
send("gamerule doDaylightCycle false", 0.3); send("time set day", 0.3)
send("gamerule doMobSpawning false", 0.3)

# A navigation: 3-high dirt wall across the path, goto beyond it (dig/climb/around is its choice)
task("goto-past-wall", 0,
     ["fill 10 -60 0 10 -58 10 minecraft:dirt"],
     ["pespike give minecraft:dirt 32"],
     "goto 20 -60 5",
     lambda pos, inv: abs(pos[0] - 20) <= 2 and abs(pos[2] - 5) <= 2, 150)

# B mine/collect: one oak tree, get its logs
task("get-oak-logs", 100,
     ["fill 104 -55 4 106 -53 6 minecraft:oak_leaves[persistent=true]",
      "fill 105 -60 5 105 -54 5 minecraft:oak_log"],
     ["pespike give minecraft:dirt 12"],
     "get oak_log 7",
     lambda pos, inv: inv.get("minecraft:oak_log", 0) >= 7, 150)

# C crafting chain: wooden pickaxe from a tree (planks, sticks, table, craft)
task("get-wooden-pickaxe", 200,
     ["fill 204 -55 4 206 -53 6 minecraft:oak_leaves[persistent=true]",
      "fill 205 -60 5 205 -54 5 minecraft:oak_log"],
     ["pespike give minecraft:dirt 12"],
     "get wooden_pickaxe 1",
     lambda pos, inv: inv.get("minecraft:wooden_pickaxe", 0) >= 1, 180)

# D mine stone with a given wooden pickaxe
task("get-cobblestone", 300,
     ["fill 305 -60 3 307 -58 7 minecraft:stone"],
     ["pespike give minecraft:wooden_pickaxe 1", "pespike give minecraft:dirt 12"],
     "get cobblestone 8",
     lambda pos, inv: inv.get("minecraft:cobblestone", 0) >= 8, 150)

# E combat: kill a zombie with a given sword
task("attack-zombie", 400,
     ["summon minecraft:zombie 406 -60 5 {PersistenceRequired:1b}"],
     ["pespike give minecraft:iron_sword 1", "pespike give minecraft:cooked_beef 4"],
     "attack zombie 1",
     lambda pos, inv: inv.get("minecraft:rotten_flesh", 0) >= 1, 150)

# F inventory/deposit: chest nearby, deposit everything
task("deposit-to-chest", 500,
     ["setblock 503 -60 5 minecraft:chest"],
     ["pespike give minecraft:dirt 64", "pespike give minecraft:cobblestone 32"],
     "deposit",
     lambda pos, inv: inv.get("minecraft:dirt", 0) == 0 and inv.get("minecraft:cobblestone", 0) == 0, 150)

# G farm: mature wheat patch
task("farm-wheat", 600,
     ["fill 603 -61 3 607 -61 7 minecraft:farmland[moisture=7]",
      "fill 603 -60 3 607 -60 7 minecraft:wheat[age=7]"],
     [],
     "harvest_farm",
     lambda pos, inv: inv.get("minecraft:wheat", 0) >= 5, 150)

print("PE-SPIKE SUMMARY")
for name, ok, dt, dg, pos, inv in results:
    print(f"  {'PASS' if ok else 'FAIL'} {name} {dt}s {dg}ticks")
send("stop", 2)
sys.exit(0 if all(r[1] for r in results) else 1)
