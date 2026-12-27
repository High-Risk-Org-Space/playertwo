#!/usr/bin/env python3
"""Pure helpers for the parallel scenario harness: CLI flags, plot allocation, global-state
detection, per-companion log isolation, multi-instance layout and benchmark records.

Kept free of server state so tools/ci/test_harness_parallel.py can test them without Minecraft.
"""
import json
import os
import re
import subprocess

PLOT_SPACING = 1024  # blocks between concurrent arenas (>= 256 required; explore/search legs reach ~130)
PORT_BASE = 25565
RCON_BASE = 25675

# Commands that change state shared by the whole world/server: a scenario using any of them
# cannot share its server with other scenarios running at the same time.
GLOBAL_PATTERNS = [
    (re.compile(r"^\s*(execute in \S+ run )?time set\b"), "time set"),
    (re.compile(r"\bweather (clear|rain|thunder)\b"), "weather"),
    (re.compile(r"\bgamerule\b"), "gamerule"),
    (re.compile(r"^\s*difficulty\b"), "difficulty"),
    (re.compile(r"\bminecraft:the_nether\b|\bminecraft:the_end\b"), "other dimension"),
    (re.compile(r"\bcompanion felling\b"), "felling setting"),
    (re.compile(r"\bcompanion dismiss\b"), "dismiss all companions"),
    (re.compile(r"\bkill @e\[type=(playertwo|minecraft)"), "kill entities"),
    (re.compile(r"\btick (rate|freeze|sprint)\b|\bp2tick\b"), "tick rate"),
    (re.compile(r"\bworldborder\b"), "worldborder"),
    (re.compile(r"\bcompanion debug (on|off)\b"), "debug switch"),
]
GLOBAL_SETS = {"dragon", "perf"}  # whole sets that own the world (End arena, TPS measurement)
GLOBAL_NAME = re.compile(r"portal|nether|\bend\b|dragon|working companions", re.I)


def parse_args(argv):
    """Split harness flags out of argv (module + gradle flags stay in the rest).

    --instances N                 concurrent server processes on this VM (default 1)
    --companions-per-instance M   concurrent scenario companions inside one server (default 1)
    --benchmark-out PATH          benchmark JSON path (default ci-out/benchmark.json)
    """
    instances, companions, bench, rest = 1, 1, None, []
    it = iter(argv)
    for a in it:
        if a == "--instances":
            instances = int(next(it))
        elif a.startswith("--instances="):
            instances = int(a.split("=", 1)[1])
        elif a == "--companions-per-instance":
            companions = int(next(it))
        elif a.startswith("--companions-per-instance="):
            companions = int(a.split("=", 1)[1])
        elif a == "--benchmark-out":
            bench = next(it)
        elif a.startswith("--benchmark-out="):
            bench = a.split("=", 1)[1]
        else:
            rest.append(a)
    if instances < 1 or companions < 1:
        raise SystemExit("--instances and --companions-per-instance must be >= 1")
    return instances, companions, bench, rest


MAX_WALL_SAFETY_S = 1800  # 30 min hard wall ceiling per scenario so runaway runs free GH runners
MAX_PROGRESS_TICK_FACTOR = 3  # allow active progress to run up to 3x tick_cap before hard stop


def tick_budget(limit, tick_limit=None):
    """Game-tick budget for a scenario: explicit tick_limit, else the legacy seconds limit x 20."""
    return int(tick_limit) if tick_limit is not None else int(limit) * 20


def wall_safety(limit, tick_limit=None):
    """Generous wall-clock ceiling (seconds) so a hung server can't spin forever, while unlimited
    TPS is never cut short by wall time: the tick budget at 5 TPS plus 120 s, capped at 30 min."""
    return min(tick_budget(limit, tick_limit) / 5.0 + 120, MAX_WALL_SAFETY_S)


def plot_origin(slot, spacing=PLOT_SPACING):
    """Arena origin x for a concurrent slot."""
    return slot * spacing


def instance_layout(index, root, module, port_base=PORT_BASE, rcon_base=RCON_BASE):
    """Distinct server directory, game port, RCON port and log tag for instance 'index'."""
    return {
        "index": index,
        "run_dir": os.path.join(root, module, "run" if index == 0 else "run-inst%d" % index),
        "port": port_base + index * 10,
        "rcon_port": rcon_base + index * 10,
        "tag": "inst%d" % index,
    }


def scenario_commands(scenario):
    """Best-effort list of command strings a scenario issues: its build output at ox=0 plus its name."""
    out = [scenario[0]]
    try:
        built = scenario[2](0)
        cmds, pos, gear, order = built[0], built[1], built[2], built[3]
        for c in list(cmds) + list(gear):
            if isinstance(c, str):
                out.append(c)
        if order:
            out.append("companion tell " + order)
    except Exception:
        out.append("__build_failed__")  # can't inspect: treat as global to stay safe
    return out


def global_reason(scenario, scenario_set=""):
    """Why a scenario must run alone on its server, or None if it can run beside others."""
    if scenario_set in GLOBAL_SETS:
        return "set " + scenario_set
    if len(scenario) > 4 and scenario[4] == "global":
        return "marked global"
    if len(scenario) > 4 and scenario[4] == "parallel":
        return None
    if GLOBAL_NAME.search(scenario[0]):
        return "name suggests dimension/world-wide state"
    for cmd in scenario_commands(scenario):
        if cmd == "__build_failed__":
            return "build could not be inspected"
        for pat, why in GLOBAL_PATTERNS:
            if pat.search(cmd):
                return why
    return None


_NAME_IN_DEBUG = re.compile(r"debug \d\d:\d\d:\d\d \[([^\]]+)\]")
_NAME_IN_CHAT = re.compile(r"<(Player (?:Two|\d+))>")
_NAME_IN_STATUS = re.compile(r"(Player (?:Two|\d+)) @ -?\d+, -?\d+, -?\d+ goal=")
_ANY_COMPANION = re.compile(r"Player (?:Two|\d+)\b")


def line_owner(line):
    """Companion name a log line belongs to, or None for server-wide lines (command replies, probes)."""
    for rx in (_NAME_IN_DEBUG, _NAME_IN_CHAT, _NAME_IN_STATUS):
        m = rx.search(line)
        if m:
            return m.group(1)
    return None


def isolate_log(lines, name):
    """Lines relevant to companion 'name': its own lines plus lines naming no companion.
    Lines belonging to another companion are dropped, so fail-fast detectors never see
    another scenario's idle-enter, failure say-line or repeated plans."""
    if not name:
        return list(lines)
    out = []
    for l in lines:
        owner = line_owner(l)
        if owner is None or owner == name:
            if owner is None and _ANY_COMPANION.search(l) and name not in l:
                continue
            out.append(l)
    return out


def status_name_near(lines, pos, radius=None):
    """Name of the companion nearest pos in 'companion status' replies."""
    best = None
    for l in lines:
        m = re.search(r"(Player (?:Two|\d+)) @ (-?\d+), (-?\d+), (-?\d+) goal=", l)
        if not m:
            continue
        d = (int(m.group(2)) - pos[0]) ** 2 + (int(m.group(4)) - pos[2]) ** 2
        if radius is not None and d > radius * radius:
            continue
        if best is None or d < best[0]:
            best = (d, m.group(1))
    return best[1] if best else None


def partition_instances(scenarios, instances, weight=lambda s: s[1]):
    """Split scenarios across instances greedily by limit (longest first), keeping order inside each."""
    buckets = [[] for _ in range(instances)]
    loads = [0] * instances
    for idx in sorted(range(len(scenarios)), key=lambda i: -weight(scenarios[i])):
        k = loads.index(min(loads))
        buckets[k].append(idx)
        loads[k] += weight(scenarios[idx])
    return [sorted(b) for b in buckets]


def git_sha(root):
    sha = os.environ.get("GITHUB_SHA")
    if sha:
        return sha
    try:
        return subprocess.run(["git", "rev-parse", "HEAD"], cwd=root, capture_output=True, text=True).stdout.strip() or None
    except Exception:
        return None


_CATEGORIES = (("nav", "navigation"), ("goto", "navigation"), ("explore", "navigation"), ("swim", "navigation"),
               ("craft", "crafting"), ("outcome", "planning-outcomes"), ("find", "finding"), ("chest", "inventory"),
               ("storage", "inventory"), ("backpack", "inventory"), ("stock", "inventory"), ("fight", "fighting"),
               ("guard", "fighting"), ("hunt", "fighting"), ("farm", "farming"),
               ("breed", "ranching"), ("shear", "ranching"), ("milk", "ranching"), ("cow", "ranching"),
               ("build", "placing"), ("place", "placing"), ("mine", "breaking"), ("break", "breaking"),
               ("tree", "breaking"), ("log", "breaking"), ("ore", "breaking"))


def category_of(name):
    """Coarse category from words in the scenario name (for the per-category breakdown)."""
    n = name.lower()
    for key, cat in _CATEGORIES:
        if key in n:
            return cat
    return "other"


def benchmark_record(results, *, module, scenario_set, instances, companions, wall_seconds, sha,
                     tick_mode, started_at):
    """Structured benchmark for one harness run.

    results: list of dicts {name, ok, wall_s, game_ticks, tick_cap, instance, slot, global}
    """
    done = len(results)
    passed = sum(1 for r in results if r["ok"])
    ticks = sum((r.get("game_ticks") or 0) for r in results)
    cats = {}
    for r in results:
        c = cats.setdefault(category_of(r["name"]), {"scenarios": 0, "passed": 0, "failed": 0, "wall_s": 0.0, "game_ticks": 0})
        c["scenarios"] += 1
        c["passed" if r["ok"] else "failed"] += 1
        c["wall_s"] = round(c["wall_s"] + (r.get("wall_s") or 0), 2)
        c["game_ticks"] += r.get("game_ticks") or 0
    span_ticks = max((r.get("server_ticks_span") or 0) for r in results) if results else 0
    return {
        "schema": 1,
        "started_at": started_at,
        "commit": sha,
        "module": module,
        "scenario_set": scenario_set or "base",
        "tick_mode": tick_mode,
        "instances": instances,
        "companions_per_instance": companions,
        "wall_seconds": round(wall_seconds, 2),
        "scenario_game_ticks_total": ticks,
        "server_ticks_span": span_ticks,
        "effective_tps": round(span_ticks / wall_seconds, 2) if wall_seconds and span_ticks else None,
        "scenarios_completed": done,
        "passed": passed,
        "failed": done - passed,
        "scenarios_per_minute": round(done / (wall_seconds / 60.0), 2) if wall_seconds else None,
        "categories": cats,
        "scenarios": results,
    }


def benchmark_markdown(b):
    rows = [
        "### benchmark %s (%s)" % (b["module"], b["scenario_set"]),
        "",
        "| commit | tick mode | instances | companions/instance | wall s | server ticks | eff. TPS | scenarios | pass | fail | scenarios/min |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
        "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            (b["commit"] or "?")[:10], b["tick_mode"], b["instances"], b["companions_per_instance"], b["wall_seconds"],
            b["server_ticks_span"], b["effective_tps"], b["scenarios_completed"], b["passed"], b["failed"], b["scenarios_per_minute"]),
        "",
        "| category | scenarios | pass | fail | wall s | game ticks |",
        "|---|---|---|---|---|---|",
    ]
    for cat, c in sorted(b["categories"].items()):
        rows.append("| %s | %s | %s | %s | %s | %s |" % (cat, c["scenarios"], c["passed"], c["failed"], c["wall_s"], c["game_ticks"]))
    return "\n".join(rows) + "\n"


def write_benchmark(b, path, history=None):
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w") as f:
        json.dump(b, f, indent=2)
    md = benchmark_markdown(b)
    with open(os.path.splitext(path)[0] + ".md", "w") as f:
        f.write(md)
    if history:
        os.makedirs(os.path.dirname(os.path.abspath(history)), exist_ok=True)
        with open(history, "a") as f:
            f.write(json.dumps(dict((k, v) for k, v in b.items() if k != "scenarios")) + "\n")
    return md
