#!/usr/bin/env python3
"""Fail if docs/entitybody-topology-map.md and EntityBody.java disagree.

Every method in EntityBody must have exactly one row in the map's
"Every method" table, assigned to a topology owner (or UNASSIGNED, which
must also be named in the unassigned table). Moving a method to its owner
class removes it from EntityBody, so its row must be removed in the same
change; adding a method without assigning an owner fails here.
"""
import pathlib
import re
import sys
from collections import Counter

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
ENTITY = ROOT / "mc-common/src/main/java/dev/playertwo/mc/EntityBody.java"
MAP = ROOT / "docs/entitybody-topology-map.md"
OWNERS = {
    "Navigation", "Breaking", "Placing", "Finding", "Fighting", "Ranching",
    "Farming", "Crafting", "Inventory", "Using", "Interaction",
    "Perception: Sight", "Perception: Memory", "Perception: Recognition",
    "Planning", "Communication", "State management", "UNASSIGNED",
}


def strip(src):
    """Blank strings, char literals and comments, preserving lines."""
    out, i, n, state = [], 0, len(src), None
    while i < n:
        c = src[i]
        nxt = src[i + 1] if i + 1 < n else ""
        if state is None:
            if c == "/" and nxt == "/":
                state = "line"; out.append("  "); i += 2; continue
            if c == "/" and nxt == "*":
                state = "block"; out.append("  "); i += 2; continue
            if c == '"':
                if src[i:i + 3] == '"""':
                    state = "text"; out.append("   "); i += 3; continue
                state = "string"; out.append(" "); i += 1; continue
            if c == "'":
                state = "char"; out.append(" "); i += 1; continue
            out.append(c); i += 1; continue
        if state == "line":
            if c == "\n":
                state = None; out.append(c)
            else:
                out.append(" ")
            i += 1; continue
        if state == "block":
            if c == "*" and nxt == "/":
                state = None; out.append("  "); i += 2; continue
            out.append("\n" if c == "\n" else " "); i += 1; continue
        if state == "text":
            if src[i:i + 3] == '"""':
                state = None; out.append("   "); i += 3; continue
            out.append("\n" if c == "\n" else " "); i += 1; continue
        if c == "\\":
            out.append("  "); i += 2; continue
        if (state == "string" and c == '"') or (state == "char" and c == "'"):
            state = None; out.append(" "); i += 1; continue
        out.append("\n" if c == "\n" else " "); i += 1; continue
    return "".join(out)


def methods():
    raw = ENTITY.read_text()
    clean = strip(raw).splitlines()
    decl = re.compile(
        r"^    (?! )(?:@Override\s+)?(?:public|private|protected)?\s*"
        r"(?:static\s+|final\s+|synchronized\s+)*"
        r"(?:[\w<>\[\], ?.]+\s+)?(\w+)\s*\(")
    names, i = [], 0
    while i < len(clean):
        if clean[i].strip() == "@Override":
            i += 1
            continue
        m = decl.match(clean[i])
        if m and not re.search(r"=\s*new\s|=\s*\w+\(", clean[i]) and m.group(1) not in (
                "if", "for", "while", "switch", "return", "catch", "new"):
            j = i
            while "{" not in clean[j] and not clean[j].rstrip().endswith(";") and j + 1 < len(clean):
                j += 1
            if "{" in clean[j] or clean[j].rstrip().endswith(";"):
                depth, end, started = 0, j, False
                for k in range(i, len(clean)):
                    depth += clean[k].count("{") - clean[k].count("}")
                    if "{" in clean[k]:
                        started = True
                    if started and depth <= 0:
                        end = k
                        break
                names.append(m.group(1))
                i = end + 1
                continue
        i += 1
    return names


def mapped():
    rows, in_table = [], False
    for line in MAP.read_text().splitlines():
        if line.strip() == "## Every method":
            in_table = True
            continue
        if in_table and line.startswith("## "):
            break
        if in_table and line.startswith("| ") and not line.startswith("| Method") \
                and not line.startswith("|---"):
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if len(cells) == 3:
                rows.append((cells[0], cells[1]))
    return rows


def main():
    code = Counter(methods())
    rows = mapped()
    doc = Counter(name for name, _owner in rows)
    problems = []
    for name, owner in rows:
        if owner not in OWNERS:
            problems.append(f"{name}: unknown owner {owner!r}")
    for name in sorted((code - doc).elements()):
        problems.append(f"{name}: in EntityBody but not in the map (assign an owner)")
    for name in sorted((doc - code).elements()):
        problems.append(f"{name}: in the map but not in EntityBody (moved? update the map)")
    unassigned = sorted({name for name, owner in rows if owner == "UNASSIGNED"})
    text = MAP.read_text()
    for name in unassigned:
        if f"| {name} |" not in text.split("## Every method")[0]:
            problems.append(f"{name}: UNASSIGNED but not named in the unassigned table")
    if problems:
        print("check_entitybody_map: map and code disagree", file=sys.stderr)
        for problem in problems:
            print(f"  {problem}", file=sys.stderr)
        return 1
    print(f"check_entitybody_map: {sum(code.values())} methods assigned, "
          f"unassigned named: {', '.join(unassigned) or 'none'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
