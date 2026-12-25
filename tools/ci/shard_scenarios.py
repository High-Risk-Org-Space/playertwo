#!/usr/bin/env python3
"""Partition the scenarios a marker selects into CI shards of 4-10 tests each.

usage: shard_scenarios.py --module <module> --set <set> --regex <regex>

Prints one JSON object: {"include": [{"shard": 1, "count": n, "regex": "..."}]}
for a GitHub Actions matrix. The workflow runs it with max-parallel 10, so at
most 10 machines run at once and each runs 4-10 scenarios (a matched set of
10 or fewer stays a single shard). Each shard regex is anchored and escaped,
so a shard runs exactly its own scenarios and no others; shards are disjoint
and together cover every matched scenario.

Scenario names are enumerated from the real definitions in scenarios.py
(including dynamically named ones and the register_* files it pulls in), not
from a copied list: the file is executed with its server launch stubbed out
and cut before the run loop. If that enumeration ever stops working this
script fails loudly instead of silently sharding a partial list.
"""
import argparse
import json
import os
import pathlib
import re
import subprocess
import sys

MIN_PER_SHARD = 4
MAX_PER_SHARD = 10
MAX_PARALLEL = 10  # enforced by the workflow matrix, recorded here as the contract


def enumerate_scenarios(module, scenario_set):
    """Every scenario name for this module/set, in definition order."""
    ci_dir = pathlib.Path(__file__).resolve().parent
    source = (ci_dir / "scenarios.py").read_text()
    cut = source.index("\ndef wait_generated")  # definitions end, server loop begins

    class FakeProc:
        stdout = []

        def poll(self):
            return 0

    saved_argv, saved_env = sys.argv, dict(os.environ)
    saved_popen, saved_run = subprocess.Popen, subprocess.run
    try:
        sys.argv = ["scenarios.py", module]
        os.environ.pop("HEAD_MESSAGE", None)
        if scenario_set:
            os.environ["SCENARIO_SET"] = scenario_set
        else:
            os.environ.pop("SCENARIO_SET", None)
        subprocess.Popen = lambda *a, **k: FakeProc()
        subprocess.run = lambda *a, **k: None
        namespace = {"__name__": "shard_enumeration", "__file__": str(ci_dir / "scenarios.py")}
        exec(compile(source[:cut], "scenarios.py", "exec"), namespace)
    finally:
        sys.argv, subprocess.Popen, subprocess.run = saved_argv, saved_popen, saved_run
        os.environ.clear()
        os.environ.update(saved_env)
    scenarios = namespace["SCENARIOS"]
    names = [scenario[0] for scenario in scenarios]
    if len(names) != len(set(names)):
        dupes = sorted({n for n in names if names.count(n) > 1})
        raise SystemExit(f"duplicate scenario names cannot be sharded exactly: {dupes}")
    return names


def partition(names):
    """Split names into shards of 4-10 (one shard when 10 or fewer)."""
    if len(names) <= MAX_PER_SHARD:
        return [names] if names else []
    shard_count = -(-len(names) // MAX_PER_SHARD)  # ceil
    base, extra = divmod(len(names), shard_count)
    shards, at = [], 0
    for i in range(shard_count):
        size = base + (1 if i < extra else 0)
        shards.append(names[at:at + size])
        at += size
    for shard in shards:
        if not MIN_PER_SHARD <= len(shard) <= MAX_PER_SHARD:
            raise SystemExit(f"shard of {len(shard)} outside {MIN_PER_SHARD}-{MAX_PER_SHARD}")
    return shards


def shard_regex(names):
    return "^(" + "|".join(re.escape(name) for name in names) + ")$"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--module", default="fabric-1.21.1")
    parser.add_argument("--set", default="")
    parser.add_argument("--regex", default="")
    parser.add_argument("--also-set", action="append", default=[],
                        help="Additional scenario set to shard into the same matrix (shard numbers stay unique)")
    parser.add_argument("--component", default="",
                        help="Keep only scenarios of this component (tools/ci/scenario_components.json), or 'all'")
    args = parser.parse_args()

    component = args.component.strip().lower()
    components = {}
    if component:
        components = {name: comp.lower() for name, comp in json.loads(
            (pathlib.Path(__file__).resolve().parent / "scenario_components.json").read_text()).items()}
        known = sorted(set(components.values()))
        if component != "all" and component not in known:
            raise SystemExit(f"unknown component {args.component!r}; use one of: all, " + ", ".join(known))

    sets = [args.set] + list(args.also_set)
    # component=all with no explicit set means the full matrix: base plus the outcomes set.
    if component and not args.set and not args.also_set:
        sets = ["", "outcomes"]
    include = []
    shard_no = 0
    for scenario_set in sets:
        names = enumerate_scenarios(args.module, scenario_set)
        if args.regex:
            pattern = re.compile(args.regex)
            names = [name for name in names if pattern.search(name)]
        if component and component != "all":
            names = [name for name in names if components.get(name) == component]
        if not names:
            # A component can live entirely in the base set or entirely in outcomes.
            if len(sets) > 1:
                continue
            raise SystemExit(f"[scenario:{args.regex}] matches no scenario in set {scenario_set or 'base'}")
        label = scenario_set or "base"
        for shard in partition(names):
            shard_no += 1
            include.append({"shard": shard_no, "count": len(shard), "regex": shard_regex(shard), "set": label})
    if not include:
        raise SystemExit(f"component {args.component!r} regex {args.regex!r} matches no scenario")
    print(json.dumps({"include": include}))


if __name__ == "__main__":
    main()
