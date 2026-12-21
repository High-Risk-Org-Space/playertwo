#!/usr/bin/env python3
"""Fail if a directly-run CI script is not executable in git.

Nightly #109/#111/#112/#116: tools/ci/scenarios.py lost its executable bit
(mode 100755 -> 100644) while tools/ci/run_tests.sh ran it directly, so every
*-scenarios check died instantly with "Permission denied (os error 13)" and no
gate noticed. Two rules close that hole:

1. Every script under tools/ci/ (and gradlew) with a shebang is executable in
   the git index. A shebang is a promise the file can be run directly; losing
   the bit in an edit/merge must fail here, not in the nightly.
2. Every script invoked directly (not via python3/bash/sh) from a workflow or
   a tools/ci/*.sh task/command line is executable in the git index, wherever
   it lives.

Modes come from `git ls-files -s` (what a fresh checkout gets), falling back
to the filesystem when there is no git checkout. usage: check_exec.py
"""
import os, re, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
os.chdir(ROOT)

modes = {}
try:
    out = subprocess.run(["git", "ls-files", "-s"], capture_output=True, text=True, check=True).stdout
    for line in out.splitlines():
        mode, _, path = line.partition("\t")
        modes[path] = mode.split()[0]
except Exception:
    modes = {}

def executable(path):
    path = path[2:] if path.startswith("./") else path
    if path in modes:
        return modes[path] == "100755"
    return os.path.isfile(path) and os.access(path, os.X_OK)

problems = []

# Rule 1: shebang under tools/ci/ (plus gradlew) => executable.
candidates = [p for p in modes if p.startswith("tools/ci/")] or [
    os.path.join("tools/ci", f) for f in os.listdir("tools/ci")]
for path in sorted(set(candidates) | {"gradlew"}):
    if not os.path.isfile(path):
        continue
    with open(path, "rb") as f:
        if f.read(2) == b"#!" and not executable(path):
            problems.append(f"{path}: has a shebang but is not executable in git "
                            f"(mode {modes.get(path, 'unknown')}); chmod +x it")

# Rule 2: direct invocation in workflows / CI shell scripts => executable.
SCRIPT = re.compile(r"^(?:\./)?[\w./-]+\.(?:sh|py)$|^(?:\./)?gradlew$")
ASSIGN = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*=")
INTERPRETERS = {"python3", "python", "bash", "sh", "env", "timeout", "xargs"}

def check_command(cmd, where):
    """cmd is one shell command line; flag it if its program is a non-executable script."""
    tokens = cmd.strip().strip('"').split()
    while tokens and (ASSIGN.match(tokens[0]) or tokens[0] in ("env", "timeout")):
        tokens = tokens[1:]
        while tokens and (ASSIGN.match(tokens[0]) or re.match(r"^[\d.]+[smhd]?$", tokens[0])):
            tokens = tokens[1:]
    if not tokens or tokens[0] in INTERPRETERS:
        return
    prog = tokens[0].strip('"\'')
    if SCRIPT.match(prog) and os.path.isfile(prog.removeprefix("./")) and not executable(prog):
        problems.append(f"{where}: runs {prog} directly but it is not executable in git "
                        f"(mode {modes.get(prog.removeprefix('./'), 'unknown')}); "
                        f"chmod +x it or invoke it via its interpreter")

sources = [os.path.join(".github/workflows", f) for f in sorted(os.listdir(".github/workflows"))
           if f.endswith((".yml", ".yaml"))]
sources += [os.path.join("tools/ci", f) for f in sorted(os.listdir("tools/ci")) if f.endswith(".sh")]
for path in sources:
    for lineno, line in enumerate(open(path), 1):
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        # run_tests.sh task lines: name|inputs|command -- only the command runs.
        task = re.search(r'echo "([^"]*\|[^"]*\|[^"]*)"', line)
        if task:
            check_command(task.group(1).rsplit("|", 1)[1], f"{path}:{lineno}")
            continue
        for segment in re.split(r"&&|\|\||;|\$\(|`", line):
            segment = re.sub(r"^\s*[\w.-]+\)\s*", "", segment)  # case label
            segment = segment.strip().lstrip("{(").strip()
            if segment:
                check_command(segment, f"{path}:{lineno}")

if problems:
    print("check_exec: non-executable directly-run script(s):", file=sys.stderr)
    for p in sorted(set(problems)):
        print(f"  {p}", file=sys.stderr)
    sys.exit(1)
print("check_exec: all directly-run CI scripts are executable")
