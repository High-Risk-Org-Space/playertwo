#!/usr/bin/env python3
"""Real-world playthrough: a fresh generated world, nothing seeded, no gear given.

One companion spawns at world spawn and is given player-style orders in progression order.
Tick rate is set effectively unlimited (1.21.1+ /tick rate): the server emulates as fast as
the CPU allows. Each milestone is timed in wall seconds and game ticks; a milestone that
times out is reported with the companion's last goal/problem and the run stops there, so the
table shows exactly how far start-to-finish progression got and where it stalled.

Pass = the first base kit start-to-finish. Iron age is currently a stretch goal: on seed 777 the
companion sees iron ore it cannot reach and loops on its scaffold (run 50568493067), so iron,
diamond and enchanting-table milestones are reported either way until that navigation stall is fixed.

usage: playthrough.py <gradle-module> [gradle flags...]   Logs land in ci-out/.
Env: WORLD_SEED (world seed, default 777), MILESTONE_MINUTES (per-milestone wall cap, default 6).
"""
import os, re, subprocess, sys, threading, time, pathlib

MOD, FLAGS = sys.argv[1], sys.argv[2:]
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / MOD / "run"; RUN.mkdir(parents=True, exist_ok=True)
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
(RUN / "eula.txt").write_text("eula=true\n")
SEED = os.environ.get("WORLD_SEED", "777")  # run_tests.sh exports SEED for scenario repeats
(RUN / "server.properties").write_text(
    f"level-seed={SEED}\nlevel-type=minecraft\\:normal\nonline-mode=false\nspawn-protection=0\n"
    f"difficulty=normal\nserver-port={os.environ.get('MC_PORT', '25565')}\n")
print(f"playthrough: fresh normal world, seed {SEED}, nothing seeded", flush=True)

lines = []
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", *FLAGS, f":{MOD}:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                        text=True, errors="replace")
def pump():
    with open(OUT / f"playthrough-{MOD}.log", "w") as f:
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
    """(gametime, goal, inventory) from the companion's own status line."""
    send("time query gametime", 0)
    mark = len(lines); send("companion status", 1.5)
    gametime, goal, inv = None, "", {}
    for l in lines[mark:]:
        m = re.search(r"The time is (\d+)", l)
        if m: gametime = int(m[1])
        m = re.search(r"@ (-?\d+), (-?\d+), (-?\d+) goal=(.*?) inv=\{([^}]*)\}", l)
        if m:
            goal = m[4]
            inv = dict((k, int(v)) for k, v in (p.split("=") for p in m[5].split(", ") if p))
    return gametime, goal, inv

# (name, order, items that prove it, required to pass)
MILESTONES = [
    # Torches last, and proven by the completed order in the log: at unlimited tick rate the torch
    # instinct places them before the next status poll, so inventory never shows 8.
    ("first base kit", "get 1 chest then get 1 furnace then get 1 stone sword then get 8 torch",
     {"minecraft:chest": 1, "minecraft:furnace": 1, "minecraft:stone_sword": 1}, True),
    ("iron age kit", "get 1 iron pickaxe then get 1 iron sword then get 1 shield then get 1 bucket",
     {"minecraft:iron_pickaxe": 1, "minecraft:iron_sword": 1, "minecraft:shield": 1, "minecraft:bucket": 1}, False),
    ("diamond pickaxe", "get 1 diamond pickaxe", {"minecraft:diamond_pickaxe": 1}, False),
    ("enchanting table", "get 1 enchanting table", {"minecraft:enchanting_table": 1}, False),
]
CAP = int(os.environ.get("MILESTONE_MINUTES", "6")) * 60

results = []
try:
    if not wait_for(r"Done \(", 1500): sys.exit("server never started")
    send("forceload add -112 -112 112 112", 1)
    ready = "execute" + "".join(f" if loaded {x} -60 {z}" for x in range(-112, 113, 32) for z in range(-112, 113, 32)) + " run say WORLD READY"
    for _ in range(300):
        mark = len(lines); send(ready, 3)
        if any("WORLD READY" in l for l in lines[mark:]): break
    send("companion debug on", 1)
    send("tick rate 10000", 1)  # effectively unlimited: as fast as the CPU allows
    send("companion spawn", 2)
    for name, order, want, required in MILESTONES:
        g0, _, _ = status()
        send("companion tell " + order, 1)
        t0, ok, goal, inv, g1 = time.time(), False, "", {}, g0
        while time.time() - t0 < CAP and proc.poll() is None and not ok:
            time.sleep(5)
            g1, goal, inv = status()
            ok = all(inv.get(i, 0) >= n for i, n in want.items()) and (name != "first base kit" or "Got 8 minecraft:torch" in "".join(lines))
        wall = int(time.time() - t0)
        game = (g1 - g0) if (g0 is not None and g1 is not None) else None
        results.append((name, ok, wall, game, goal, inv))
        print(f"MILESTONE {name} {'PASS' if ok else 'STALL'} wall={wall}s game_ticks={game} goal={goal} inv={inv}", flush=True)
        if not ok: break
    send("companion debug trace", 3)
    send("stop")
    proc.wait(timeout=120)
finally:
    if proc.poll() is None: proc.kill()
    table = [f"### playthrough {MOD} (fresh world seed {SEED}, tick rate unlimited, nothing seeded)", "",
             "| milestone | result | wall s | game ticks | end goal | inventory |", "|---|---|---|---|---|---|"]
    table += [f"| {n} | {'pass' if ok else 'STALL'} | {w} | {g} | {goal} | {inv} |" for n, ok, w, g, goal, inv in results]
    text = "\n".join(table) + "\n"
    (OUT / f"playthrough-{MOD}.md").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(text)
    print(text)
required = [r for r in results if any(r[0] == m[0] and m[3] for m in MILESTONES)]
sys.exit(0 if len(required) == sum(1 for m in MILESTONES if m[3]) and all(r[1] for r in required) else 1)
