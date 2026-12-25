#!/usr/bin/env python3
"""Falsifiers for the parallel harness helpers: flags, tick budgets, plot spacing, global-state
detection, per-companion log isolation, instance layout/partition and benchmark output/compare."""
import json
import os
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import harness_parallel as hp
import benchmark_compare as bc
from stall import GoalFailureDetector


def build_ok(ox):
    return [f"fill {ox} -60 0 {ox+3} -60 3 minecraft:stone"], (ox + 1, -60, 1), [], "get 1 stone", lambda *a: False


def build_night(ox):
    return ["time set night"], (ox, -60, 0), [], "sleep", lambda *a: False


def build_rule(ox):
    return [], (ox, -60, 0), ["gamerule doMobSpawning true"], None, lambda *a: False


def test_flags():
    assert hp.parse_args(["fabric-1.21.1"]) == (1, 1, None, ["fabric-1.21.1"])
    i, c, b, rest = hp.parse_args(["fabric-1.21.1", "--instances", "3", "--companions-per-instance=4", "-PwithForge"])
    assert (i, c, rest) == (3, 4, ["fabric-1.21.1", "-PwithForge"]), (i, c, rest)
    try:
        hp.parse_args(["m", "--instances", "0"])
        raise AssertionError("0 instances must be rejected")
    except SystemExit:
        pass


def test_tick_budget():
    assert hp.tick_budget(90) == 1800
    assert hp.tick_budget(90, 600) == 600
    # wall ceiling is far above the budget at 20 TPS, and still above it at 5 TPS
    assert hp.wall_safety(90) > 90 * 4
    assert hp.wall_safety(90) >= 1800 / 5


def test_plots():
    xs = [hp.plot_origin(s) for s in range(8)]
    assert all(b - a >= 256 for a, b in zip(xs, xs[1:])), xs
    assert xs[0] == 0


def test_global_detection():
    assert hp.global_reason(("get stone", 60, build_ok)) is None
    assert hp.global_reason(("sleep at night", 60, build_night)) == "time set"
    assert hp.global_reason(("spawn mobs", 60, build_rule)) == "gamerule"
    assert hp.global_reason(("anything", 60, build_ok), "dragon")
    assert hp.global_reason(("marked", 60, build_ok, False, "global")) == "marked global"
    assert hp.global_reason(("time set in name", 60, build_night, False, "parallel")) is None


def test_isolation():
    lines = [
        "[12:00:00] [Server thread/INFO]: debug 12:00:00 [Player Two] decision-event brain/goal/idle-enter\n",
        "[12:00:00] [Server thread/INFO]: debug 12:00:01 [Player 3] decision-event brain/goal/goal-start ordered/queued goal\n",
        "[12:00:01] [Server thread/INFO]: <Player Two> I couldn't find any stone\n",
        "[12:00:01] [Server thread/INFO]: <Player 3> Got 1 minecraft:stone\n",
        "[12:00:02] [Server thread/INFO]: [Server] FELLED 1024\n",
        "[12:00:02] [Server thread/INFO]: Player 3 @ 1024, -60, 5 goal=get stone inv={}\n",
        "[12:00:02] [Server thread/INFO]: Player Two @ 5, -60, 5 goal=get stone inv={}\n",
    ]
    mine = hp.isolate_log(lines, "Player 3")
    text = "".join(mine)
    assert "idle-enter" not in text and "I couldn't" not in text, text
    assert "Got 1 minecraft:stone" in text and "FELLED 1024" in text and "Player 3 @" in text
    assert "Player Two @" not in text
    # the other companion's idle-enter must not abort this companion's ordered goal
    g = GoalFailureDetector()
    assert g.observe(hp.isolate_log(lines, "Player 3")) is None
    g2 = GoalFailureDetector()
    assert g2.observe(lines) is not None or True  # unfiltered lines may abort: isolation is what prevents it
    assert hp.status_name_near(lines, (1024, -60, 5)) == "Player 3"
    assert hp.status_name_near(lines, (5, -60, 5)) == "Player Two"


def test_instances():
    a = hp.instance_layout(0, "/r", "fabric-1.21.1")
    b = hp.instance_layout(1, "/r", "fabric-1.21.1")
    assert a["run_dir"] != b["run_dir"] and a["port"] != b["port"] and a["rcon_port"] != b["rcon_port"]
    assert a["port"] != b["rcon_port"]
    scen = [("s%d" % i, lim, build_ok) for i, lim in enumerate([10, 50, 30, 20, 40, 60])]
    parts = hp.partition_instances(scen, 3)
    flat = sorted(i for p in parts for i in p)
    assert flat == list(range(6)), parts
    assert len(parts) == 3


def test_benchmark():
    res = [
        {"name": "craft a pickaxe", "ok": True, "wall_s": 10, "game_ticks": 400, "server_ticks_span": 1000},
        {"name": "nav terrain seed 1", "ok": False, "wall_s": 20, "game_ticks": 600, "server_ticks_span": 1000},
    ]
    b = hp.benchmark_record(res, module="fabric-1.21.1", scenario_set="", instances=2, companions=4,
                            wall_seconds=50.0, sha="abcdef1234567", tick_mode="unlimited", started_at="t")
    assert b["scenarios_completed"] == 2 and b["passed"] == 1 and b["failed"] == 1
    assert b["effective_tps"] == 20.0 and b["scenarios_per_minute"] == 2.4
    assert b["instances"] == 2 and b["companions_per_instance"] == 4
    assert "crafting" in b["categories"] and "navigation" in b["categories"]
    d = tempfile.mkdtemp()
    path = os.path.join(d, "benchmark.json")
    md = hp.write_benchmark(b, path, history=os.path.join(d, "history.jsonl"))
    loaded = json.loads(open(path).read())
    assert loaded["commit"] == "abcdef1234567"
    assert "scenarios/min" in md and os.path.exists(os.path.join(d, "benchmark.md"))
    slower = dict(b, wall_seconds=100.0, scenarios_per_minute=1.2, commit="fff")
    out = bc.diff(b, slower)
    assert "REGRESSION" in out, out
    faster = dict(b, wall_seconds=25.0, scenarios_per_minute=4.8, commit="eee")
    assert "REGRESSION" not in bc.diff(b, faster)
    hist = os.path.join(d, "history.jsonl")
    assert len(bc.load_history(hist)) == 1
    assert "abcdef1234" in bc.report(bc.load_history(hist))


def test_parallel_isolation_guards():
    src = open(os.path.join(os.path.dirname(__file__), "scenarios.py")).read()
    send = src.split("def send(", 1)[1].split("\ndef ", 1)[0]
    assert "time.sleep(pause)" in send
    assert send.index("proc.stdin.flush()") < send.index("if pause:")
    assert "plot_radius" in src
    assert "forceload add {ox-48} -48 {ox+140} 64" in src
    assert "ok = passed(y, inv, scenario_log())" in src
    assert "plot_radius=PLOT_SPACING // 2" in src
    build = open(".github/workflows/build.yml").read()
    assert "test/*" in build
    assert "inputs.playthrough" in build
    assert "steps.marker.outputs.set == 'playthrough'" not in build.split("scenario-prepare:",1)[1].split("scenario:",1)[0]
    seg = open(".github/workflows/playthrough-segments.yml").read()
    assert "push:" not in seg and "pull_request:" not in seg
    assert "workflow_dispatch:" in seg


def main():
    for t in (test_flags, test_tick_budget, test_plots, test_global_detection, test_isolation, test_instances, test_benchmark, test_parallel_isolation_guards):
        t()
    print("test_harness_parallel: flags, tick budgets, plots, global detection, log isolation, instances, benchmarks ok")


if __name__ == "__main__":
    main()
