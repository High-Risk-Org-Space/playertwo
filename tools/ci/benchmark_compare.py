#!/usr/bin/env python3
"""Compare scenario-harness benchmarks across commits to track efficiency over time.

usage:
  benchmark_compare.py add <benchmark.json> [--history benchmarks/history.jsonl]
      append the run's summary (without per-scenario rows) to the append-only history
  benchmark_compare.py report [--history benchmarks/history.jsonl] [--baseline SHA] [--candidate SHA]
      markdown table of runs, and candidate vs baseline deltas (default: previous run vs latest)
  benchmark_compare.py diff <baseline.json> <candidate.json>
      compare two benchmark files directly

Comparable runs share module, scenario set, tick mode, instances and companions per instance.
Regressions are flagged when wall seconds grow or scenarios/minute drop by more than 10%.
"""
import argparse
import json
import sys

KEYS = ("module", "scenario_set", "tick_mode", "instances", "companions_per_instance")
THRESHOLD = 0.10


def summary(b):
    return dict((k, v) for k, v in b.items() if k not in ("scenarios", "per_instance"))


def load_history(path):
    try:
        return [json.loads(l) for l in open(path) if l.strip()]
    except FileNotFoundError:
        return []


def same_shape(a, b):
    return all(a.get(k) == b.get(k) for k in KEYS)


def pct(old, new):
    if not old or new is None:
        return None
    return round((new - old) / old * 100.0, 1)


def diff(base, cand):
    rows = ["| metric | baseline | candidate | change % |", "|---|---|---|---|"]
    flags = []
    for metric in ("wall_seconds", "scenarios_per_minute", "effective_tps", "passed", "failed", "scenarios_completed"):
        rows.append("| %s | %s | %s | %s |" % (metric, base.get(metric), cand.get(metric), pct(base.get(metric), cand.get(metric))))
    w = pct(base.get("wall_seconds"), cand.get("wall_seconds"))
    spm = pct(base.get("scenarios_per_minute"), cand.get("scenarios_per_minute"))
    if w is not None and w > THRESHOLD * 100:
        flags.append("REGRESSION: wall seconds +%s%%" % w)
    if spm is not None and spm < -THRESHOLD * 100:
        flags.append("REGRESSION: scenarios/minute %s%%" % spm)
    if not same_shape(base, cand):
        flags.append("NOTE: runs differ in " + ", ".join(k for k in KEYS if base.get(k) != cand.get(k)) + "; compare with care")
    base_s = dict((s["name"], s) for s in base.get("scenarios", []))
    changed = []
    for s in cand.get("scenarios", []):
        b = base_s.get(s["name"])
        if b and b.get("ok") != s.get("ok"):
            changed.append("%s: %s -> %s" % (s["name"], "pass" if b["ok"] else "FAIL", "pass" if s["ok"] else "FAIL"))
    head = "baseline %s vs candidate %s" % ((base.get("commit") or "?")[:10], (cand.get("commit") or "?")[:10])
    out = ["### benchmark diff: " + head, ""] + rows + [""] + (flags or ["no regression beyond %d%%" % (THRESHOLD * 100)])
    if changed:
        out += ["", "result changes:"] + ["- " + c for c in changed]
    return "\n".join(out) + "\n"


def report(history, baseline=None, candidate=None):
    rows = ["| started | commit | module | set | tick mode | inst | comp/inst | wall s | eff TPS | scenarios | pass | fail | scen/min |",
            "|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for b in history:
        rows.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            b.get("started_at"), (b.get("commit") or "?")[:10], b.get("module"), b.get("scenario_set"), b.get("tick_mode"),
            b.get("instances"), b.get("companions_per_instance"), b.get("wall_seconds"), b.get("effective_tps"),
            b.get("scenarios_completed"), b.get("passed"), b.get("failed"), b.get("scenarios_per_minute")))
    out = "\n".join(rows) + "\n"
    if len(history) >= 2 or (baseline and candidate):
        pick = lambda sha, default: next((b for b in reversed(history) if (b.get("commit") or "").startswith(sha)), None) if sha else default
        base = pick(baseline, history[-2] if len(history) >= 2 else None)
        cand = pick(candidate, history[-1] if history else None)
        if base and cand:
            out += "\n" + diff(base, cand)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["add", "report", "diff"])
    ap.add_argument("files", nargs="*")
    ap.add_argument("--history", default="benchmarks/history.jsonl")
    ap.add_argument("--baseline")
    ap.add_argument("--candidate")
    a = ap.parse_args()
    if a.action == "add":
        import os
        b = json.loads(open(a.files[0]).read())
        os.makedirs(os.path.dirname(os.path.abspath(a.history)), exist_ok=True)
        with open(a.history, "a") as f:
            f.write(json.dumps(summary(b)) + "\n")
    elif a.action == "diff":
        sys.stdout.write(diff(json.loads(open(a.files[0]).read()), json.loads(open(a.files[1]).read())))
    else:
        sys.stdout.write(report(load_history(a.history), a.baseline, a.candidate))


if __name__ == "__main__":
    main()
