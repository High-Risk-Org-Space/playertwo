#!/usr/bin/env python3
"""Whole-chain real-world playthrough: a fresh generated world, nothing seeded, no gear given.

One companion spawns at world spawn and is given player-style orders in progression order:
base kit -> shelter -> iron -> diamond gear/supplies -> lapis + enchanting -> nether portal ->
nether -> fortress -> blaze rods -> ghast tears -> back to the overworld -> ender pearls ->
eyes of ender + glass -> stronghold -> enter the end -> dragon -> respawn -> dragon again.
Tick rate is set effectively unlimited (1.21.1+ /tick rate): the server emulates as fast as
the CPU allows, so wall time is CPU time, not game time; both are reported per milestone.

Each milestone is proved by the companion's own completion lines in the log since the order
was given, its inventory, and/or the dimension it is standing in (status is read in every
dimension, so a companion in the nether/end is not invisible). A milestone that fails in the
log, or runs past its game-tick cap, stops the run there: the failure dump (status in every
dimension, the companion's `why`, final state/block map, last few distinct snapshots, collapsed
movement waypoints, a meaningful decision/action timeline, and the milestone's meaningful
plan/step/problem lines) is printed, appended to the step summary and saved as
ci-out/failure-playthrough-<milestone>.txt. Nothing is seeded or skipped to get further:
the table shows exactly how far start-to-finish progression got and where it stalled.

Pass = every milestone. usage: playthrough.py <gradle-module> [gradle flags...]  Logs in ci-out/.
Env: WORLD_SEED (default 777), MILESTONE_DAYS (override every per-milestone cap, game days),
TOTAL_MINUTES (whole-run wall CI safety limit only, default 80; never milestone judgement).

Segments (spec: tools/ci/SEGMENTS.md): a checkpoint is items only — inventory plus
chest storage, never a world snapshot or seed. SEGMENT=<name> runs only that segment's
milestones (see SEGMENTS), spawning in a brand-new world (any seed; world/seed must not
matter) with its defined starting inventory/chest (SEGMENT_START_STATES) and defined
target, so every segment runs in parallel across varied seeds and all failures surface
in one go; no segment gates another. CHECKPOINT_OUT saves the segment end state for
comparison with the next segment's defined start. The default SEGMENT=all in a fresh
world with nothing seeded is the unseeded start-to-finish run, kept as final proof only.
"""
import json, os, re, shutil, subprocess, sys, threading, time, pathlib
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from dump_format import clean_section, collapse, meaningful_debug
from stall import StallDetector, GoalFailureDetector
from checkpoint_prune import prune as prune_checkpoint

MOD, FLAGS = sys.argv[1], sys.argv[2:]
ROOT = pathlib.Path.cwd(); OUT = ROOT / "ci-out"; OUT.mkdir(exist_ok=True)
RUN = ROOT / MOD / "run"; RUN.mkdir(parents=True, exist_ok=True)
SEGMENT = os.environ.get("SEGMENT", "all")
SEGMENT_START = os.environ.get("SEGMENT_START", "defined")  # defined | checkpoint | fresh
if os.environ.get("CHECKPOINT_SPAWN") == "defined": SEGMENT_START = "defined"  # alias used by segment lanes
CHECKPOINT_IN = os.environ.get("CHECKPOINT_IN", "")
CHECKPOINT_OUT = os.environ.get("CHECKPOINT_OUT", "")
MERGE_IN = [d for d in os.environ.get("MERGE_IN", "").split(",") if d]
checkpoint = None
def resolve_checkpoint(raw):
    """The dir holding checkpoint.json, wherever the artifact layout put it: at the
    download root, or nested under checkpoint-<segment>/ (upload-artifact preserves
    paths from the least common ancestor, which varies with the upload path)."""
    src = pathlib.Path(raw)
    if (src / "checkpoint.json").exists(): return src
    found = sorted(src.rglob("checkpoint.json"), key=lambda p: len(p.parts)) if src.exists() else []
    if len(found) == 1: return found[0].parent
    listing = sorted(str(p) for p in src.rglob("*"))[:50] if src.exists() else ["<dir does not exist>"]
    sys.exit(f"checkpoint.json not found under {raw!r} ({len(found)} candidates); contents: {listing}")
subprocess.run(["rm", "-rf", str(RUN / "world"), str(RUN / "config" / "playertwo")])
if CHECKPOINT_IN:
    src = resolve_checkpoint(CHECKPOINT_IN)
    checkpoint = json.loads((src / "checkpoint.json").read_text())
    shutil.copytree(src / "world", RUN / "world")
    if (src / "config" / "playertwo").exists():
        shutil.copytree(src / "config" / "playertwo", RUN / "config" / "playertwo")
    print(f"playthrough segment {SEGMENT}: restored checkpoint from segment "
          f"{checkpoint.get('segment')} (milestones done: {checkpoint.get('milestones')}, "
          f"at {checkpoint.get('pos')} in {checkpoint.get('dim')})", flush=True)
(RUN / "eula.txt").write_text("eula=true\n")
SEED = os.environ.get("WORLD_SEED", "777")  # run_tests.sh exports SEED for scenario repeats
(RUN / "server.properties").write_text(
    f"level-seed={SEED}\nlevel-type=minecraft\\:normal\nonline-mode=false\nspawn-protection=0\n"
    f"difficulty=normal\nmax-tick-time=-1\nserver-port={os.environ.get('MC_PORT', '25565')}\n")
print(f"playthrough segment {SEGMENT}: " + (f"checkpoint state, seed {SEED}" if checkpoint
      else f"fresh normal world, seed {SEED}, nothing seeded"), flush=True)

lines = []
def set_tick_rate(rate, pause=0.5):
    """Unlimited TPS on every loader: vanilla /tick rate on 1.21.1+, the test-only /p2tick hook on 1.20.1."""
    if "1.20.1" in MOD:
        send("p2tick " + ("normal" if str(rate) == "20" else "sprint"), pause)
    else:
        send("tick rate " + str(rate), pause)
# Test servers only: enables the test-only /p2tick sprint hook, which gives 1.20.1 unlimited TPS.
SPRINT_ENV = dict(os.environ, PLAYERTWO_TEST_TICK_SPRINT="true")
SPRINT_ENV["JAVA_TOOL_OPTIONS"] = (os.environ.get("JAVA_TOOL_OPTIONS", "") + " -Dplayertwo.test.tickSprint=true").strip()
proc = subprocess.Popen(["sh", "./gradlew", "--no-daemon", "--console=plain", *FLAGS, f":{MOD}:runServer"],
                        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                        text=True, errors="replace", env=SPRINT_ENV)
def pump():
    with open(OUT / f"playthrough-{MOD}.log", "w") as f:
        for line in proc.stdout:
            lines.append(line); f.write(line); f.flush()
pump_thread = threading.Thread(target=pump, daemon=True)
pump_thread.start()

def send(cmd, pause=0.5):
    proc.stdin.write(cmd + "\n"); proc.stdin.flush(); time.sleep(pause)

def wait_for(pattern, secs):
    end = time.time() + secs
    while time.time() < end and proc.poll() is None:
        if any(re.search(pattern, l) for l in lines): return True
        time.sleep(1)
    return False

DIMS = ("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")
_status_seq = 0

def _wait_bracket(mark, start_marker, end_marker, timeout=15.0):
    end = time.time() + timeout
    while time.time() < end and proc.poll() is None:
        seg = lines[mark:]
        end_idx = next((i for i, l in enumerate(seg) if end_marker in l), None)
        if end_idx is not None:
            start_idx = next((i for i, l in enumerate(seg[:end_idx]) if start_marker in l), None)
            if start_idx is None:
                return None
            return seg[start_idx + 1:end_idx]
        time.sleep(0.05)
    return None

def status():
    """(gametime, dimension, goal, inventory, position) for the companion, whichever dimension it is in."""
    global _status_seq
    gametime, found = None, None
    for i, dim in enumerate(DIMS):
        _status_seq += 1
        tok = _status_seq
        start_marker = f"STATUS_START {tok} {dim}"
        end_marker = f"STATUS_END {tok} {dim}"
        mark = len(lines)
        send(f"say {start_marker}", 0)
        if i == 0:
            send("time query gametime", 0)
        send(f"execute in {dim} run companion status", 0)
        send(f"say {end_marker}", 0)
        bracket = _wait_bracket(mark, start_marker, end_marker, 15.0)
        if bracket is None:
            continue
        for l in bracket:
            m = re.search(r"The time is (\d+)", l)
            if m: gametime = int(m[1])
            m = re.search(r"@ (-?\d+), (-?\d+), (-?\d+) goal=(.*?) inv=\{([^}]*)\}(?: xp=(\d+))?", l)
            if m:
                inv = dict((k, int(v)) for k, v in (p.split("=") for p in m[5].split(", ") if p))
                found = (dim, m[4], inv, (int(m[1]), int(m[2]), int(m[3])))
    if found is None: return gametime, None, "", {}, None
    return gametime, *found

def send_order(dim, pos, order):
    """Send companion tell bracketed by ORDER_START/ORDER_END; return (order_mark, missing)."""
    global _status_seq
    _status_seq += 1
    tok = _status_seq
    start_marker = f"ORDER_START {tok}"
    end_marker = f"ORDER_END {tok}"
    order_mark = len(lines)
    # Addressed by dimension/position: plain "companion tell" only reaches a companion
    # in the console's dimension, and most of this chain happens in the nether/end.
    at = f"execute in {dim} positioned {pos[0]} {pos[1]} {pos[2]} run " if dim and pos else ""
    send(f"say {start_marker}", 0)
    send(at + "companion tell " + order, 0)
    send(f"say {end_marker}", 0)
    bracket = _wait_bracket(order_mark, start_marker, end_marker, 15.0)
    missing = bracket is not None and any("You don't have a companion here" in l for l in bracket)
    return order_mark, missing

def failure_dump(name, cap, secs, order, mark, dim, pos):
    """Evidence for a stalled milestone, captured while the companion is still where it stalled:
    status in every dimension, its `why`, and the bounded in-game failure dump (final state,
    block map, last few snapshots, movement waypoints, decision/action timeline). The full raw
    log remains in the artifact; the visible dump does not repeat snapshot/trace/event tails."""
    out = [f"FAILURE DUMP: playthrough milestone {name!r} ({secs} game ticks of {cap} game-tick cap, order={order!r}, "
           f"dimension={dim}, pos={pos}, server={'alive' if proc.poll() is None else 'EXITED'})",
           f"inputs: seed={SEED} segment={SEGMENT} module={MOD} checkpoint={checkpoint} sha={os.environ.get('GITHUB_SHA', '?')} "
           f"run={os.environ.get('GITHUB_RUN_ID', '?')} difficulty=normal tick=10000 order={order!r}"]
    if proc.poll() is None:
        for d in DIMS:
            m0 = len(lines)
            try: send(f"execute in {d} run companion status", 0.8)
            except (BrokenPipeError, OSError): break
            seg = [l.rstrip() for l in lines[m0:] if " goal=" in l or "No companions" in l]
            out += [f"status[{d}]:"] + (seg[-6:] or ["  (no reply)"])
        at = f"execute in {dim} positioned {pos[0]} {pos[1]} {pos[2]} run " if dim and pos else ""
        for label, cmd in (("why (goal, plan step, next, trouble)", at + "companion tell why"),
                           ("failure dump (state/plan context/inventory/tools/POIs/directions/block map/"
                            "last snapshots/movement timeline/decisions)", at + "companion debug dump")):
            m0 = len(lines)
            try: send(cmd, 1.0)
            except (BrokenPipeError, OSError): break
            seg = [l.rstrip() for l in lines[m0:] if "The time is" not in l]
            out += [f"{label}:"] + (clean_section(seg) or ["  (no reply)"])
    keys = ("goal ", "plan for", "step ", "problem:", "instinct", "STUCK", "diag", "farming", "farmed",
            "breaking off", "healed", "no reachable", "portal", "dragon", "scaffold",
            "lost track", "explore", "end:", "build ", "fall clutch", "health=", "died", "fell", "tool broke", "tools=", "respawned", "retrieved", "escape")
    recent, recent_total = meaningful_debug(lines[mark:], keys, limit=40)
    out += [f"meaningful debug lines for this milestone (last {len(recent)} distinct of {recent_total}, repeats collapsed):"] + recent
    said = [l.rstrip() for l in lines[mark:] if "<Player Two>" in l or "couldn't" in l or "I need" in l]
    said = collapse(said, 20)
    out += [f"companion lines for this milestone (last {len(said)} distinct, repeats collapsed):"] + said
    text = "\n".join(out) + "\n"
    slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
    (OUT / f"failure-playthrough-{slug}.txt").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f: f.write("\n```\n" + text + "```\n")
    print(text, flush=True)
    return text

# (name, order, cap game days, proof) -- 24000 ticks/day. Conversion 2026-12-22, no disguised raise:
# old wall cap -> observed game_ticks (runs 50947131134/50957419523/50960868738) -> new cap:
# shelter 8m -> n/a (g0 unrecorded) -> 1d; base kit 14m -> 8011-15400 -> 2d; iron 12m -> 14881-38476 -> 3d;
# diamond pickaxe 10m -> 15338-67585 -> 5d; diamond gear 36m -> 406414-750336 (17-31d) -> 40d;
# bow/food 26m -> stall 2715897-4420101, no pass -> 30d (below stall evidence).
# Recalc 2026-12-22 run 50982577441 + 50971743432: iron pass 142502 ticks (5.94d) and 4798 -> 7d;
# diamond pickaxe progressing stall 121325 ticks at 5d cap, step 3/10, iron pickaxe broke at depth -> 10d;
# diamond gear pass 899595 ticks (37.5d) -> 50d. Caps from observed pass/progress evidence, not wall.
# never reached: provisional day caps, tightened from evidence once reached, wall is CI safety only. -- proof keys: inv {item: n}, log [regex...] (all must appear
# since the order), dim (dimension the companion must be standing in). Items that get placed,
# worn, eaten or consumed are proved by their "Got ..." completion line, not by inventory.
def got(item, n=1): return rf"Got {n} minecraft:{item}\."
MILESTONES = [
    # Shelter first, at spawn on the surface: a build anchors where the companion stands, and
    # ordering it after the base kit anchored it underground at y=18 (coal prospecting), where
    # gathering oak planks meant escaping to the surface and the escape staircase looped with
    # no height gain for the whole cap (run 50593428083).
    ("shelter", "build a shelter", 1, {"log": [r"Built the shelter\.", r"shelter chest .* is storage:",
                                               r"respawn point set|no bed gettable here"]}),
    # Proof by completion lines, not inventory: by the next status poll the furnace may be
    # standing as a station and idle chores may already have moved the companion on
    # (foundation run 50607468206 completed the kit, then froze out of range on idle work
    # while the harness waited for inventory that was placed, not held).
    ("first base kit", "get 1 chest then get 1 furnace then get 1 stone sword then get 8 torch", 2,
     {"log": [got("chest"), got("furnace"), got("stone_sword"), got("torch", 8)]}),
    ("iron age kit", "get 1 iron pickaxe then get 1 iron sword then get 1 shield then get 1 bucket", 7,
     {"log": [got("iron_pickaxe"), got("iron_sword"), got("shield"), got("bucket")]}),
    ("diamond pickaxe", "get 1 diamond pickaxe", 10, {"log": [got("diamond_pickaxe")]}),
    ("diamond gear",
     "get 1 diamond sword then get 1 diamond helmet then get 1 diamond chestplate"
     " then get 1 diamond leggings then get 1 diamond boots", 50,
     {"log": [got("diamond_sword"), got("diamond_helmet"), got("diamond_chestplate"),
              got("diamond_leggings"), got("diamond_boots")]}),
    ("bow, arrows, food and blocks",
     "get 1 bow then get 64 arrow then get 16 cooked beef then get 64 cobblestone", 30,
     {"log": [got("bow"), got("arrow", 64), got("cooked_beef", 16), got("cobblestone", 64)]}),
    ("lapis and enchanting",
     "get 3 lapis lazuli then get 1 enchanting table then enchant diamond sword", 10,
     {"log": [got("lapis_lazuli", 3), got("enchanting_table"), r"Enchanted diamond sword"]}),
    ("nether portal frame", "get 1 flint and steel then build a nether portal", 5,
     {"log": [got("flint_and_steel"), r"Built the portal frame\."]}),
    ("enter the nether", "enter the nether", 2,
     {"dim": "minecraft:the_nether", "log": [r"I'm in the nether\."]}),
    ("find a fortress", "find a fortress", 15, {"dim": "minecraft:the_nether", "log": [r"Found a fortress\."]}),
    ("blaze rods", "get 12 blaze rod", 10, {"dim": "minecraft:the_nether", "log": [got("blaze_rod", 12)]}),
    ("ghast tears", "get 6 ghast tear", 10, {"dim": "minecraft:the_nether", "log": [got("ghast_tear", 6)]}),
    ("return to the overworld", "return to the overworld", 5,
     {"dim": "minecraft:overworld", "log": [r"I'm back in the overworld\."]}),
    ("ender pearls", "get 24 ender pearl", 15, {"log": [got("ender_pearl", 24)]}),
    ("eyes of ender and glass", "get 20 eye of ender then get 28 glass", 10,
     {"log": [got("ender_eye", 20), got("glass", 28)]}),
    ("find the stronghold", "find the stronghold", 15,
     {"log": [r"Found where the stronghold should be\."]}),
    ("enter the end", "enter the end", 10,
     {"dim": "minecraft:the_end", "log": [r"I'm in the end\."]}),
    ("dragon fight", "fight the dragon", 5,
     {"dim": "minecraft:the_end", "log": [r"The dragon is down\."]}),
    ("respawn the dragon", "respawn the dragon", 3,
     {"dim": "minecraft:the_end", "log": [r"The dragon is back\."]}),
    ("dragon fight again", "fight the dragon", 5,
     {"dim": "minecraft:the_end", "log": [r"The dragon is down\."]}),
]
# Segment dependency chain (see .github/workflows/playthrough-segments.yml):
#   foundation -> iron -> diamond -> enchant --+
#                                 -> nether ---+-> finale (base: enchant checkpoint,
#                                 -> pearls ---+   merged deltas: nether + pearls)
SEGMENTS = {
    "foundation": ["shelter", "first base kit"],
    "iron": ["iron age kit"],
    "diamond": ["diamond pickaxe", "diamond gear", "bow, arrows, food and blocks"],
    "enchant": ["lapis and enchanting"],
    "nether": ["nether portal frame", "enter the nether", "find a fortress",
               "blaze rods", "ghast tears", "return to the overworld"],
    "pearls": ["ender pearls"],
    "finale": ["eyes of ender and glass", "find the stronghold", "enter the end",
               "dragon fight", "respawn the dragon", "dragon fight again"],
}
# Defined checkpoint states: each segment's input is the previous segment's defined
# end state (items in inventory, bulk in a chest beside spawn), and its target is its
# milestone list. Segments therefore start independently and run in parallel; a failure
# in shelter/iron no longer hides diamond/branches/finale failures. Quantities are the
# milestone outputs plus the working kit a player would be carrying at that point.
_DIAMOND_KIT = {"minecraft:diamond_pickaxe": 1, "minecraft:diamond_sword": 1,
                "minecraft:diamond_helmet": 1, "minecraft:diamond_chestplate": 1,
                "minecraft:diamond_leggings": 1, "minecraft:diamond_boots": 1,
                "minecraft:bow": 1, "minecraft:arrow": 64, "minecraft:cooked_beef": 16,
                "minecraft:cobblestone": 64, "minecraft:shield": 1, "minecraft:bucket": 1,
                "minecraft:crafting_table": 1, "minecraft:furnace": 1, "minecraft:torch": 16,
                "minecraft:dirt": 32, "minecraft:stick": 8}
SEGMENT_START_STATES = {
    "foundation": {"inv": {}, "chest": {}},
    "iron": {"inv": {"minecraft:crafting_table": 1, "minecraft:chest": 1, "minecraft:furnace": 1,
                      "minecraft:stone_sword": 1, "minecraft:torch": 8, "minecraft:stone_pickaxe": 1,
                      "minecraft:wooden_axe": 1, "minecraft:birch_planks": 8, "minecraft:birch_log": 4,
                      "minecraft:dirt": 16, "minecraft:cobblestone": 8, "minecraft:stick": 4},
             "chest": {"minecraft:birch_log": 8, "minecraft:cobblestone": 32}},
    # Diamond spec: brand-new world any seed, items only. Iron pickaxe + full iron
    # armour + iron sword/shield/bucket and working kit in inventory, bulk in chest
    # beside spawn; no shelter/base/POI/world state carries over.
    "diamond": {"inv": {"minecraft:iron_pickaxe": 1, "minecraft:iron_sword": 1, "minecraft:shield": 1,
                         "minecraft:iron_helmet": 1, "minecraft:iron_chestplate": 1,
                         "minecraft:iron_leggings": 1, "minecraft:iron_boots": 1,
                         "minecraft:bucket": 1, "minecraft:crafting_table": 1, "minecraft:furnace": 1,
                         "minecraft:torch": 16, "minecraft:stone_pickaxe": 1, "minecraft:cobblestone": 32,
                         "minecraft:dirt": 16, "minecraft:birch_planks": 8, "minecraft:stick": 8,
                         "minecraft:cooked_beef": 8},
                "chest": {"minecraft:cobblestone": 64, "minecraft:birch_log": 16}},
    "enchant": {"inv": dict(_DIAMOND_KIT), "chest": {"minecraft:cobblestone": 64}},
    "nether": {"inv": dict(_DIAMOND_KIT), "chest": {"minecraft:cobblestone": 64}},
    "pearls": {"inv": dict(_DIAMOND_KIT), "chest": {"minecraft:cobblestone": 64}},
    "finale": {"inv": {**_DIAMOND_KIT, "minecraft:blaze_rod": 12, "minecraft:ghast_tear": 6,
                        "minecraft:ender_pearl": 24, "minecraft:flint_and_steel": 1,
                        "minecraft:obsidian": 10, "minecraft:enchanting_table": 1,
                        "minecraft:lapis_lazuli": 3},
               "chest": {"minecraft:cobblestone": 64}},
}
if SEGMENT != "all":
    if SEGMENT not in SEGMENTS: sys.exit(f"unknown SEGMENT {SEGMENT!r}; known: {sorted(SEGMENTS)}")
    MILESTONES = [m for m in MILESTONES if m[0] in SEGMENTS[SEGMENT]]

# A failure the companion reports itself ends the milestone at once instead of burning its cap:
# the queued remainder of a chained order cannot prove the milestone once one link has failed.
# Only the companion's own say-lines count: a debug "problem: I couldn't find or reach enough
# coal_ore" is a transient plan failure it replans around (run 50593189915 aborted on one at 17s
# while it was still mining), whereas "<Player Two> I couldn't ..." is a goal that has ended.
FAILURE = re.compile(
                     r"<Player Two> (I couldn't(?! build the (shelter|portal frame)| reach the rest of that tree| get my things back)|I didn't understand|I don't know how to get|"
                     r"I fell at|.*no fortress found|.*the eye didn't fly|.*I've thrown \d+ eyes|"
                     r".*there's no (lit portal|end portal)|.*I don't know a place|"
                     r".*need eyes of ender|.*dug down to .*no end portal|"
                     r".*lava or water blocks the way down|.*not allowed to dig)")
CAP_OVERRIDE = os.environ.get("MILESTONE_DAYS")
TOTAL = int(os.environ.get("TOTAL_MINUTES", "80")) * 60  # wall CI safety only

def proved(proof, dim, inv, log):
    if "dim" in proof and dim != proof["dim"]: return False
    if any(inv.get(i, 0) < n for i, n in proof.get("inv", {}).items()): return False
    return all(re.search(p, log) for p in proof.get("log", []))

results = []
try:
    if not wait_for(r"Done \(", 1500):
        rc = proc.poll()
        if rc is not None:
            pump_thread.join(timeout=5)
        tail = [l.rstrip() for l in lines[-40:] if l.strip()]
        msg = (f"server exited early (code {rc}) before starting" if rc is not None
               else "server never started (timed out waiting for Done)")
        if tail:
            print(f"{msg}; last {len(tail)} log lines:\n" + "\n".join(tail), flush=True)
        sys.exit(msg)
    send("forceload add -112 -112 112 112", 1)
    ready = "execute" + "".join(f" if loaded {x} -60 {z}" for x in range(-112, 113, 32) for z in range(-112, 113, 32)) + " run say WORLD READY"
    for _ in range(300):
        mark = len(lines); send(ready, 3)
        if any("WORLD READY" in l for l in lines[mark:]): break
    send("companion debug on", 1)
    # Normal tick rate until the first order is in: at unlimited rate the wall-clock pauses
    # around spawn/checkpoint loading are tens of thousands of game ticks of idle chores, so
    # the "first order immediately" below actually arrived after the companion had wandered
    # off, tooled up and anchored the shelter on a tree canopy (segment runs 50601101492 et al).
    # A player standing there orders promptly; the unlimited rate starts with the order.
    set_tick_rate(20, 1)
    if checkpoint:
        # The companion is an entity in the saved world; forceload where it was left so it loads.
        cx, cy, cz = checkpoint["pos"] or [0, 64, 0]
        send(f"execute in {checkpoint['dim'] or 'minecraft:overworld'} run forceload add {cx-32} {cz-32} {cx+32} {cz+32}", 2)
        for _ in range(45):
            g1, dim, goal, inv, pos = status()
            if dim is not None: break
            time.sleep(2)
        if dim is None: sys.exit(f"checkpoint companion never loaded (expected at {checkpoint['pos']} in {checkpoint['dim']})")
        print(f"checkpoint companion loaded at {pos} in {dim} goal={goal} inv={inv}", flush=True)
        for merge_dir in MERGE_IN:
            msrc = resolve_checkpoint(merge_dir)
            other = json.loads((msrc / "checkpoint.json").read_text())
            for item, n in sorted(other["inv"].items()):
                delta = n - other.get("start_inv", {}).get(item, 0)
                if delta > 0:
                    print(f"merge: +{delta} {item} earned in segment {other.get('segment')}", flush=True)
                    send(f"execute in {dim} run companion give {item} {delta}", 0.5)
        if MERGE_IN: g1, dim, goal, inv, pos = status()
    else:
        send("companion spawn", 2)
        if SEGMENT != "all" and SEGMENT_START == "defined":
            state = SEGMENT_START_STATES[SEGMENT]
            for _ in range(45):
                g1, dim, goal, inv, pos = status()
                if dim is not None: break
                time.sleep(2)
            if dim is None: sys.exit("defined-start companion never loaded after spawn")
            print(f"defined checkpoint start segment={SEGMENT} target={SEGMENTS[SEGMENT]} "
                  f"inv={state['inv']} chest={state['chest']} at {pos} in {dim}", flush=True)
            for item, n in sorted(state["inv"].items()):
                send(f"execute in {dim} run companion give {item} {n}", 0.3)
            if state["chest"]:
                cx, cy, cz = pos[0] + 2, pos[1], pos[2]
                send(f"execute in {dim} run setblock {cx} {cy} {cz} minecraft:chest", 0.5)
                items = ",".join(
                    '{Slot:%d,id:"%s",count:%d}' % (i, item, n)
                    for i, (item, n) in enumerate(sorted(state["chest"].items())))
                send(f"execute in {dim} run data merge block {cx} {cy} {cz} {{Items:[{items}]}}", 0.5)
                print(f"defined checkpoint chest at {cx},{cy},{cz}: {state['chest']}", flush=True)
            g1, dim, goal, inv, pos = status()
            print(f"defined checkpoint loaded inv={inv}", flush=True)
    run_start = time.time()
    # No idle gap between milestones: at unlimited tick rate a few wall seconds of status
    # polling is tens of thousands of game ticks, in which idle chores prospect far underground
    # and the companion unloads with its chunks, so the next order is never delivered
    # ("out of range, last seen", run 50594026544). Carry the last status over and order at once,
    # the way a player standing there would.
    # First order immediately after spawn, before idle chores move the anchor: shelter builds
    # where the companion stands, and a slope anchor got it stuck on its own roof (run 50594830806).
    if not checkpoint and not (SEGMENT != "all" and SEGMENT_START == "defined"):
        g1, dim, goal, inv, pos = None, None, "", {}, None
    start_inv = dict(inv)
    for name, order, cap_days, proof in MILESTONES:
        cap = int(float(CAP_OVERRIDE) * 24000) if CAP_OVERRIDE else cap_days * 24000
        if g1 is None: g1, dim, goal, inv, pos = status()
        g0 = g1
        order_mark, missing = send_order(dim, pos, order)
        failed = ""
        if missing:
            g1, dim, goal, inv, pos = status()
            if dim is None:
                failed = "order delivery failed: companion not found in any dimension after status refresh"
            else:
                order_mark, missing = send_order(dim, pos, order)
                if missing:
                    failed = f"order delivery failed: companion not found in {dim} after status refresh"
        mark = order_mark
        if name == MILESTONES[0][0]:
            set_tick_rate(10000, 0)  # effectively unlimited from here: as fast as the CPU allows
        t0, ok, g1 = time.time(), False, g0
        missing_since = None; last_known = (dim, goal, inv, pos)
        stall = StallDetector(stall_ticks=6000); log_seen = order_mark; goal_failure = GoalFailureDetector()  # segments: longer legit waits, loop/plan fail-fast still applies
        while time.time() - run_start < TOTAL and proc.poll() is None and not ok and not failed:
            time.sleep(2)
            g1, dim, goal, inv, pos = status()
            if dim is not None:
                last_known = (dim, goal, inv, pos); missing_since = None
            else:
                if missing_since is None:
                    missing_since = g1
                    lk = last_known
                    if lk[0] and lk[3]:
                        send(f"execute in {lk[0]} run forceload add {lk[3][0]-32} {lk[3][2]-32} {lk[3][0]+32} {lk[3][2]+32}", 1)
                        send(f"execute in {lk[0]} positioned {lk[3][0]} {lk[3][1]} {lk[3][2]} run companion tell " + order, 1)
                elif missing_since is not None and g1 is not None and g1 - missing_since > 12000:
                    dim, goal, inv, pos = last_known
                    failed = f"companion missing/unloaded for {g1-missing_since} game ticks (0.5 day), last known {last_known}"
                    break
            log = "".join(lines[mark:])
            ok = proved(proof, dim, inv, log)
            if not ok and g0 is not None and g1 is not None and g1 - g0 >= cap:
                failed = f"game-tick cap reached: {g1-g0} ticks ({(g1-g0)/24000:.2f} days) of {cap} cap"
                break
            if not ok:
                # Goal failure / idle-enter before proof fails at that tick,
                # not after idle chores burn the stall signature (12:19 spec).
                reason = goal_failure.observe(lines[log_seen:])
                if reason: failed = reason; break
            if not ok and dim is not None:
                # Established repeat/loop/stall fails fast with dump, not at cap
                # (bow escape/hunt x13487 burned 1562s, run 50947131134).
                reason = stall.observe(g1 or 0, (dim, tuple(pos or ()), goal, tuple(sorted(inv.items()))), lines[log_seen:])
                log_seen = len(lines)
                if reason: failed = reason; break
            if not ok:
                m = FAILURE.search(log)
                if m: failed = next(l.strip()[:200] for l in lines[mark:] if FAILURE.search(l))
        wall = int(time.time() - t0)
        game = (g1 - g0) if (g0 is not None and g1 is not None) else None
        results.append((name, ok, wall, game, dim, goal, inv, failed))
        print(f"MILESTONE {name} {'PASS' if ok else 'STALL'} wall={wall}s cap_ticks={cap} cap_days={cap/24000:g} game_ticks={game} game_days={(game or 0)/24000:.2f} "
              f"dim={dim} pos={pos} goal={goal} inv={inv}" + (f" failed={failed!r}" if failed else ""), flush=True)
        if not ok:
            failure_dump(name, cap, game or 0, order, mark, dim, pos)
            break
    send("companion debug trace", 3)
    passed = len(results) == len(MILESTONES) and all(r[1] for r in results)
    if passed and CHECKPOINT_OUT:
        g1, dim, goal, inv, pos = status()
        send("save-all flush", 3)
        send("stop")
        proc.wait(timeout=120)
        out = pathlib.Path(CHECKPOINT_OUT)
        if out.exists(): shutil.rmtree(out)
        shutil.copytree(RUN / "world", out / "world")
        # Resume needs current dimension near the companion, not the whole
        # explored world (diamond checkpoint was 15.2 MB incl. DIM1).
        kept_b, removed_b = prune_checkpoint(out / "world", dim, pos)
        print(f"CHECKPOINT prune kept={kept_b} removed={removed_b}", flush=True)
        if (RUN / "config" / "playertwo").exists():
            shutil.copytree(RUN / "config" / "playertwo", out / "config" / "playertwo")
        done = (checkpoint.get("milestones", []) if checkpoint else []) + [r[0] for r in results]
        meta = {"segment": SEGMENT, "milestones": done, "dim": dim, "pos": pos, "inv": inv,
                "start_inv": start_inv, "seed": SEED,
                "wall_s": sum(r[2] for r in results),
                "game_ticks": sum(r[3] or 0 for r in results)}
        (out / "checkpoint.json").write_text(json.dumps(meta, indent=1))
        size = sum(f.stat().st_size for f in out.rglob("*") if f.is_file())
        print(f"CHECKPOINT segment={SEGMENT} milestones={done} dim={dim} pos={pos} "
              f"size_bytes={size} wall_s={meta['wall_s']} game_ticks={meta['game_ticks']}", flush=True)
    else:
        send("stop")
        proc.wait(timeout=120)
finally:
    if proc.poll() is None: proc.kill()
    table = [f"### playthrough segment {SEGMENT} {MOD} (seed {SEED}, tick rate unlimited, "
             + (f"from checkpoint {checkpoint.get('segment')}" if checkpoint else "fresh world, nothing seeded") + ")", "",
             "| milestone | result | wall s | game ticks | dimension | end goal | inventory |",
             "|---|---|---|---|---|---|---|"]
    for n, ok, w, g, dim, goal, inv, failed in results:
        table.append(f"| {n} | {'pass' if ok else 'STALL'} | {w} | {g} | {dim} | {goal} | {inv} |")
    done = sum(1 for r in results if r[1])
    table += ["", f"{done} of {len(MILESTONES)} milestones passed"
              + (f"; stalled at {results[-1][0]!r}" + (f": {results[-1][7]}" if results[-1][7] else " (cap reached)")
                 if results and not results[-1][1] else ".")]
    text = "\n".join(table) + "\n"
    (OUT / f"playthrough-{MOD}.md").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(text)
    print(text)
sys.exit(0 if len(results) == len(MILESTONES) and all(r[1] for r in results) else 1)
