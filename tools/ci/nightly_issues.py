#!/usr/bin/env python3
"""Turns the failures of a nightly run into one deduplicated GitHub issue per failing check.

usage: nightly_issues.py --logs DIR --run-url URL --sha SHA --last SHA [--forced] [--dry-run]
DIR holds the downloaded test-logs-* artifacts (each with ci-out/summary.txt lines "| name | FAIL (rc) in Ns | ... |" and
<name>.out logs). An open issue with the same title gets a comment instead of a new issue. Labels:
  nightly-failure + auto-fix   picked up by the monitor bot (auto-fix is dropped for forced/test runs, or after 2 attempts)
  test-issue                   forced failure: the bot must ignore it
The bot records attempts with labels autofix-attempt-1 / autofix-attempt-2; at 2 this script takes auto-fix off for a human.
"""
import argparse, json, pathlib, re, subprocess, sys

MAX_ATTEMPTS = 2
LABELS = {"nightly-failure": "b60205", "auto-fix": "0e8a16", "test-issue": "cfd3d7", "needs-human": "d93f0b",
          "autofix-attempt-1": "fbca04", "autofix-attempt-2": "fbca04"}


def gh(*args, dry=False, read=False):
    if dry and not read:
        print("DRY gh", *args)
        return ""
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True).stdout


def failures(logs):
    """{check name: evidence} for every FAIL line; a shard with no summary at all is reported as its own failure.
    Scenario failure dumps (plan/why/debug/state, written by scenarios.py) outrank the raw log tail:
    fixing from inventory alone is guessing, so the issue carries the companion's own trace."""
    found = {}
    for summary in pathlib.Path(logs).rglob("summary.txt"):
        for line in summary.read_text(errors="replace").splitlines():
            m = re.match(r"\|\s*([^|]+?)\s*\|\s*FAIL", line)
            if m:
                name = re.sub(r"-run\d+$", "", m[1])
                dumps = sorted((summary.parent / m[1]).glob("failure-*.txt"))
                if dumps:
                    text = "\n".join(d.read_text(errors="replace") for d in dumps)
                    found[name] = text[:9000] + ("\n… (full dump in the run artifacts)" if len(text) > 9000 else "")
                else:
                    found[name] = tail(summary.parent / f"{m[1]}.out")
    return found


def tail(path, lines=60, limit=6000):
    try:
        text = "\n".join(path.read_text(errors="replace").splitlines()[-lines:])
    except OSError:
        return "(no log captured)"
    return text[-limit:]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--logs", required=True); ap.add_argument("--run-url", required=True)
    ap.add_argument("--sha", required=True); ap.add_argument("--last", default="")
    ap.add_argument("--repo", default=""); ap.add_argument("--forced", action="store_true")
    ap.add_argument("--extra", action="append", default=[], help="additional failing check names (e.g. a shard that never ran)")
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args()
    repo = ["-R", a.repo] if a.repo else []
    found = failures(a.logs)
    for name in a.extra:
        found.setdefault(name, "(the job failed before producing a log; see the run)")
    if a.forced:
        found["forced-failure"] = "(forced by workflow_dispatch input force_failure: this is a test of the reporting)"
    if not found:
        print("no failing checks to report")
        return
    for label, color in LABELS.items():
        gh("label", "create", label, "--color", color, "--force", *repo, dry=a.dry_run)
    rng = f"{a.last[:7]}..{a.sha[:7]}" if a.last else a.sha[:7]
    compare = f"https://github.com/{a.repo}/compare/{a.last}...{a.sha}" if a.repo and a.last else ""
    for name, log in sorted(found.items()):
        title = f"{'[test] ' if a.forced else ''}Nightly failure: {name}"
        existing = json.loads(gh("issue", "list", "--state", "open", "--search", f'"{title}" in:title', "--json",
                                 "number,title,labels", "--limit", "50", *repo, dry=a.dry_run, read=True) or "[]")
        existing = [i for i in existing if i["title"] == title]
        facts = (f"- Check: `{name}`\n- Failing commit range (last nightly head..this head): `{rng}`"
                 f"{' — ' + compare if compare else ''}\n- Run: {a.run_url}\n"
                 f"- Artifacts (`test-logs-1`..`test-logs-4`): {a.run_url}#artifacts")
        block = f"```\n{log}\n```"
        if existing:
            issue = existing[0]
            labels = {l["name"] for l in issue["labels"]}
            gh("issue", "comment", str(issue["number"]), "--body", f"Still failing.\n\n{facts}\n\nLog tail:\n{block}", *repo, dry=a.dry_run)
            if f"autofix-attempt-{MAX_ATTEMPTS}" in labels and "auto-fix" in labels:
                gh("issue", "edit", str(issue["number"]), "--remove-label", "auto-fix", "--add-label", "needs-human", *repo, dry=a.dry_run)
                gh("issue", "comment", str(issue["number"]), "--body", f"{MAX_ATTEMPTS} auto-fix attempts used; handing over to a human.", *repo, dry=a.dry_run)
            continue
        labels = ["nightly-failure"] + (["test-issue"] if a.forced else ["auto-fix"])
        gh("issue", "create", "--title", title, "--body", f"The nightly full suite failed.\n\n{facts}\n\nLog tail:\n{block}\n\n"
           f"<!-- auto-fix: max {MAX_ATTEMPTS} attempts, on a separate branch; merge only if the targeted scenario and the fast gate pass -->",
           *[x for l in labels for x in ("--label", l)], *repo, dry=a.dry_run)


if __name__ == "__main__":
    sys.exit(main())
